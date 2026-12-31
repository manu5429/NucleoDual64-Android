/* Modo local de 32 bits con el MISMO servicio inalambrico de la version de 64 bits (WMService.cpp).
 * Este archivo le da lo que pide: memoria, cola de pedidos, respuestas, reloj aproximado (el motor de
 * 32 bits es cerrado: se calcula con el reloj del telefono). La sala es la misma de 64 bits. */
#include "caida.h"
#include <sys/stat.h>
#include <arpa/inet.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <pthread.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <cstdlib>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <thread>
#include <vector>
#include "MPInterface.h"
#include "Platform.h"
#include "WMService.h"
#include "wm_console.h"
#include "wm_ipc_trace.h"
#include "seedlessds/multiplayer.h"

using melonDS::u8;
using melonDS::u16;
using melonDS::u32;
using melonDS::u64;

extern std::atomic<unsigned> seedless_wm_slept_us;

namespace {

u64 NowUs()
{
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return u64(t.tv_sec) * 1000000 + t.tv_nsec / 1000;
}

u32 Random()
{
    u64 v = NowUs() * 0x9E3779B97F4A7C15ull ^ (u64(getpid()) << 32);
    return u32(v >> 24) | 1u;
}

/* sin carpeta DraStic en la memoria compartida, va donde caen los demas wfc_* */
const char* SharedDir()
{
    if (access("/storage/emulated/0/DraStic", W_OK) != 0) return "/storage/emulated/0/Android/data/com.dsemu.drastic/files";
    mkdir("/storage/emulated/0/DraStic/logs", 0775);
    return access("/storage/emulated/0/DraStic/logs", W_OK) == 0 ? "/storage/emulated/0/DraStic/logs"
        : "/storage/emulated/0/DraStic";
}

bool SecondProcess()
{
    char name[128] = {};
    if (FILE* f = fopen("/proc/self/cmdline", "r"))
    {
        const size_t n = fread(name, 1, sizeof name - 1, f);
        name[n] = 0;
        fclose(f);
    }
    return strchr(name, ':') != nullptr;
}

/* sin DraStic/wfc_logs.txt (marca wfc_logs_on) no se prepara ni se mide nada. Se mira una sola vez:
 * Java pone o quita la marca al abrir la app. */
bool LogsOn()
{
    static const bool on = access("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_logs_on", F_OK) == 0;
    return on;
}

/* wfc_eventos(_2).txt: todo lo que se anota. Se escribe en la carpeta propia de la app (siempre
 * permitida) como wfc_eventos32 y Java lo copia a DraStic/logs. La marca wfc_logs_on la pone Java
 * si existe DraStic/wfc_logs.txt. Solo se llama con LogMutex tomado. */
void Keep(const char* line)
{
    static FILE* file;
    static long size;
    if (!file)
    {
        if (access("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_logs_on", F_OK) != 0) return;
        const std::string path = std::string("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_eventos32")
            + (SecondProcess() ? "_2" : "") + ".txt";
        file = fopen(path.c_str(), "w");
        if (!file) return;
    }
    if (size > 8 * 1024 * 1024) return;
    size += fprintf(file, "%s\n", line);
    fflush(file);
}

/* campo 12 de /proc/self/stat */
long MajorFaults()
{
    long value = 0;
    if (FILE* f = fopen("/proc/self/stat", "r"))
    {
        char text[512];
        if (fgets(text, sizeof text, f))
            if (const char* p = strrchr(text, ')'))
                sscanf(p + 1, " %*c %*d %*d %*d %*d %*d %*u %*u %*u %ld", &value);
        fclose(f);
    }
    return value;
}

/* ---- registro: las primeras lineas y las ultimas ---- */
std::mutex LogMutex;
std::vector<std::string> LogFirst;
std::deque<std::string> LogLast;
u64 LogStart;

void AddLog(const char* text)
{
    if (!LogsOn()) return;
    std::lock_guard<std::mutex> lock(LogMutex);
    if (!LogStart) LogStart = NowUs();
    char line[400];
    /* hora del telefono y proceso: para comparar wfc_diag.txt con wfc_diag_2.txt y ver si uno se reinicio */
    const time_t now = time(nullptr);
    tm local{};
    localtime_r(&now, &local);
    snprintf(line, sizeof line, "%02d:%02d:%02d pid=%d t=%llu %s", local.tm_hour, local.tm_min, local.tm_sec,
             int(getpid()), static_cast<unsigned long long>((NowUs() - LogStart) / 1000), text);
    size_t n = strlen(line);
    while (n && line[n - 1] == '\n') line[--n] = 0;
    Keep(line);
    if (LogFirst.size() < 80) LogFirst.emplace_back(line);
    else
    {
        LogLast.emplace_back(line);
        if (LogLast.size() > 160) LogLast.pop_front();
    }
}

void Note(const char* format, ...)
{
    if (!LogsOn()) return;
    char text[320];
    va_list args;
    va_start(args, format);
    vsnprintf(text, sizeof text, format, args);
    va_end(args);
    AddLog(text);
}

/* ---- traza del corte: los ultimos mensajes entre el juego y el servicio ---- */
struct Msg { u32 ms, addr, head; uint16_t state; char dir; };
Msg Trace[2048];                           /* solo la toca el hilo de emulacion */
u32 TraceCount, DataRequests;
u64 LastData;
bool Dumped;
u32 LastNotice;                           /* ultima palabra entregada al juego */
unsigned long long StuckNotice;           /* aviso sin confirmar que se esta vigilando */
u64 StuckSince;
u32 Tries, Resends, Unblocked;
u64 DumpedAt;                             /* para anotar el estado otra vez 8 s despues */
std::vector<std::string> Dump;            /* protegida por LogMutex */

/* dir: P = pedido del juego, R = respuesta del servicio, M = mensaje del motor de 32 bits; head = los primeros 4 bytes (funcion y resultado) */
void Record(char dir, const u8* ram, u32 word)
{
    const u32 addr = word >> 6;          /* la palabra de la FIFO lleva la etiqueta en los 6 bits bajos */
    u32 head = 0;
    uint16_t state = 0;
    if ((addr >> 24) == 2 && (addr & 0x3FFFFF) + 4 <= 0x400000) {
        memcpy(&head, ram + (addr & 0x3FFFFF), 4);
        if ((addr & 0x3FFFFF) + 10 <= 0x400000) memcpy(&state, ram + (addr & 0x3FFFFF) + 8, 2);
    }
    Trace[TraceCount++ % 2048] = {u32(NowUs() / 1000), addr, head, state, dir};
    /* al momento: lo que pide el juego (menos datos y escaneos) y los avisos con error o de conexion
     * (en la funcion 8, el estado 2 es "anuncio enviado" y se omite) */
    {
        static unsigned noted;
        const u32 api = head & 0x7FFF, error = head >> 16;
        const bool notable = dir == 'P' ? api != 15 && api != 10 && api != 24
            : error != 0 || ((api == 8 || api == 12 || api == 13) && !(api == 8 && state == 2));
        if (notable && noted < 1500 && LogsOn())
        {
            char text[120];
            snprintf(text, sizeof text, "WM %c funcion=%u resultado=%u estado=%u dir=%07x", dir, api, error,
                     unsigned(state), unsigned(addr & 0xFFFFFFF));
            AddLog(text);
            noted++;
        }
    }
    if (dir == 'P' && (head & 0x7FFF) == 15) { DataRequests++; LastData = NowUs(); Dumped = false; }   /* si los datos vuelven, no era el corte */
}

/* estado interno del servicio, se llama en el hilo de emulacion */
/* una sola vez por partida: cuando los datos llevan 2 s detenidos o el servicio falla */
void DumpTrace(const char* why)
{
    if (Dumped || !TraceCount) return;
    Dumped = true;
    DumpedAt = NowUs();
    const u32 n = TraceCount < 2048 ? TraceCount : 2048, now = u32(NowUs() / 1000);
    std::lock_guard<std::mutex> lock(LogMutex);
    Dump.clear();
    Dump.emplace_back(std::string("--- traza del corte: ") + why + " (ms antes, P/R/M/X, funcion, resultado, estado, direccion) ---");
    std::string line;
    for (u32 i = 0; i < n; i++)
    {
        const Msg& m = Trace[(TraceCount - n + i) % 2048];
        char item[64];
        snprintf(item, sizeof item, "%u %c %u %u %u %07x | ", now - m.ms, m.dir, m.head & 0xFFFF, m.head >> 16,
                 unsigned(m.state), m.addr & 0xFFFFFFF);
        line += item;
        if (i % 6 == 5 || i + 1 == n) { Dump.push_back(line); line.clear(); }
    }
    for (const auto& item : Dump) Keep(item.c_str());
}

void DumpState(const char* when);

void DumpAll(const char* why)
{
    if (Dumped || !TraceCount) return;
    DumpTrace(why);
    DumpState("al cortarse:");
}

/* solo registro: un segundo despues de cada respuesta se anota si el juego la leyo. El juego apaga el
 * bit 0 de 0x027FFF96 cuando la atiende. */
u64 ReplyAt;
u32 ReplyWord;
unsigned ReplyNotes;

/* ---- lo que el servicio le pide a la consola ---- */
struct Console
{
    u8 Firmware[0x200] = {};
    u64 Cycles = 0, Frame = 0;
    uint16_t VCount = 0, Control[2] = {0x8000, 0x8000};
    std::deque<u32> Fifo;
    u8* Ram = nullptr;
    void (*Send)(u32) = nullptr;
    u32 Requests = 0, Replies = 0;
    u32 HeldWord = 0, HeldFrame = 0;     /* respuesta de inicio retenida (ver Reply) */
    u64 HeldAt = 0;
    bool Dead = false;
    std::unique_ptr<melonDS::WMConsole> Guest;
    std::unique_ptr<melonDS::WMService> Service;

    u64 Real = 0, Played = 0;

    /* Reloj de la DS. Si la emulacion se queda parada (falta de memoria), ese tiempo no paso dentro del
     * juego: cada llamada avanza como mucho 50 ms, para que los plazos del wifi no venzan de golpe. */
    void Clock()
    {
        const u64 real = NowUs();
        if (!Real) Played = real;
        else Played += real - Real < 50000 ? real - Real : 50000;
        Real = real;
        const u64 us = Played;
        Cycles = us * 67027964ull / 1000000ull;
        const u64 line = (Cycles / 2) / 2130;
        VCount = line % 263;
        Frame = line / 263;
    }
};

Console* Wm;
std::mutex WmMutex;                       /* el informe lo lee desde otro hilo */
std::atomic<bool> WmStale{false};         /* partida nueva: el servicio empieza de cero */

/* ---- el juego borro su estado wifi sin cerrarlo (reinicio por software u otra cosa) ---- */
unsigned LastStatus = ~0u;                 /* como quedo el estado despues de la ultima vuelta del servicio */
struct Ipc { u32 ms, word; };
Ipc IpcRing[96];                           /* ultimos mensajes del ARM9 al ARM7, de cualquier tipo */
u32 IpcCount;

void DumpState(const char* when)
{
    if (!Wm || !Wm->Service) return;
    char text[320];
    Wm->Service->DebugState(text, sizeof text);
    std::lock_guard<std::mutex> lock(LogMutex);
    Dump.push_back(std::string(when) + " " + text);
    Keep(Dump.back().c_str());
    snprintf(text, sizeof text, "reenvios=%u destrabados=%u", Resends, Unblocked);
    Dump.emplace_back(text);
}

/* Se llama ANTES de dejar actuar al servicio: el unico que pudo cambiar el estado desde la ultima
 * vuelta es el juego. Un 9 o un 10 que pasa a 0 sin pedir el cierre es un estado borrado. */
void CheckWiped()
{
    if (WmStale || !Wm || !Wm->Service || LastStatus == ~0u || LastStatus < 2) return;
    /* los estados del WM van de 0 a 11: cualquier otro valor es memoria que el juego ya usa para otra cosa */
    const unsigned now_status = Wm->Service->GameStatus();
    if (now_status != 0 && now_status <= 11) return;
    u32 reset = 0;
    memcpy(&reset, Wm->Ram + 0x3FFC20, 4);         /* parametro que deja un reinicio por software */
    Note("BORRADO: el juego puso en %u su estado wifi (estaba en %u), parametro de reinicio=%08x", now_status, LastStatus, reset);
    const u32 n = IpcCount < 96 ? IpcCount : 96, now = u32(NowUs() / 1000);
    std::string line = "IPC antes del borrado (ms antes:palabra):";
    for (u32 i = 0; i < n; i++)
    {
        const Ipc& m = IpcRing[(IpcCount - n + i) % 96];
        char item[32];
        snprintf(item, sizeof item, " %u:%08x", now - m.ms, m.word);
        line += item;
        if (i % 8 == 7 || i + 1 == n) { AddLog(line.c_str()); line = "IPC"; }
    }
    DumpAll("estado borrado por el juego");
    LastStatus = ~0u;
    WmStale = true;                                /* el proximo arranque del wifi empieza limpio */
}

void DropStale()
{
    if (!WmStale.exchange(false) || !Wm) return;
    std::lock_guard<std::mutex> lock(WmMutex);
    seedless_mp_bind_wm(nullptr);
    delete Wm;
    Wm = nullptr;
}

unsigned Level(void* owner, unsigned cpu) { return cpu == 1 ? static_cast<Console*>(owner)->Fifo.size() : 0; }
u32 Peek(void* owner) { auto& f = static_cast<Console*>(owner)->Fifo; return f.empty() ? 0 : f.front(); }
void Pop(void* owner) { auto& f = static_cast<Console*>(owner)->Fifo; if (!f.empty()) f.pop_front(); }
void Deliver(Console* c, u32 word)
{
    Record('R', c->Ram, word);
    LastNotice = word;
    if (LogsOn() && !ReplyAt && ReplyNotes < 30) { ReplyAt = NowUs(); ReplyWord = word; }
    c->Send(word);
}

/* La respuesta a Initialize (funcion 0) salia dentro de la misma escritura del pedido, antes de que
 * el juego terminara de prepararse (Inazuma Eleven 3 aun no habia guardado su funcion en wm9+0x104;
 * en 64 bits ya esta al llegar la respuesta) y luego no pedia nada mas. Se retiene 2 cuadros. */
void Release(Console* c, bool now)
{
    if (!c->HeldWord) return;
    u32 frame = 0;
    memcpy(&frame, c->Ram + 0x3FFC3C, 4);
    const u64 waited = NowUs() - c->HeldAt;
    if (!now && frame - c->HeldFrame < 2 && waited < 200000) return;
    const u32 word = c->HeldWord;
    c->HeldWord = 0;                     /* antes de enviar: Send puede volver a entrar aqui */
    Note("RESPUESTA de inicio entregada tras %u cuadros, %llu ms", unsigned(frame - c->HeldFrame),
         (unsigned long long)(waited / 1000));
    Deliver(c, word);
}

void Reply(void* owner, u32 word)
{
    auto* c = static_cast<Console*>(owner);
    c->Replies++;
    Release(c, true);                    /* nunca se adelanta a una respuesta retenida */
    const u32 addr = word >> 6;
    uint16_t api = 0xFFFF;
    if ((addr >> 24) == 2 && (addr & 0x3FFFFF) + 2 <= 0x400000) memcpy(&api, c->Ram + (addr & 0x3FFFFF), 2);
    if ((api & 0x7FFF) == 0)
    {
        c->HeldWord = word;
        c->HeldAt = NowUs();
        memcpy(&c->HeldFrame, c->Ram + 0x3FFC3C, 4);
        return;
    }
    Deliver(c, word);
}
void Interrupt(void*, unsigned, unsigned) {}
void Stop(void* owner) { static_cast<Console*>(owner)->Dead = true; DumpAll("fallo del servicio"); Note("el servicio pidio detener la emulacion (se ignora)"); }
u8* At(void* owner, u32 a, u32 n)
{
    auto* c = static_cast<Console*>(owner);
    return (a >> 24) == 2 && (a & 0x3FFFFF) + n <= 0x400000 ? c->Ram + (a & 0x3FFFFF) : nullptr;
}
void Write8(void* o, u32 a, uint8_t v) { if (u8* p = At(o, a, 1)) *p = v; }
void Write16(void* o, u32 a, uint16_t v) { if (u8* p = At(o, a, 2)) memcpy(p, &v, 2); }
void Write32(void* o, u32 a, uint32_t v) { if (u8* p = At(o, a, 4)) memcpy(p, &v, 4); }

bool Create(u8* ram, const u8* mac, void (*send)(u32))
{
    Wm = new Console;
    LastStatus = ~0u;
    ReplyAt = 0;
    ReplyNotes = 0;
    TraceCount = DataRequests = 0;
    StuckNotice = 0;
    Tries = Resends = Unblocked = 0;
    Dumped = false;
    Wm->Ram = ram;
    Wm->Send = send;
    u8* own = Wm->Firmware + 0x36;
    memcpy(own, mac, 6);
    if ((own[0] & 1) || !(own[3] | own[4] | own[5]))
    {
        const u32 r = Random();
        const u8 made[6] = {0x00, 0x09, 0xBF, u8(r >> 8), u8(r >> 16), u8(r >> 24)};
        memcpy(own, made, 6);
    }
    Wm->Firmware[0x3C] = 0xFE;
    Wm->Firmware[0x3D] = 0x3F;
    Wm->Firmware[0x40] = 2;
    seedless_wm_host host{};
    host.owner = Wm;
    host.ram = ram;
    host.ram_mask = 0x3FFFFF;
    host.firmware = Wm->Firmware;
    host.cycles = &Wm->Cycles;
    host.frame = &Wm->Frame;
    host.vcount = &Wm->VCount;
    host.control[0] = &Wm->Control[0];
    host.control[1] = &Wm->Control[1];
    host.directory = "/storage/emulated/0/DraStic";
    host.level = Level;
    host.peek = Peek;
    host.pop = Pop;
    host.reply = Reply;
    host.interrupt = Interrupt;
    host.write8 = Write8;
    host.write16 = Write16;
    host.write32 = Write32;
    host.stop = Stop;
    Wm->Clock();
    Wm->Guest.reset(new melonDS::WMConsole(host));
    Wm->Service.reset(new melonDS::WMService(*Wm->Guest));
    seedless_mp_bind_wm(Wm);
    /* mientras no habia servicio nadie leia la cola de la sala (p. ej. al cambiar de juego, con la
     * otra instancia todavia enviando): al llenarse queda marcada como fallida y el servicio nuevo
     * moriria en su primer pedido. Se empieza con la cola vacia. */
    melonDS::Platform::MP_WMReset(Wm);
    Note("servicio de 64 bits creado, MAC %02x:%02x:%02x:%02x:%02x:%02x", own[0], own[1], own[2], own[3], own[4], own[5]);
    return true;
}

}   // namespace

namespace melonDS {
u64 WMConsole::TraceWMServiceEvent(const WMServiceTraceMetadata&, const u8*, u32, const u8*, u32) { return 0; }
void WMConsole::TraceBoundary() {}
}

namespace melonDS::Platform {
void Log(LogLevel level, const char* format, ...)
{
    if (level == LogLevel::Debug || !LogsOn()) return;
    char text[320];
    va_list args;
    va_start(args, format);
    vsnprintf(text, sizeof text, format, args);
    va_end(args);
    AddLog(text);
}
struct Mutex { std::mutex m; };
Mutex* Mutex_Create() { return new Mutex; }
void Mutex_Free(Mutex* x) { delete x; }
void Mutex_Lock(Mutex* x) { x->m.lock(); }
void Mutex_Unlock(Mutex* x) { x->m.unlock(); }
u64 GetMSCount() { return NowUs() / 1000; }
}

/* ---- entradas desde wfcdiag.c (siempre en el hilo de emulacion, salvo el registro) ---- */
static bool busy;
static void Tick();
/* v51: el motor de 32 bits llama a wm64_tick en cada mensaje ARM9/ARM7, y cada vuelta completa del
 * servicio lee la red. En la v50 se llevaba ~3 de cada 5 s en la Sala Union. Se limita a una vuelta
 * cada 500 us; los pedidos del juego (wm64_request) se atienden sin esperar. */
constexpr u64 PassEveryUs = 500;
constexpr u64 FrameWaitUs = 10000;       /* maximo de espera por cuadro (ver Tick) */
constexpr u64 FrameWaitMinUs = 3000;     /* minimo cuando el juego va lento */
static u64 LastPass;
static unsigned Calls, Passes;

extern "C" void wm64_tick(void)
{
    if (!busy) { CheckWiped(); DropStale(); }
    Calls++;
    if (!busy && Wm && !Wm->Dead) Release(Wm, false);
    if (NowUs() - LastPass < PassEveryUs) return;
    Tick();
}

/* una vuelta del servicio. No lo descarta: wm64_request lo sigue usando despues de llamarla */
/* v50, solo medicion: cada 5 s anota a que velocidad va el juego y en que se va el tiempo del hilo
 * de emulacion. "cuadros" sale del contador de VBlank que el propio juego lleva en 0x027FFC3C
 * (NitroSDK); 60 = velocidad normal. "espera" es el tiempo dormido aguardando datos de la sala. */
static void Pace(u64 spentUs, unsigned sleptUs)
{
    if (!LogsOn()) return;
    static u64 start, spent, waited, cpuStart;
    static u32 frames;
    timespec t{};
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t);
    const u64 cpu = u64(t.tv_sec) * 1000000 + t.tv_nsec / 1000, now = NowUs();
    u32 count = 0;
    memcpy(&count, Wm->Ram + 0x3FFC3C, 4);
    spent += spentUs;
    waited += sleptUs;
    if (start && now - start < 5000000) return;
    if (start)
    {
        const u64 wall = now - start;
        const u64 service = spent > waited ? spent - waited : 0;
        Note("RITMO cuadros=%.1f/s servicio=%llu ms espera=%llu ms cpu_hilo=%llu%% intervalo=%llu ms estado=%u llamadas=%u vueltas=%u",
             (count - frames) * 1e6 / wall, (unsigned long long)(service / 1000), (unsigned long long)(waited / 1000),
             (unsigned long long)((cpu - cpuStart) * 100 / wall), (unsigned long long)(wall / 1000), LastStatus, Calls, Passes);
    }
    Calls = Passes = 0;
    start = now;
    cpuStart = cpu;
    frames = count;
    spent = waited = 0;
}

static void Tick()
{
    if (busy || !Wm || Wm->Dead) return;
    /* la emulacion llama aqui todo el tiempo: un hueco largo es que esta instancia se quedo parada.
     * fallos = paginas que hubo que traer del almacenamiento (falta de memoria) durante el hueco. */
    if (LogsOn())
    {
        static u64 last;
        static long lastFaults;
        static unsigned noted;
        const u64 now = NowUs();
        if (last && now - last > 250000 && DataRequests && noted < 60)
        {
            const long faults = MajorFaults();
            char text[120];
            snprintf(text, sizeof text, "PAUSA de la emulacion: %llu ms, fallos=%ld",
                     (unsigned long long)((now - last) / 1000), faults - lastFaults);
            AddLog(text);
            lastFaults = faults;
            noted++;
        }
        else if (!lastFaults) lastFaults = MajorFaults();
        last = now;
    }
    busy = true;
    const u64 began = NowUs();
    LastPass = began;
    Passes++;
    const unsigned sleptBefore = seedless_wm_slept_us;
    Wm->Clock();
    /* La version de 64 bits fija un plazo en cada cuadro y, con una ronda pendiente, el servicio espera
     * ahi la respuesta del otro. En 32 bits no se fijaba (espera=0 ms): cada paso de la ronda aguardaba
     * al siguiente mensaje IPC, salian unas 40 rondas/s para 60 envios/s y se perdia cerca de un tercio
     * (error 10 en el anfitrion, 15 en el invitado; Inazuma Eleven 3 no pasaba de "Espera unos instantes"). */
    {
        static u32 deadlineFrame = ~0u, windowFrame;
        static u64 windowStart, budget = FrameWaitUs;
        u32 frame = 0;
        memcpy(&frame, Wm->Ram + 0x3FFC3C, 4);
        if (frame != deadlineFrame)
        {
            deadlineFrame = frame;
            const u64 now = NowUs();
            /* esperar quita tiempo a la emulacion: cada 30 cuadros, si fue a menos de ~58/s se espera
             * menos; si va a velocidad normal se recupera el maximo */
            if (!windowStart || frame < windowFrame) { windowStart = now; windowFrame = frame; }
            else if (frame - windowFrame >= 30)
            {
                if (now - windowStart > u64(frame - windowFrame) * 17200)
                    budget = budget > FrameWaitMinUs + 1000 ? budget - 1000 : FrameWaitMinUs;
                else budget = budget + 1000 < FrameWaitUs ? budget + 1000 : FrameWaitUs;
                windowStart = now;
                windowFrame = frame;
            }
            Wm->Service->SetFrameDeadline(now + budget);
        }
    }
    Wm->Service->Poll();
    Wm->Service->PollHost();
    if (ReplyAt && NowUs() - ReplyAt > 1000000)
    {
        Note("RESPUESTA palabra=%08x leida=%s", unsigned(ReplyWord), (Wm->Ram[0x3FFF96] & 1) ? "NO" : "si");
        ReplyAt = 0;
        ReplyNotes++;
    }
    {
        static unsigned last = ~0u, changes;
        static bool quiet;
        const unsigned status = Wm->Service->GameStatus();
        LastStatus = status;
        if (status != last && changes < 300)
        {
            Note("ESTADO del wifi del juego: %u -> %u", last == ~0u ? 0u : last, status);
            last = status;
            changes++;
        }
        const bool stopped = DataRequests > 300 && NowUs() - LastData > 500000;
        if (stopped != quiet)
        {
            quiet = stopped;
            char text[320];
            Wm->Service->DebugState(text, sizeof text);
            Note("DATOS %s | %s", stopped ? "detenidos hace 500 ms" : "vuelven", text);
        }
    }
    if (DataRequests > 300 && NowUs() - LastData > 2000000) DumpAll("datos detenidos");
    if (Dumped && DumpedAt && NowUs() - DumpedAt > 8000000) { DumpedAt = 0; DumpState("8 s despues:"); }
    Pace(NowUs() - began, seedless_wm_slept_us - sleptBefore);
    busy = false;
}

static std::atomic<bool> WifiUsed{false}; /* el juego abierto ya pidio algo al wifi */

/* pedido del ARM9 (etiqueta 10). Devuelve 1: el motor no debe verlo */
extern "C" int wm64_request(u8* ram, const u8* mac, u32 word, void (*send)(u32))
{
    if (!ram) return 0;
    CheckWiped();
    DropStale();
    /* un servicio nuevo solo puede empezar con Initialize (0) o Enable (3): con cualquier otro pedido
     * se quedaria fuera de la sala hasta cargar otro juego */
    if (!Wm)
    {
        const u32 addr = word >> 6;
        uint16_t api = 0xFFFF;
        if ((addr >> 24) == 2 && (addr & 0x3FFFFF) + 2 <= 0x400000) memcpy(&api, ram + (addr & 0x3FFFFF), 2);
        if (api != 0 && api != 3) return 0;
        Create(ram, mac, send);
    }
    Wm->Clock();
    Wm->Requests++;
    WifiUsed = true;
    Record('P', ram, word);
    if (Wm->Fifo.size() >= 64) { Note("cola de pedidos llena"); return 1; }
    Wm->Fifo.push_back(word);
    Wm->Service->Capture(word);
    Tick();
    if (!Wm->Fifo.empty() && !Wm->Service->BlocksARM7())      /* no reconocio el juego: lo atiende el motor */
    {
        Wm->Fifo.clear();
        return 0;
    }
    return 1;
}

extern "C" void wm64_report(void* file)
{
    FILE* f = static_cast<FILE*>(file);
    std::lock_guard<std::mutex> guard(WmMutex);
    /* la sala y su registro se escriben siempre: una caida en el menu tambien tiene que quedar anotada */
    if (!Wm) fprintf(f, "wm64: el juego todavia no uso el modo inalambrico\n");
    else fprintf(f, "wm64: pedidos=%u respuestas=%u en cola=%zu\n", Wm->Requests, Wm->Replies, Wm->Fifo.size());
    fprintf(f, "proceso: %d\n", int(getpid()));
    static char room[4096];
    if (seedless_mp_snapshot(room, sizeof room) < sizeof room) fprintf(f, "sala: %s\n", room);
    std::lock_guard<std::mutex> lock(LogMutex);
    for (const auto& line : LogFirst) fprintf(f, "%s\n", line.c_str());
    if (!LogLast.empty()) fprintf(f, "--- ultimas lineas ---\n");
    for (const auto& line : LogLast) fprintf(f, "%s\n", line.c_str());
    for (const auto& line : Dump) fprintf(f, "%s\n", line.c_str());
}

/* cada mensaje del ARM9 al ARM7. La etiqueta son los 5 bits bajos; 12 es el sistema (reinicio) */
static WmIpcTrace Ipc32;
static void TraceIpc(int from7, u32 word)
{
    if (LogsOn()) Ipc32.Add(from7, word, NowUs() / 1000, [](const char* text) { AddLog(text); });
}
extern "C" void wm64_ipc7(u32 word) { TraceIpc(1, word); }

extern "C" void wm64_ipc(u32 word)
{
    TraceIpc(0, word);
    IpcRing[IpcCount++ % 96] = {u32(NowUs() / 1000), word};
    static unsigned noted;
    if ((word & 31u) == 12u && noted < 40) { noted++; Note("IPC de sistema del juego: %08x", word); }
}

/* un mensaje WM que el motor de 32 bits manda por su cuenta al juego */
extern "C" void wm64_engine(u32 word) { if (Wm) Record('M', Wm->Ram, word); }

static std::atomic<bool> GameSeen{false};
/* en linea hasta cargar otro juego, aunque el juego apague el wifi y el servicio se descarte */
extern "C" int seedless_wfc_online;
static std::atomic<bool> OnlineSeen{false};
extern "C" int wm64_online(void) { if (seedless_wfc_online) OnlineSeen = true; return OnlineSeen ? 1 : 0; }
extern "C" int wm64_wifi_used(void) { return WifiUsed ? 1 : 0; }
extern "C" void wm64_new_game(void) { WmStale = true; GameSeen = true; Ipc32 = WmIpcTrace(); WifiUsed = false; OnlineSeen = false; seedless_wfc_online = 0; }
extern "C" int wm64_game_seen(void) { return GameSeen ? 1 : 0; }

/* Cuanta memoria usa esta instancia y en que: se agrega a DraStic/wfc_cierres.txt cuando cambia mucho.
 * No se borra al reiniciar, asi que queda aunque Android cierre el proceso. */
extern "C" void wm64_memory(int second)
{
    if (GameSeen)
    {
        const char* dir = SharedDir();
        const std::string state = caida::Watch(dir, second ? "_2" : "");
        if (!state.empty()) AddLog(state.c_str());
        /* memoria libre de todo el telefono, cada 15 s */
        static u64 lastInfo;
        if (NowUs() - lastInfo > 15000000)
        {
            lastInfo = NowUs();
            long available = 0, swap = 0;
            if (FILE* m = fopen("/proc/meminfo", "r"))
            {
                char row[128];
                while (fgets(row, sizeof row, m))
                {
                    sscanf(row, "MemAvailable: %ld", &available);
                    sscanf(row, "SwapFree: %ld", &swap);
                }
                fclose(m);
            }
            Note("TELEFONO memoria libre=%ld MB, intercambio libre=%ld MB, fallos=%ld", available / 1024, swap / 1024,
                 MajorFaults());
        }
    }
    static long last;
    char line[512];
    long rss = 0;
    if (FILE* s = fopen("/proc/self/status", "r"))
    {
        while (fgets(line, sizeof line, s))
            if (!strncmp(line, "VmRSS:", 6)) sscanf(line + 6, "%ld", &rss);
        fclose(s);
    }
    if (!rss || (last && labs(rss - last) < 100 * 1024)) return;
    last = rss;

    std::vector<std::pair<std::string, long>> maps;
    if (FILE* s = fopen("/proc/self/smaps", "r"))
    {
        std::string name;
        while (fgets(line, sizeof line, s))
        {
            unsigned long long from, to;
            char perms[8];
            int at = 0;
            long kb;
            if (sscanf(line, "%llx-%llx %7s %*s %*s %*s %n", &from, &to, perms, &at) == 3)
            {
                name = at && line[at] ? line + at : "(sin nombre)";
                while (!name.empty() && name.back() == '\n') name.pop_back();
                if (name.empty()) name = "(sin nombre)";
            }
            else if (sscanf(line, "Rss: %ld", &kb) == 1 && kb)
            {
                size_t i = 0;
                while (i < maps.size() && maps[i].first != name) i++;
                if (i == maps.size()) maps.emplace_back(name, 0);
                maps[i].second += kb;
            }
        }
        fclose(s);
    }
    std::sort(maps.begin(), maps.end(), [](const std::pair<std::string, long>& a, const std::pair<std::string, long>& b) {
        return a.second > b.second; });

    FILE* f = fopen((std::string(SharedDir()) + "/wfc_cierres.txt").c_str(), "a");
    if (!f) f = fopen("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_cierres.txt", "a");
    if (!f) return;
    const time_t now = time(nullptr);
    tm local{};
    localtime_r(&now, &local);
    fprintf(f, "MEMORIA %02d:%02d:%02d instancia %d pid=%d total=%ldMB juego=%d\n", local.tm_hour, local.tm_min,
            local.tm_sec, second ? 2 : 1, int(getpid()), rss / 1024, GameSeen ? 1 : 0);
    for (size_t i = 0; i < maps.size() && i < 8; i++)
        fprintf(f, "  %ldMB %s\n", maps[i].second / 1024, maps[i].first.c_str());
    fclose(f);
}

extern "C" void wm64_note(const char* text) { AddLog(text); }
