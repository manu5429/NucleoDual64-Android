/* Registro de caidas: anota la ultima senal fatal (donde y en que direccion) y pasa la senal
 * al manejador que ya habia. Si la app muere, el archivo conserva la que la mato.
 * Dentro del manejador solo se usan llamadas seguras para senales. */
#pragma once
#include <signal.h>
#include <ucontext.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <cerrno>
#include <string>

namespace caida {
static const int Signals[] = { SIGSEGV, SIGBUS, SIGILL, SIGABRT, SIGFPE };
static struct sigaction Previous[5];
static int Fd = -1;
static unsigned Count;
static off_t Start;

static char* Text(char* p, const char* s) { while (*s) *p++ = *s++; return p; }
static char* Hex(char* p, const char* name, unsigned long v)
{
    p = Text(p, name);
    for (int i = int(sizeof v) * 2 - 1; i >= 0; i--) *p++ = "0123456789abcdef"[(v >> (i * 4)) & 15];
    return p;
}

static void Handler(int sig, siginfo_t* info, void* context)
{
    unsigned long pc = 0, lr = 0, sp = 0;
#ifdef __arm__
    const ucontext_t* uc = static_cast<const ucontext_t*>(context);
    pc = uc->uc_mcontext.arm_pc; lr = uc->uc_mcontext.arm_lr; sp = uc->uc_mcontext.arm_sp;
#endif
    char out[256], *p = out;
    p = Hex(p, "senal=", sig);
    p = Hex(p, " codigo=", info->si_code);
    p = Hex(p, " direccion=", reinterpret_cast<unsigned long>(info->si_addr));
    p = Hex(p, " pc=", pc);
    p = Hex(p, " lr=", lr);
    p = Hex(p, " sp=", sp);
    p = Hex(p, " hilo=", syscall(SYS_gettid));
    p = Hex(p, " hora_unix=", time(nullptr));
    p = Hex(p, " numero=", ++Count);
    p = Text(p, "\n");
    if (Fd >= 0 && pwrite(Fd, out, p - out, Start) < 0) Fd = -1;

    for (int i = 0; i < 5; i++)
    {
        if (Signals[i] != sig) continue;
        const struct sigaction& old = Previous[i];
        if (old.sa_flags & SA_SIGINFO) { old.sa_sigaction(sig, info, context); return; }
        if (old.sa_handler == SIG_IGN) return;
        if (old.sa_handler != SIG_DFL) { old.sa_handler(sig); return; }
        sigaction(sig, &old, nullptr);      /* por defecto: al volver se repite y el sistema cierra la app */
        if (info->si_code <= 0) raise(sig);
        return;
    }
}

/* Se llama cada pocos segundos con el juego abierto. La primera vez instala el registro (el motor ya puso
 * sus manejadores) y devuelve que paso; despues solo avisa, una vez, si otro manejador lo reemplazo.
 * Guarda como *_anterior una caida que haya dejado el proceso anterior. */
static std::string Watch(const std::string& dir, const char* suffix)
{
    static bool done, installed, replaced;
    if (done)
    {
        struct sigaction now;
        if (installed && !replaced && !sigaction(SIGSEGV, nullptr, &now) && now.sa_sigaction != Handler)
        {
            replaced = true;
            return "registro de caidas: otro manejador lo reemplazo";
        }
        return "";
    }
    done = true;
    const std::string log = dir + "/wfc_caida" + suffix + ".txt";
    const std::string map = dir + "/wfc_mapa" + suffix + ".txt";
    const std::string old = dir + "/wfc_caida_anterior" + suffix + ".txt";
    const std::string oldMap = dir + "/wfc_mapa_anterior" + suffix + ".txt";
    if (FILE* f = fopen(log.c_str(), "r"))
    {
        char text[256];
        bool used = false;
        while (fgets(text, sizeof text, f)) if (strstr(text, "senal=")) used = true;
        fclose(f);
        if (used) { rename(log.c_str(), old.c_str()); rename(map.c_str(), oldMap.c_str()); }
    }
    Fd = open(log.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (Fd < 0) return "registro de caidas: no se pudo crear " + log + " (error " + std::to_string(errno) + ")";
    /* primera linea: el archivo nunca queda vacio y se ve que el registro se activo */
    char head[96];
    const int n = snprintf(head, sizeof head, "registro activo pid=%d\n", int(getpid()));
    if (write(Fd, head, n) == n) Start = n;
    /* mapa de las bibliotecas cargadas, para traducir pc y lr */
    FILE* in = fopen("/proc/self/maps", "r");
    FILE* out = fopen(map.c_str(), "w");
    char line[512];
    while (in && out && fgets(line, sizeof line, in))
        if (strstr(line, "r-x")) fputs(line, out);
    if (in) fclose(in);
    if (out) fclose(out);
    for (int i = 0; i < 5; i++)
    {
        struct sigaction action;
        memset(&action, 0, sizeof action);
        sigemptyset(&action.sa_mask);
        action.sa_sigaction = Handler;
        action.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESTART;
        sigaction(Signals[i], &action, &Previous[i]);
    }
    installed = true;
    return "registro de caidas: activo en " + log;
}
}
