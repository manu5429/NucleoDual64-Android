#include "wm_ipc_trace.h"
#include "Platform.h"
#include "Wifi.h"
#include "seedlessds/wifi.h"
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <mutex>
#include <new>
#ifdef __ANDROID__
#include <android/log.h>
#endif

struct seedless_wifi {
    melonDS::Wifi controller;
    explicit seedless_wifi(const seedless_wifi_callbacks_t& host) : controller(host) {}
};

extern "C" seedless_wifi_t* seedless_wifi_create(const seedless_wifi_callbacks_t* host)
{
    if (!host || !host->firmware || !host->schedule || !host->cancel || !host->irq)
        return nullptr;
    auto* wifi = new (std::nothrow) seedless_wifi(*host);
    if (wifi) wifi->controller.Reset();
    return wifi;
}

extern "C" void seedless_wifi_destroy(seedless_wifi_t* wifi) { delete wifi; }
extern "C" void seedless_wifi_reset(seedless_wifi_t* wifi) { wifi->controller.Reset(); }
extern "C" void seedless_wifi_power(seedless_wifi_t* wifi, uint32_t power) { wifi->controller.SetPowerCnt(power); }
extern "C" void seedless_wifi_tick(seedless_wifi_t* wifi) { wifi->controller.USTimer(0); }
extern "C" void seedless_wifi_flush(seedless_wifi_t* wifi) { wifi->controller.FlushMPAck(); }
extern "C" void seedless_wifi_sync(seedless_wifi_t* wifi) { wifi->controller.SyncTransport(); }
extern "C" int seedless_wifi_is_client(const seedless_wifi_t* wifi) { return wifi->controller.IsClient(); }
extern "C" uint16_t seedless_wifi_read(seedless_wifi_t* wifi, uint32_t address) { return wifi->controller.Read(address); }
extern "C" void seedless_wifi_write(seedless_wifi_t* wifi, uint32_t address, uint16_t value) { wifi->controller.Write(address, value); }

namespace
{
// Carpeta Android/data/<paquete>/files, la misma donde esta drastic_log.txt.
std::string FilesDir(bool* second = nullptr)
{
    char name[256] = {};
    if (FILE* cmd = std::fopen("/proc/self/cmdline", "r"))
    {
        const size_t n = std::fread(name, 1, sizeof(name) - 1, cmd);
        name[n] = 0;
        std::fclose(cmd);
    }
    char* colon = std::strchr(name, ':');
    if (second) *second = colon != nullptr;
    if (colon) *colon = 0;
    return name[0] ? std::string("/storage/emulated/0/Android/data/") + name + "/files" : std::string();
}

// Copia propia a disco: no depende de logcat ni de la parte Java.
void FileLog(const char* format, va_list arguments)
{
    static std::mutex& lock = *new std::mutex; // nunca se destruye: Log() puede llamarse durante exit()
    static FILE* file = nullptr;
    static size_t written = 0;
    std::lock_guard<std::mutex> guard(lock);
    if (!file)
    {
        // Se escribe en la carpeta propia de la app (siempre permitida) y Java lo copia a
        // DraStic/logs. La marca wfc_logs_on la pone Java si existe DraStic/wfc_logs.txt.
        // Sin "tried": si todavia no se puede abrir, se reintenta en la siguiente linea.
        bool second = false;
        const std::string dir = FilesDir(&second);
        if (!dir.empty())
        {
            if (FILE* flag = std::fopen((dir + "/wfc_logs_on").c_str(), "r"))
            {
                std::fclose(flag);
                file = std::fopen((dir + (second ? "/wfc_eventos64_2.txt" : "/wfc_eventos64.txt")).c_str(), "w");
            }
        }
    }
    if (!file || written >= 8 * 1024 * 1024) return;
    static const auto start = std::chrono::steady_clock::now();
    std::fprintf(file, "[%lld ms] ", static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - start).count()));
    const int n = std::vfprintf(file, format, arguments);
    if (n > 0) written += size_t(n);
    std::fflush(file);
}
}

namespace melonDS::Platform
{
struct Mutex { std::mutex value; };
Mutex* Mutex_Create() { return new Mutex; }
void Mutex_Free(Mutex* mutex) { delete mutex; }
void Mutex_Lock(Mutex* mutex) { mutex->value.lock(); }
void Mutex_Unlock(Mutex* mutex) { mutex->value.unlock(); }
u64 GetMSCount()
{
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}
void Log(LogLevel level, const char* format, ...)
{
    if (level == LogLevel::Debug) return;
    va_list arguments;
    va_start(arguments, format);
#ifdef __ANDROID__
    va_list copy;
    va_copy(copy, arguments);
    FileLog(format, copy);
    va_end(copy);
    int priority = level == LogLevel::Error ? ANDROID_LOG_ERROR
        : level == LogLevel::Warn ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    __android_log_vprint(priority, "SeedlessWifi", format, arguments);
#else
    std::vfprintf(stderr, format, arguments);
#endif
    va_end(arguments);
}
void MP_Begin(void* context)
{
    auto* host = static_cast<seedless_wifi_callbacks_t*>(context);
    if (host->begin) host->begin(host->transport);
}
void MP_End(void* context)
{
    auto* host = static_cast<seedless_wifi_callbacks_t*>(context);
    if (host->end) host->end(host->transport);
}
static int Send(unsigned type, u8* data, int length, u64 timestamp, u16 aid, void* context)
{
    auto* host = static_cast<seedless_wifi_callbacks_t*>(context);
    return host->send ? host->send(host->transport, type, data, length, timestamp, aid) : 0;
}
int MP_SendPacket(u8* data, int length, u64 timestamp, void* context) { return Send(0, data, length, timestamp, 0, context); }
int MP_SendCmd(u8* data, int length, u64 timestamp, void* context) { return Send(1, data, length, timestamp, 0, context); }
int MP_SendReply(u8* data, int length, u64 timestamp, u16 aid, void* context) { return Send(2, data, length, timestamp, aid, context); }
int MP_SendAck(u8* data, int length, u64 timestamp, void* context) { return Send(3, data, length, timestamp, 0, context); }
int MP_SendProgress(u64 timestamp, void* context) { return Send(4, nullptr, 0, timestamp, 0, context); }
bool MP_ConservativeAck(void* context)
{
    auto* host = static_cast<seedless_wifi_callbacks_t*>(context);
    return !host->conservative_ack || host->conservative_ack(host->transport);
}
static int Receive(int host_packet, u8* data, u64* timestamp, void* context)
{
    auto* host = static_cast<seedless_wifi_callbacks_t*>(context);
    return host->receive ? host->receive(host->transport, host_packet, data, timestamp) : 0;
}
int MP_RecvPacket(u8* data, u64* timestamp, void* context) { return Receive(0, data, timestamp, context); }
int MP_RecvHostPacket(u8* data, u64* timestamp, void* context) { return Receive(1, data, timestamp, context); }
u16 MP_RecvReplies(u8* data, u64 timestamp, u16 aid_mask, void* context)
{
    auto* host = static_cast<seedless_wifi_callbacks_t*>(context);
    return host->replies ? host->replies(host->transport, data, timestamp, aid_mask) : 0;
}
}

extern "C" void seedless_wm_ipc_trace(int from7, uint32_t word)
{
    static WmIpcTrace trace;
    trace.Add(from7, word, melonDS::Platform::GetMSCount(), [](const char* text) {
        melonDS::Platform::Log(melonDS::Platform::LogLevel::Info, "%s\n", text); });
}

extern "C" int seedless_wfc_infra(const char* directory)
{
    using melonDS::Platform::Log;
    using melonDS::Platform::LogLevel;
    const std::string dirs[3] = {directory ? directory : "", FilesDir(), "/storage/emulated/0/DraStic"};
    for (const auto& dir : dirs)
    {
        if (dir.empty()) continue;
        const std::string flag = dir + "/wfc_infra.txt";
        if (FILE* file = std::fopen(flag.c_str(), "r"))
        {
            std::fclose(file);
            Log(LogLevel::Info, "WMHLE-INFRA v2 %s -> ENCONTRADO\n", flag.c_str());
            return 1;
        }
        Log(LogLevel::Info, "WMHLE-INFRA v2 %s -> no\n", flag.c_str());
    }
    return 0;
}
