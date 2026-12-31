/*
 * JNI layer: implements every native method of com.dsemu.drastic.DraSticJNI
 * (and com.dsemu.drastic.Multiplayer) on top of the SeedlessDS-Core C API.
 */
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <arpa/inet.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <sys/ioctl.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <android/log.h>
#include <dlfcn.h>
#include <stdarg.h>
#include <time.h>

#include "seedlessds/nds.h"
#include "seedlessds/platform.h"
#include "seedlessds/script.h"
#include "seedlessds/multiplayer.h"

#define DRASTIC(ret, name) \
    JNIEXPORT ret JNICALL Java_com_dsemu_drastic_DraSticJNI_##name
#define MULTI(ret, name) \
    JNIEXPORT ret JNICALL Java_com_dsemu_drastic_Multiplayer_##name

static nds_t *g_nds;
static volatile int g_paused; /* 1 mientras el emulador esta en pausa (el detector de congelamiento lo ignora) */
static uint32_t g_api_level = 24;

static nds_t *machine(void)
{
    if (g_nds == NULL)
        g_nds = nds_create(nds_platform_default(), g_api_level, 0);
    return g_nds;
}

#define TAG "DraSticArm64"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

/* ---- diagnostics ------------------------------------------------------
 * The core logs through __android_log_print/vprint. We define those two
 * functions here (the library is linked with -Bsymbolic so the core binds to
 * these), keep the text in a ring buffer, forward it to the real liblog and
 * periodically save the buffer to files the user can read. */

/* Interruptor general de logs nativos: 0 = nada va al anillo, a logcat ni a archivos
 * (drastic_log*, drastic_life_native*, drastic_log_crash). Compilar con -DDRASTIC_LOGS=1 para reactivar. */
#ifndef DRASTIC_LOGS
#define DRASTIC_LOGS 0
#endif

#define RING_SIZE (512 * 1024)
static char g_ring[RING_SIZE];
static size_t g_ring_len;
static pthread_mutex_t g_ring_mu = PTHREAD_MUTEX_INITIALIZER;

static void ring_append(const char *text, size_t n)
{
    pthread_mutex_lock(&g_ring_mu);
    if (n >= RING_SIZE / 2)
        n = RING_SIZE / 2 - 1;
    if (g_ring_len + n >= RING_SIZE) {
        size_t keep = RING_SIZE / 2;
        memmove(g_ring, g_ring + g_ring_len - keep, keep);
        g_ring_len = keep;
    }
    memcpy(g_ring + g_ring_len, text, n);
    g_ring_len += n;
    pthread_mutex_unlock(&g_ring_mu);
}

typedef int (*real_vprint_fn)(int, const char *, const char *, va_list);

int __android_log_vprint(int prio, const char *tag, const char *fmt, va_list ap)
{
    static real_vprint_fn real;
    char line[1100];

    if (!DRASTIC_LOGS)
        return 0;
    /* Las lineas "cartfw" (lecturas del cartucho, escrituras a registros, cartdiag...) son miles por segundo y llenaban
       el anillo, borrando las lineas utiles (reconDS3D). Se descartan todas; los 'tick' y 'cartfw cpu' del hilo de
       diagnostico usan otra etiqueta y se conservan. */
    if (tag != NULL && strcmp(tag, "cartfw") == 0)
        return 0;
    struct timespec ts;
    va_list copy;
    int off;

    clock_gettime(CLOCK_MONOTONIC, &ts);
    off = snprintf(line, sizeof line, "[%ld.%03ld] %d %s: ", (long)ts.tv_sec,
                   ts.tv_nsec / 1000000L, prio, tag != NULL ? tag : "?");
    if (off < 0) off = 0;
    va_copy(copy, ap);
    int m = vsnprintf(line + off, sizeof line - (size_t)off - 2, fmt != NULL ? fmt : "", copy);
    va_end(copy);
    if (m < 0) m = 0;
    size_t total = (size_t)off + (size_t)m;
    if (total > sizeof line - 2) total = sizeof line - 2;
    line[total++] = '\n';
    ring_append(line, total);

    if (real == NULL)
        real = (real_vprint_fn)dlsym(RTLD_NEXT, "__android_log_vprint");
    if (real != NULL)
        return real(prio, tag, fmt, ap);
    return 0;
}

int __android_log_print(int prio, const char *tag, const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    int r = __android_log_vprint(prio, tag, fmt, ap);
    va_end(ap);
    return r;
}

int __android_log_write(int prio, const char *tag, const char *text)
{
    return __android_log_print(prio, tag, "%s", text != NULL ? text : "");
}

/* 1 = crear drastic_log*.txt (log del motor, con su copia _prev tras un cierre). */
#ifndef DRASTIC_FILE_LOGS
#define DRASTIC_FILE_LOGS 0
#endif

static void dump_log(void)
{
#if !DRASTIC_FILE_LOGS
    return;
#endif
    char *copy;
    size_t len;
    char pkg[160] = "";
    char path[400];
    FILE *f;
    int fd;

    pthread_mutex_lock(&g_ring_mu);
    len = g_ring_len;
    copy = (char *)malloc(len + 1);
    if (copy != NULL)
        memcpy(copy, g_ring, len);
    pthread_mutex_unlock(&g_ring_mu);
    if (copy == NULL)
        return;

    fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd >= 0) {
        ssize_t n = read(fd, pkg, sizeof pkg - 1);
        close(fd);
        pkg[n > 0 ? n : 0] = 0;
    }
    /* the second instance (process ":b") writes its own file, so they do not overwrite each other */
    char *colon = strchr(pkg, ':');
    const char *name = colon != NULL ? "drastic_log_2.txt" : "drastic_log.txt";
    if (colon != NULL) *colon = 0;

    /* carpeta de datos de DraStic (la misma de system/, config/...), subcarpeta "logs" (solo para pruebas) */
    snprintf(path, sizeof path, "DraStic/logs/%s", name);
    f = (FILE *)platform_file_open(path, "w");
    if (f == NULL) {
        /* la carpeta logs no se pudo abrir: probar la raiz de la carpeta de datos de DraStic */
        snprintf(path, sizeof path, "DraStic/%s", name);
        f = (FILE *)platform_file_open(path, "w");
    }
    if (f == NULL && pkg[0] != 0) {
        /* ultimo recurso para no perder el log: la carpeta propia de la app */
        snprintf(path, sizeof path, "/storage/emulated/0/Android/data/%s/files/%s", pkg, name);
        f = fopen(path, "w");
    }
    if (f != NULL) {
        fputs("DraStic arm64 log\n", f);
        fwrite(copy, 1, len, f);
        fclose(f);
    }
    free(copy);
}

extern int seedless_boot_firmware_with_cart;
extern void seedless_dbg_state(char *buf, size_t n);
extern void seedless_dbg_state2(char *buf, size_t n);
extern void seedless_dbg_code_dump(void);

/* ---- crash log ---------------------------------------------------------
 * The log file is normally saved every 6 s, so a crash a few seconds after
 * start lost everything. This handler writes the ring buffer to the log file
 * at the moment of the crash (plain open/write), then hands the signal to the
 * previous handler so the normal crash report still happens. */
#include <signal.h>
#include <sys/stat.h>
extern void seedless_jit_diag(void);
static struct sigaction g_old_sa[NSIG];
static char g_crash_name[96];
static volatile int g_in_crash;


/* ---- backtrace en el cierre ---------------------------------------------
 * Escribe en el anillo de log quien envio la senal y la pila de llamadas del hilo que la recibio. */
#include <unwind.h>
#include <sys/syscall.h>
#include <sys/prctl.h>
typedef struct { int n; } bt_state_t;
static _Unwind_Reason_Code bt_step(struct _Unwind_Context *ctx, void *arg)
{
    bt_state_t *st = (bt_state_t *)arg;
    uintptr_t pc = _Unwind_GetIP(ctx);
    Dl_info di;
    char line[300];
    int n;

    if (pc == 0 || st->n >= 40)
        return _URC_END_OF_STACK;
    if (dladdr((void *)pc, &di) && di.dli_fname != NULL) {
        const char *base = strrchr(di.dli_fname, '/');
        base = base != NULL ? base + 1 : di.dli_fname;
        n = snprintf(line, sizeof line, "[crash] 4 DraSticArm64: cartfw bt #%02d pc=%p %s+0x%lx (%s)\n",
                     st->n, (void *)pc, base,
                     (unsigned long)(pc - (uintptr_t)di.dli_fbase),
                     di.dli_sname != NULL ? di.dli_sname : "?");
    } else {
        n = snprintf(line, sizeof line, "[crash] 4 DraSticArm64: cartfw bt #%02d pc=%p\n", st->n, (void *)pc);
    }
    if (n > 0)
        ring_append(line, (size_t)(n < (int)sizeof line ? n : (int)sizeof line - 1));
    st->n++;
    return _URC_NO_REASON;
}

static void crash_log_who(int sig, siginfo_t *si)
{
    char line[300], comm[24] = "?";
    int n;
    bt_state_t st = { 0 };

    prctl(PR_GET_NAME, (unsigned long)comm, 0, 0, 0);
    n = snprintf(line, sizeof line, "[crash] 4 DraSticArm64: cartfw crash thread tid=%ld name=%s pid=%d\n",
                 (long)syscall(SYS_gettid), comm, (int)getpid());
    if (n > 0) ring_append(line, (size_t)n);
    if (si != NULL && si->si_code <= 0) {
        /* SI_USER (0), SI_QUEUE (-1), SI_TKILL (-6): la senal la envio un proceso; si_pid/si_uid son validos */
        n = snprintf(line, sizeof line,
            "[crash] 4 DraSticArm64: cartfw crash sender: pid=%d uid=%d (%s) code=%d\n",
            (int)si->si_pid, (int)si->si_uid,
            (int)si->si_pid == (int)getpid() ? "el propio proceso" : "OTRO proceso", si->si_code);
        if (n > 0) ring_append(line, (size_t)n);
    }
    (void)sig;
    alarm(3);   /* si el desenrollado se cuelga, el proceso muere en 3 s en vez de quedarse colgado */
    _Unwind_Backtrace(bt_step, &st);
    alarm(0);
}

static void crash_log_handler(int sig, siginfo_t *si, void *uc)
{
    (void)uc;
    if (!__atomic_exchange_n(&g_in_crash, 1, __ATOMIC_ACQ_REL)) {
        char st[700], hdr[256];
        int n = snprintf(hdr, sizeof hdr, "[crash] 4 DraSticArm64: cartfw crash: signal=%d code=%d fault_addr=%p\n",
                         sig, si != NULL ? si->si_code : 0, si != NULL ? si->si_addr : NULL);
        if (n > 0)
            ring_append(hdr, (size_t)n);
        crash_log_who(sig, si);
        if (g_nds != NULL && seedless_boot_firmware_with_cart != 0) {
            seedless_dbg_state(st, sizeof st);
            n = snprintf(hdr, sizeof hdr, "[crash] 4 DraSticArm64: ");
            ring_append(hdr, (size_t)n);
            ring_append(st, strlen(st));
            ring_append("\n", 1);
        }
        if (sig == SIGILL && si != NULL && si->si_addr != NULL) {
            /* the illegal instruction is in JIT-generated code: dump the host words around it */
            uintptr_t fa = (uintptr_t)si->si_addr;
            if ((fa & 0xfffu) >= 32u && (fa & 0xfffu) < 0xfe0u) {
                const uint32_t *w = (const uint32_t *)(fa - 32u);
                n = snprintf(hdr, sizeof hdr,
                    "[crash] 4 DraSticArm64: cartfw host code at fault-32: %08x %08x %08x %08x %08x %08x %08x %08x [FAULT]%08x %08x\n",
                    w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9]);
                if (n > 0) ring_append(hdr, (size_t)n);
            }
        }
        if (g_nds != NULL)
            seedless_jit_diag();
        if (DRASTIC_FILE_LOGS) {
            /* mejor esfuerzo: pasa por la capa de archivos de la app (DraStic/logs). Si algo se bloquea,
             * alarm() mata el proceso a los 3 s en vez de dejarlo colgado. */
            FILE *cf;
            alarm(3);
            cf = (FILE *)platform_file_open(g_crash_name[0] ? g_crash_name : "DraStic/logs/drastic_log_crash.txt", "w");
            if (cf != NULL) {
                fputs("DraStic arm64 log (cierre inesperado)\n", cf);
                fwrite(g_ring, 1, g_ring_len, cf);
                fclose(cf);
            }
            alarm(0);
        }
    }
    if (sig > 0 && sig < NSIG)
        sigaction(sig, &g_old_sa[sig], NULL);   /* returning re-raises into the previous handler */
}

/* ---- stuck sampler ------------------------------------------------------
 * If the frame counter stops advancing, signal the emulation threads and log
 * where each one is (host pc + symbol), so a hang can be located. */
#include <dlfcn.h>
#include <dirent.h>
#include <ucontext.h>
#include <sys/syscall.h>
#include <sys/prctl.h>

static void sample_handler(int sig, siginfo_t *si, void *ucv)
{
    char name[20] = "?", line[300];
    unsigned long pc = 0, lr = 0, sp = 0;
    Dl_info di;
    const char *sym = "";
    unsigned long off = 0;
    (void)sig; (void)si;
    prctl(PR_GET_NAME, (unsigned long)name, 0, 0, 0);
#if defined(__aarch64__)
    {
        ucontext_t *u = (ucontext_t *)ucv;
        pc = (unsigned long)u->uc_mcontext.pc;
        lr = (unsigned long)u->uc_mcontext.regs[30];
        sp = (unsigned long)u->uc_mcontext.sp;
    }
#else
    (void)ucv;
#endif
    memset(&di, 0, sizeof di);
    if (dladdr((void *)pc, &di) && di.dli_sname != NULL) {
        sym = di.dli_sname;
        off = pc - (unsigned long)di.dli_saddr;
    }
    {
        int n = snprintf(line, sizeof line,
                         "[sample] 4 DraSticArm64: cartfw sample tid=%d name=%s pc=%lx lr=%lx sp=%lx %s+%lu\n",
                         (int)syscall(SYS_gettid), name, pc, lr, sp, sym, off);
        if (n > 0) ring_append(line, (size_t)n);
    }
}

static void sample_threads(void)
{
    DIR *d = opendir("/proc/self/task");
    struct dirent *e;
    int self = (int)syscall(SYS_gettid), pid = (int)getpid();
    if (d == NULL)
        return;
    while ((e = readdir(d)) != NULL) {
        int tid = atoi(e->d_name);
        char path[64], comm[32] = "";
        int fd;
        if (tid <= 0 || tid == self || tid == pid)
            continue;
        snprintf(path, sizeof path, "/proc/self/task/%d/comm", tid);
        fd = open(path, O_RDONLY);
        if (fd >= 0) {
            ssize_t n = read(fd, comm, sizeof comm - 1);
            close(fd);
            comm[n > 0 ? n : 0] = 0;
        }
        if (strncmp(comm, "Thread-", 7) != 0 && strncmp(comm, "m.dsemu.dra", 11) != 0)
            continue;
        syscall(SYS_tgkill, pid, tid, SIGVTALRM);
        usleep(20000);
    }
    closedir(d);
}

static void install_crash_log(void)
{
    static int done;
    char pkg[160] = "";
    int fd;
    struct sigaction sa;
    static const int sigs[] = { SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT };

    if (done)
        return;
    done = 1;
    fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd >= 0) {
        ssize_t n = read(fd, pkg, sizeof pkg - 1);
        close(fd);
        pkg[n > 0 ? n : 0] = 0;
    }
    snprintf(g_crash_name, sizeof g_crash_name, "DraStic/logs/%s",
             strchr(pkg, ':') != NULL ? "drastic_log_2_crash.txt" : "drastic_log_crash.txt");
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = crash_log_handler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (size_t i = 0; i < sizeof sigs / sizeof sigs[0]; i++)
        sigaction(sigs[i], &sa, &g_old_sa[sigs[i]]);
    {
        struct sigaction ss;
        memset(&ss, 0, sizeof ss);
        ss.sa_sigaction = sample_handler;
        ss.sa_flags = SA_SIGINFO | SA_RESTART;
        sigemptyset(&ss.sa_mask);
        sigaction(SIGVTALRM, &ss, NULL);
    }
}

static void diag_cfg_load(void);
static void auto_tick(void);
static void start_det_thread(void);

static void *dump_thread(void *arg)
{
    (void)arg;
    /* every 2 s: log the frame state; every 6 s: save the log file (90 minutes) */
    for (int i = 0; i < 2700; i++) {   /* 90 minutos */
        sleep(2);
        auto_tick();
        if (g_nds != NULL) {
            nds_frame_info_t fi;
            memset(&fi, 0, sizeof fi);
            nds_frame_info(g_nds, &fi);
            {
                static unsigned last_frame = 0xffffffffu;
                static int same, reports;
                if (fi.frame_counter == last_frame && fi.frame_counter != 0 && !g_paused) same++; else same = 0;
                last_frame = fi.frame_counter;
                if (same >= 2 && reports < 6) {
                    reports++;
                    LOGI("cartfw stuck: frame=%u stopped for %d ticks, sampling threads", (unsigned)fi.frame_counter, same);
                    if (reports == 1)
                        seedless_jit_diag();
                    sample_threads();
                }
            }
            LOGI("tick %d: frame=%u state=%u loading=%u%% lid=%d notice=%d", i,
                 (unsigned)fi.frame_counter, (unsigned)fi.state, (unsigned)fi.loading_percent,
                 fi.lid_closed, fi.notice);
            {
                const void *top = NULL, *bot = NULL;
                nds_screen_buffers(g_nds, &top, &bot);
                if (top != NULL && bot != NULL) {
                    const uint32_t *t = (const uint32_t *)top;
                    const uint32_t *b = (const uint32_t *)bot;
                    unsigned dt = 0, db = 0;
                    for (unsigned k = 0; k < 24000; k += 97) {
                        if (t[k] != t[0]) dt++;
                        if (b[k] != b[0]) db++;
                    }
                    LOGI("  screens: top[0]=%08x top_varied=%u | bottom[0]=%08x bottom_varied=%u",
                         (unsigned)t[0], dt, (unsigned)b[0], db);
                } else {
                    LOGI("  screens: buffers not available (top=%p bottom=%p)", top, bot);
                }
            }
        }
        if (g_nds != NULL && seedless_boot_firmware_with_cart != 0) {
            char st[700], st2[1600];
            seedless_dbg_state(st, sizeof st);
            LOGI("%s", st);
            seedless_dbg_state2(st2, sizeof st2);
            LOGI("%s", st2);
            seedless_dbg_code_dump();
        }
        if (i % 3 == 0 || seedless_boot_firmware_with_cart != 0)
            dump_log();
        if (i % 3 == 1) diag_cfg_load();   /* ajustes de prueba en caliente */
    }
    return NULL;
}

static void start_dump_thread(void)
{
    static int started;
    pthread_t t;
    if (!DRASTIC_LOGS)
        return;
    if (started)
        return;
    started = 1;
    if (pthread_create(&t, NULL, dump_thread, NULL) == 0)
        pthread_detach(t);
}

/* ---- helpers ---------------------------------------------------------- */

static jbyteArray bytes_from_cstr(JNIEnv *env, const char *text)
{
    size_t n = text != NULL ? strlen(text) : 0;
    jbyteArray out = (*env)->NewByteArray(env, (jsize)n);
    if (out != NULL && n != 0)
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)n, (const jbyte *)text);
    return out;
}

static jstring jstr(JNIEnv *env, const char *text)
{
    return (*env)->NewStringUTF(env, text != NULL ? text : "");
}

/* ---- lifecycle log (native) --------------------------------------------
 * The normal ring fills with "cartfw" lines and, in under a minute, erases
 * startGame / quitSystem / pauseSystem. These events go to a small separate
 * file that is rewritten on every event and keeps the tail of the previous
 * process, so a crash or a kill can still be explained after the restart. */
#include <sys/syscall.h>

#define LIFE_SIZE (24 * 1024)
static char g_life[LIFE_SIZE];
static size_t g_life_len;
static int g_life_seeded;
static char g_life_name[48] = "drastic_life_native.txt";
static pthread_mutex_t g_life_mu = PTHREAD_MUTEX_INITIALIZER;

/* Caller holds g_life_mu. Loads the tail of the previous process in front of the current text. */
static void life_seed_try_locked(void)
{
    char path[400];
    char tmp[LIFE_SIZE / 2];
    size_t n = 0;
    FILE *f;

    snprintf(path, sizeof path, "DraStic/logs/%s", g_life_name);
    f = (FILE *)platform_file_open(path, "rb");
    if (f == NULL)
        return;
    if (fseek(f, 0, SEEK_END) == 0) {
        long size = ftell(f);
        long off = size > (long)sizeof tmp ? size - (long)sizeof tmp : 0;
        if (size > 0 && fseek(f, off, SEEK_SET) == 0) {
            n = fread(tmp, 1, sizeof tmp, f);
            if (off > 0 && n > 0) {                 /* drop the cut first line */
                char *nl = memchr(tmp, '\n', n);
                size_t drop = nl != NULL ? (size_t)(nl - tmp) + 1 : n;
                memmove(tmp, tmp + drop, n - drop);
                n -= drop;
            }
        }
    }
    fclose(f);
    if (n > 0 && n + g_life_len <= LIFE_SIZE) {
        memmove(g_life + n, g_life, g_life_len);
        memcpy(g_life, tmp, n);
        g_life_len += n;
    }
    g_life_seeded = 1;
}

/* Caller holds g_life_mu. */
static void life_dump_locked(void)
{
    char path[400];
    FILE *f;

    snprintf(path, sizeof path, "DraStic/logs/%s", g_life_name);
    f = (FILE *)platform_file_open(path, "w");
    if (f == NULL)
        return;                                     /* folder not ready yet: the text stays in memory */
    fwrite(g_life, 1, g_life_len, f);
    fclose(f);
    g_life_seeded = 1;                              /* the file now holds our text: never seed again */
}

static void life_log(const char *fmt, ...)
{
    if (!DRASTIC_LOGS)
        return;
    char msg[256], line[340];
    struct timespec ts;
    va_list ap;
    int n;

    va_start(ap, fmt);
    vsnprintf(msg, sizeof msg, fmt, ap);
    va_end(ap);
    LOGI("life: %s", msg);
    clock_gettime(CLOCK_REALTIME, &ts);
    n = snprintf(line, sizeof line, "[%lld%03ld] pid=%d tid=%d %s\n",
                 (long long)ts.tv_sec, (long)(ts.tv_nsec / 1000000L),
                 (int)getpid(), (int)syscall(SYS_gettid), msg);
    if (n < 0)
        return;
    if ((size_t)n >= sizeof line)
        n = (int)sizeof line - 1;

    pthread_mutex_lock(&g_life_mu);
    if (!g_life_seeded)
        life_seed_try_locked();
    if (g_life_len + (size_t)n > LIFE_SIZE) {       /* drop the oldest half, cutting at a line break */
        size_t drop = LIFE_SIZE / 2;
        char *nl = memchr(g_life + drop, '\n', g_life_len - drop);
        drop = nl != NULL ? (size_t)(nl - g_life) + 1 : g_life_len;
        memmove(g_life, g_life + drop, g_life_len - drop);
        g_life_len -= drop;
    }
    memcpy(g_life + g_life_len, line, (size_t)n);
    g_life_len += (size_t)n;
    life_dump_locked();
    pthread_mutex_unlock(&g_life_mu);
}

static void life_init(void)
{
    char pkg[160] = "";
    int fd = open("/proc/self/cmdline", O_RDONLY);

    if (fd >= 0) {
        ssize_t n = read(fd, pkg, sizeof pkg - 1);
        close(fd);
        pkg[n > 0 ? n : 0] = 0;
    }
    /* the second instance (process ":b") has its own file */
    snprintf(g_life_name, sizeof g_life_name, "%s",
             strchr(pkg, ':') != NULL ? "drastic_life_native_2.txt" : "drastic_life_native.txt");
}

/* ---- guard: one game at a time ------------------------------------------
 * startGame does not return until the game ends. If Java asks for another game
 * (Continuar / Reanudar, or a recreated screen) while the previous one is still
 * shutting down, frontend_prepare() would clear quit_request and two emulation
 * loops would share one machine. Here the new request first asks the old game
 * to stop and waits for it (bounded), and releaseSystem never frees the core
 * under a loop that is still running. */
static pthread_mutex_t g_run_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_game_running;
static pthread_t g_game_thread;
static unsigned g_game_gen;

#define GAME_TIMEOUT 0
#define GAME_OK 1
#define GAME_NESTED 2

/* claim=1: become the running game when idle; claim=0: only wait until idle. */
static int game_acquire(int timeout_ms, int claim, const char *who)
{
    int waited = 0;
    int asked_at = -250;
    int logged = 0;

    for (;;) {
        unsigned busy_gen;

        pthread_mutex_lock(&g_run_mu);
        if (!g_game_running) {
            if (claim) {
                g_game_running = 1;
                g_game_thread = pthread_self();
                ++g_game_gen;
            }
            pthread_mutex_unlock(&g_run_mu);
            return GAME_OK;
        }
        if (pthread_equal(g_game_thread, pthread_self())) {
            pthread_mutex_unlock(&g_run_mu);
            return GAME_NESTED;                     /* same thread: behave as before */
        }
        busy_gen = g_game_gen;
        pthread_mutex_unlock(&g_run_mu);

        if (waited >= timeout_ms) {
            life_log("%s: el juego #%u no termino en %d ms", who, busy_gen, timeout_ms);
            return GAME_TIMEOUT;
        }
        if (waited - asked_at >= 250) {             /* ask (again) the old game to stop */
            if (!logged) {
                life_log("%s: el juego #%u sigue en marcha, pidiendole que termine", who, busy_gen);
                logged = 1;
            }
            asked_at = waited;
            nds_quit(machine());
        }
        usleep(5000);
        waited += 5;
    }
}

static void game_release(void)
{
    pthread_mutex_lock(&g_run_mu);
    g_game_running = 0;
    pthread_mutex_unlock(&g_run_mu);
}

extern int spi_console_powered_off;

/* ---- lifecycle -------------------------------------------------------- */

DRASTIC(void, onInit)(JNIEnv *env, jclass cls, jobject owner, jint version, jint sdk)
{
    (void)env; (void)cls; (void)owner; (void)version;
    if (sdk > 0)
        g_api_level = (uint32_t)sdk;
    install_crash_log();
    life_init();
    LOGI("onInit version=%d sdk=%d pid=%d", (int)version, (int)sdk, (int)getpid());
    life_log("=== proceso nuevo: onInit version=%d sdk=%d ===", (int)version, (int)sdk);
    if (g_nds == NULL)
        g_nds = nds_create(nds_platform_default(), g_api_level, 0);
    LOGI("nds_create -> %p, core %s", (void *)g_nds, nds_version_string());
    dump_log();
}

DRASTIC(jboolean, startGame)(JNIEnv *env, jclass cls, jstring path, jint state_slot,
                             jlong config, jint benchmark, jboolean in_cache, jlong limit_us)
{
    (void)cls;
    nds_t *nds = machine();
    const char *utf = path != NULL ? (*env)->GetStringUTFChars(env, path, NULL) : NULL;
    nds_rom_open_t open;
    int ok;
    int claim;
    unsigned gen;

    claim = game_acquire(3500, 1, "startGame");
    if (claim == GAME_TIMEOUT) {
        /* refuse instead of running two loops on one machine */
        life_log("startGame RECHAZADO: el juego anterior sigue en marcha");
        if (utf != NULL)
            (*env)->ReleaseStringUTFChars(env, path, utf);
        return JNI_FALSE;
    }
    gen = g_game_gen;
    spi_console_powered_off = 0;

    memset(&open, 0, sizeof open);
    open.path = utf;
    open.config_bits = (uint64_t)config;
    open.run_limit_us = (uint64_t)limit_us;
    open.state_slot = state_slot;
    open.benchmark_frames = benchmark;
    open.in_cache_dir = in_cache ? 1 : 0;

    LOGI("startGame path=%s slot=%d config=0x%llx bench=%d cache=%d limit=%lld",
         utf != NULL ? utf : "(firmware)", (int)state_slot, (unsigned long long)config,
         (int)benchmark, (int)in_cache, (long long)limit_us);
    start_dump_thread();
    start_det_thread();
    diag_cfg_load();
    life_log("startGame inicio #%u slot=%d paused=%d path=%s", gen, (int)state_slot, (int)g_paused,
             utf != NULL ? utf : "(firmware)");

    if (utf == NULL)
        ok = nds_load_firmware(nds, open.config_bits, open.run_limit_us);
    else
        ok = nds_load_rom(nds, &open);
    LOGI("startGame finished, result=%d", ok);
    life_log("startGame fin #%u resultado=%d", gen, ok);
    if (claim == GAME_OK)
        game_release();
    dump_log();

    if (utf != NULL)
        (*env)->ReleaseStringUTFChars(env, path, utf);
    return ok ? JNI_TRUE : JNI_FALSE;
}

DRASTIC(jboolean, insertGame)(JNIEnv *env, jclass cls, jstring path, jint slot,
                              jboolean in_cache, jlong limit_us)
{
    (void)cls;
    const char *utf = path != NULL ? (*env)->GetStringUTFChars(env, path, NULL) : NULL;
    int ok = nds_insert_gba(machine(), utf, slot, in_cache ? 1 : 0, (uint64_t)limit_us);
    life_log("insertGame resultado=%d slot=%d", ok, (int)slot);
    if (utf != NULL)
        (*env)->ReleaseStringUTFChars(env, path, utf);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern void recon_diag_dump_recent(void);
extern const uint32_t *recon_diag_get_image(unsigned back, unsigned long *n);

/* Guarda una imagen 512x384 (bytes R,G,B,A en memoria) como BMP de 24 bits. alpha=1: escribe el canal alfa en gris. */
static void write_bmp_wh(const char *path, const uint32_t *px, int alpha, unsigned w, unsigned h)
{
    const unsigned row = w * 3u, size = row * h;
    FILE *f = (FILE *)platform_file_open(path, "wb");
    if (f == NULL && strncmp(path, "DraStic/logs/", 13) == 0) {   /* sin carpeta logs: guardar en DraStic/ */
        char alt[200];
        snprintf(alt, sizeof alt, "DraStic/%s", path + 13);
        f = (FILE *)platform_file_open(alt, "wb");
    }
    if (f == NULL) return;
    unsigned char hd[54] = {'B', 'M'};
    unsigned total = 54u + size;
    memcpy(hd + 2, &total, 4);
    unsigned off = 54u, dib = 40u, planes_bpp = 1u | (24u << 16);
    memcpy(hd + 10, &off, 4); memcpy(hd + 14, &dib, 4); memcpy(hd + 18, &w, 4); memcpy(hd + 22, &h, 4);
    memcpy(hd + 26, &planes_bpp, 4); memcpy(hd + 34, &size, 4);
    fwrite(hd, 1, sizeof hd, f);
    unsigned char *line = (unsigned char *)malloc(row);
    if (line != NULL) {
        for (int y = (int)h - 1; y >= 0; --y) {
            const uint32_t *src = px + (size_t)y * w;
            for (unsigned x = 0; x < w; ++x) {
                uint32_t v = src[x];
                unsigned char r = (unsigned char)(v & 0xffu), g = (unsigned char)((v >> 8) & 0xffu),
                              b = (unsigned char)((v >> 16) & 0xffu), a = (unsigned char)(v >> 24);
                line[x * 3u] = alpha ? a : b; line[x * 3u + 1u] = alpha ? a : g; line[x * 3u + 2u] = alpha ? a : r;
            }
            fwrite(line, 1, row, f);
        }
        free(line);
    }
    fclose(f);
}

static void write_bmp_3d(const char *path, const uint32_t *px, int alpha) { write_bmp_wh(path, px, alpha, 512u, 384u); }

extern void recon_diag_set(int threads, int defer, int dynamic);
extern void recon_diag_set_fog(int on);
extern void recon_diag_set_edge(int on);
extern void recon_diag_set_crack(int on);
extern int recon_diag_detect_on;
extern int recon_diag_ev_take(unsigned long *n, char *desc, unsigned sz);
extern const uint32_t *recon_diag_ev_image(unsigned idx);
extern void recon_diag_ev_release(void);
extern unsigned long recon_diag_det_total(void);
extern unsigned long recon_diag_det_kind(unsigned k);
static volatile int g_diag_images = 0;
static volatile int g_auto = 0;                 /* diag_config.txt: auto=0 lo apaga la prueba automatica */

#ifndef DRASTIC_3D_DYNAMIC
#define DRASTIC_3D_DYNAMIC 1
#endif

static void diag_cfg_load(void)
{
    /* Ajustes fijos (ya no se lee diag_config.txt): los valores probados y aprobados. */
    static int applied;
    if (applied) return;
    applied = 1;
    recon_diag_detect_on = 0;
    recon_diag_set_fog(0);        /* sin niebla en alta resolucion (evita la red roja del agua) */
    recon_diag_set_edge(0);       /* sin marcado de bordes (evita rayas negras sueltas) */
    recon_diag_set_crack(1);      /* rellena huecos de 1 pixel entre poligonos */
    g_diag_images = 0;
    g_auto = 0;
        recon_diag_set(0, 1, DRASTIC_3D_DYNAMIC);   /* hilos segun la app; reparto segun CMakeLists */
}


/* ===== Prueba automatica =====
 * El juego rota solo por 5 configuraciones del 3D (60 s de juego cada una, sin contar pausas). Cada vez que PAUSAS
 * mientras ves el fallo, se cuenta como "marca" de la fase actual. Se escribe DraStic/logs/resultado_prueba.txt
 * (cada 10 s y en cada pausa) con una tabla por fase y una conclusion. */
extern unsigned long recon_diag_frames_total(void);

#define AUTO_PHASES 5
#define AUTO_PHASE_SECS 25      /* maximo por fase */
#define AUTO_PHASE_MIN_SECS 10  /* con 6 detecciones o mas se pasa a la siguiente fase despues de esto */
#define AUTO_PHASE_ENOUGH 6
static const struct { const char *name; int threads, defer, dynamic; } g_phase[AUTO_PHASES] = {
    { "NORMAL (3 hilos, reparto fijo)", 0, 1, 0 },
    { "UN SOLO HILO", 1, 1, 0 },
    { "DOS HILOS", 2, 1, 0 },
    { "CUATRO HILOS", 4, 1, 0 },
    { "REPARTO DINAMICO ORIGINAL", 0, 1, 1 },
};
static int g_cur_phase = -1;
static unsigned g_phase_left = AUTO_PHASE_SECS;
static unsigned g_ph_secs[AUTO_PHASES], g_ph_marks[AUTO_PHASES], g_ph_cycles[AUTO_PHASES], g_ph_det[AUTO_PHASES], g_phase_elapsed, g_phase_det;
static unsigned long g_last_det;
static unsigned long g_ph_frames[AUTO_PHASES];
static unsigned long g_last_frames;
static unsigned g_secs_total, g_marks_total;

static void auto_write_result(void)
{
    char buf[4000];
    size_t o = 0;
    o += (size_t)snprintf(buf + o, sizeof buf - o,
        "RESULTADO DE LA PRUEBA AUTOMATICA DEL 3D\n"
        "El programa detecta solo el fallo (bloques que parpadean, lineas de 1 pixel, puntos sueltos) y guarda imagenes det*.bmp.\n"
        "Cada fase dura hasta %d s de juego (sin contar pausas). DETECCIONES = automaticas. MARCAS = pausas tuyas mientras veias el fallo.\n"
        "Tipos detectados en total: bloques=%lu linea_fila=%lu linea_columna=%lu puntos=%lu\n\n",
        AUTO_PHASE_SECS, recon_diag_det_kind(0), recon_diag_det_kind(1), recon_diag_det_kind(2), recon_diag_det_kind(3));
    for (int i = 0; i < AUTO_PHASES; i++) {
        double min = g_ph_secs[i] / 60.0;
        unsigned ev = g_ph_det[i] + g_ph_marks[i];
        o += (size_t)snprintf(buf + o, sizeof buf - o, "Fase %d  %-32s  tiempo=%3u s  detecciones=%3u  marcas=%2u  (%.1f por minuto)  cuadros=%lu\n",
            i, g_phase[i].name, g_ph_secs[i], g_ph_det[i], g_ph_marks[i], min > 0.0 ? ev / min : 0.0, g_ph_frames[i]);
    }
    o += (size_t)snprintf(buf + o, sizeof buf - o, "\nTotal: %u s de juego, %lu detecciones, %u marcas.\n\nCONCLUSION: ", g_secs_total, recon_diag_det_total(), g_marks_total);
    int ok[AUTO_PHASES]; double rate[AUTO_PHASES]; int nok = 0; double hi = 0.0;
    for (int i = 0; i < AUTO_PHASES; i++) {
        ok[i] = g_ph_secs[i] >= 14;
        rate[i] = ok[i] ? (g_ph_det[i] + g_ph_marks[i]) / (g_ph_secs[i] / 60.0) : 0.0;
        if (ok[i]) { nok++; if (rate[i] > hi) hi = rate[i]; }
    }
    unsigned long total = recon_diag_det_total() + g_marks_total;
    if (total < 3)
        o += (size_t)snprintf(buf + o, sizeof buf - o, "casi no hay detecciones (%lu). O el fallo no estaba en pantalla durante la prueba, o es de un tipo que el detector no ve. "
            "Revisa las imagenes pantalla_*.bmp/frame3d_* de tus pausas: si ahi se ve el fallo y el programa no lo detecto, mandalas.\n", total);
    else if (nok < 3)
        o += (size_t)snprintf(buf + o, sizeof buf - o, "faltan datos: solo %d fases con tiempo suficiente. Sigue jugando en el mismo sitio un poco mas.\n", nok);
    else {
        int low = 0;
        for (int i = 0; i < AUTO_PHASES; i++) if (ok[i] && rate[i] <= 0.25 * hi) low++;
        if (low == 0)
            o += (size_t)snprintf(buf + o, sizeof buf - o, "el fallo aparece en TODAS las fases con una tasa parecida. No depende de la cantidad de hilos ni del reparto: esta en el dibujado 3D en si "
                "(rasterizador a 2x). Mira las imagenes det*_marcada.bmp para ver en que zona sale.\n");
        else {
            o += (size_t)snprintf(buf + o, sizeof buf - o, "el fallo cae mucho (menos de 1/4 de la tasa maxima) en: ");
            for (int i = 0; i < AUTO_PHASES; i++)
                if (ok[i] && rate[i] <= 0.25 * hi) o += (size_t)snprintf(buf + o, sizeof buf - o, "[%s] ", g_phase[i].name);
            o += (size_t)snprintf(buf + o, sizeof buf - o, "-> la causa esta en lo que cambia en esas fases (hilos o reparto). Es un indicio: repite para confirmarlo.\n");
        }
    }
    if (o >= sizeof buf) o = sizeof buf - 1;
    FILE *f = (FILE *)platform_file_open("DraStic/logs/resultado_prueba.txt", "w");
    if (f != NULL) { fwrite(buf, 1, o, f); fclose(f); }
}

static void auto_apply(int ph)
{
    g_cur_phase = ph;
    g_phase_left = AUTO_PHASE_SECS;
    g_phase_elapsed = 0; g_phase_det = 0;
    recon_diag_set(g_phase[ph].threads, g_phase[ph].defer, g_phase[ph].dynamic);
    LOGI("reconDS3D FASE %d: %s", ph, g_phase[ph].name);
}

/* cada 2 s desde el hilo de diagnostico */
static void auto_tick(void)
{
    if (!g_game_running) return;
    unsigned long fr = recon_diag_frames_total(), dt = recon_diag_det_total();
    if (!g_auto) { g_last_frames = fr; g_last_det = dt; return; }
    if (g_cur_phase < 0) { g_last_frames = fr; g_last_det = dt; auto_apply(0); }
    if (!g_paused) {
        unsigned nd = (unsigned)(dt - g_last_det);
        g_ph_frames[g_cur_phase] += fr - g_last_frames;
        g_ph_det[g_cur_phase] += nd; g_phase_det += nd;
        g_ph_secs[g_cur_phase] += 2; g_secs_total += 2; g_phase_elapsed += 2;
        g_phase_left = g_phase_left > 2 ? g_phase_left - 2 : 0;
    }
    g_last_frames = fr; g_last_det = dt;
    if (g_phase_left == 0 || (g_phase_det >= AUTO_PHASE_ENOUGH && g_phase_elapsed >= AUTO_PHASE_MIN_SECS)) {
        g_ph_cycles[g_cur_phase]++; auto_apply((g_cur_phase + 1) % AUTO_PHASES);
    }
    static unsigned n;
    if ((++n % 3u) == 0u) auto_write_result();
}

/* pausa del jugador = "veo el fallo ahora" (marca extra, opcional) */
static void auto_mark(void)
{
    if (!g_auto || !g_game_running || g_cur_phase < 0) return;
    g_ph_marks[g_cur_phase]++; g_marks_total++;
    LOGI("reconDS3D MARCA #%u en fase %d (%s)", g_marks_total, g_cur_phase, g_phase[g_cur_phase].name);
    auto_write_result();
}

/* Hilo propio (cada 0,25 s): cuando el detector deja evidencia, la guarda en DraStic/logs sin pausar el juego. */
static void *det_thread(void *arg)
{
    (void)arg;
    static unsigned slot;
    for (;;) {
        usleep(250000);
        unsigned long n; char desc[200], path[256];
        if (!recon_diag_ev_take(&n, desc, sizeof desc)) continue;
        if (DRASTIC_LOGS) {
            unsigned k = slot++ % 12u;
            snprintf(path, sizeof path, "DraStic/logs/det%u_f%d_n%lu_%s_marcada.bmp", k, g_cur_phase, n, desc);
            write_bmp_3d(path, recon_diag_ev_image(3), 0);
            snprintf(path, sizeof path, "DraStic/logs/det%u_f%d_n%lu_%s_0actual.bmp", k, g_cur_phase, n, desc);
            write_bmp_3d(path, recon_diag_ev_image(0), 0);
            snprintf(path, sizeof path, "DraStic/logs/det%u_f%d_n%lu_%s_1anterior.bmp", k, g_cur_phase, n, desc);
            write_bmp_3d(path, recon_diag_ev_image(1), 0);
            LOGI("reconDS3D evidencia guardada: det%u_f%d_n%lu_%s_*.bmp en DraStic/logs", k, g_cur_phase, n, desc);
        }
        recon_diag_ev_release();
    }
    return NULL;
}
static void start_det_thread(void)
{
    static int started;
    pthread_t t;
    if (!DRASTIC_LOGS) return;
    if (started) return;
    started = 1;
    if (pthread_create(&t, NULL, det_thread, NULL) == 0) pthread_detach(t);
}

/* Al pausar: guarda los 3 ultimos cuadros del 3D (sin las capas 2D) en DraStic/logs, para ver el fallo con tus ojos. */
static void dump_3d_images(void)
{
    static unsigned slot;
    char path[160];
    unsigned long n;
    for (unsigned back = 0; back < 3u; ++back) {
        const uint32_t *px = recon_diag_get_image(back, &n);
        if (px == NULL) continue;
        snprintf(path, sizeof path, "DraStic/logs/frame3d_p%u_f%d_%u_n%lu.bmp", slot % 8u, g_cur_phase, back, n);
        write_bmp_3d(path, px, 0);
        if (back == 0) {
            snprintf(path, sizeof path, "DraStic/logs/frame3d_p%u_f%d_alpha_n%lu.bmp", slot % 8u, g_cur_phase, n);
            write_bmp_3d(path, px, 1);
        }
    }
    {   /* pantallas finales ya mezcladas (3D + 2D), 256x192 cada una. Se leen igual que la app (nds_screens_rgba), que entiende el formato ancho. */
        uint32_t *top = (uint32_t *)malloc(256u * 192u * 4u * 2u);
        if (top != NULL) {
            uint32_t *bot = top + 256u * 192u;
            if (nds_screens_rgba(machine(), top, bot)) {
                for (unsigned i = 0; i < 256u * 192u * 2u; ++i) {   /* nds_screens_rgba da R y B al reves de lo que espera write_bmp_wh */
                    uint32_t v = top[i];
                    top[i] = (v & 0xff00ff00u) | ((v & 0xffu) << 16) | ((v >> 16) & 0xffu);
                }
                snprintf(path, sizeof path, "DraStic/logs/pantalla_p%u_f%d_arriba.bmp", slot % 8u, g_cur_phase);
                write_bmp_wh(path, top, 0, 256u, 192u);
                snprintf(path, sizeof path, "DraStic/logs/pantalla_p%u_f%d_abajo.bmp", slot % 8u, g_cur_phase);
                write_bmp_wh(path, bot, 0, 256u, 192u);
            }
            free(top);
        }
    }
    LOGI("reconDS3D imagenes: guardadas frame3d_p%u_* y pantalla_p%u_* en DraStic/logs", slot % 8u, slot % 8u);
    slot++;
}

extern int seedless_wfc_online; /* wifi/infra_stack.cpp: el juego usa WFC online */

DRASTIC(void, pauseSystem)(JNIEnv *env, jclass cls, jint paused)
{
    (void)env; (void)cls;
    /* A networked game cannot be paused: the other players would time out and
     * freeze. The in-game menu / control changes pause on onPause, so ignore it. */
    if (paused != 0 && (seedless_mp_enabled() || seedless_wfc_online)) {
        LOGI("pauseSystem(%d) ignored: multiplayer room or WFC active", (int)paused);
        life_log("pauseSystem(%d) ignorado: sala multijugador o WFC activo", (int)paused);
        return;
    }
    LOGI("pauseSystem(%d)", (int)paused);
    life_log("pauseSystem(%d) juego_en_marcha=%d", (int)paused, g_game_running);
    g_paused = paused != 0;
    if (paused == 0) diag_cfg_load();
    nds_pause(machine(), paused);
    if (paused != 0) auto_mark();
    if (paused != 0 && DRASTIC_LOGS) { recon_diag_dump_recent(); if (g_diag_images) dump_3d_images(); }   /* ultimos cuadros del 3D al pausar */
}

DRASTIC(void, quitSystem)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; LOGI("quitSystem"); life_log("quitSystem juego_en_marcha=%d", g_game_running); nds_quit(machine()); }

DRASTIC(void, releaseSystem)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    life_log("releaseSystem juego_en_marcha=%d", g_game_running);
    if (g_nds == NULL)
        return;
    /* never free the core under an emulation loop that is still running */
    if (game_acquire(1500, 0, "releaseSystem") == GAME_TIMEOUT) {
        life_log("releaseSystem: el juego sigue corriendo, no se libera el core");
        return;
    }
    nds_destroy(g_nds);
}

DRASTIC(void, resetDS)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; life_log("resetDS"); nds_reset(machine()); }

DRASTIC(void, applyConfig)(JNIEnv *env, jclass cls, jlong bits)
{ (void)env; (void)cls; nds_apply_config(machine(), (uint64_t)bits); }

DRASTIC(void, setAudioVolume)(JNIEnv *env, jclass cls, jint volume)
{ (void)env; (void)cls; nds_audio_volume(machine(), volume); }

DRASTIC(void, setAutosaveInterval)(JNIEnv *env, jclass cls, jint seconds)
{ (void)env; (void)cls; nds_autosave_interval(machine(), seconds > 0 ? (unsigned)seconds : 0u); }

DRASTIC(void, setFirmwareUserdata)(JNIEnv *env, jclass cls, jstring nick, jint packed)
{
    (void)cls;
    uint16_t units[NDS_NICKNAME_UNITS];
    size_t count = 0;

    memset(units, 0, sizeof units);
    if (nick != NULL) {
        const jchar *chars = (*env)->GetStringChars(env, nick, NULL);
        jsize len = (*env)->GetStringLength(env, nick);
        if (chars != NULL) {
            count = (size_t)len > NDS_NICKNAME_UNITS ? NDS_NICKNAME_UNITS : (size_t)len;
            memcpy(units, chars, count * sizeof units[0]);
            (*env)->ReleaseStringChars(env, nick, chars);
        }
    }
    nds_set_firmware_user(machine(), units, count, (uint32_t)packed);
}

DRASTIC(jstring, getVersionString)(JNIEnv *env, jclass cls, jint kind)
{ (void)cls; (void)kind; return jstr(env, nds_version_string()); }

DRASTIC(jstring, getInfoString)(JNIEnv *env, jclass cls)
{
    (void)cls;
    char buffer[512];
    buffer[0] = 0;
    return jstr(env, nds_info_string(machine(), buffer, sizeof buffer));
}

/* ---- input / sensors -------------------------------------------------- */

DRASTIC(void, updateInput)(JNIEnv *env, jclass cls, jint keys, jint touch, jint mask)
{
    (void)env; (void)cls;
    nds_input_t in;
    /* bit 31 of the buttons word is the app's "finger on the touch screen" flag;
     * the position word stays 0 (not negative) after the finger is lifted */
    in.keys = (uint32_t)keys & 0x7fffffffu;
    in.keys_mask = (uint32_t)mask;
    in.touch_down = ((uint32_t)keys & 0x80000000u) != 0;
    in.touch_x = (touch >> 16) & 0xffff;
    in.touch_y = touch & 0xffff;
    /* the app can report 256 or 192, one past the edge of the DS screen */
    if (in.touch_x > 255) in.touch_x = 255;
    if (in.touch_y > 191) in.touch_y = 191;
    nds_input_set(machine(), &in);
}

DRASTIC(jint, updateFrame)(JNIEnv *env, jclass cls, jint a, jint b, jint c)
{ (void)env; (void)cls; (void)a; (void)b; (void)c; return 0; }

DRASTIC(void, updateAccelerometer)(JNIEnv *env, jclass cls, jfloat x, jfloat y, jfloat z)
{ (void)env; (void)cls; nds_accel(machine(), x, y, z); }

DRASTIC(void, updateGyroscope)(JNIEnv *env, jclass cls, jfloat x)
{ (void)env; (void)cls; nds_gyro(machine(), x, 0.0f, 0.0f); }

DRASTIC(void, setHingeStatus)(JNIEnv *env, jclass cls, jboolean closed)
{ (void)env; (void)cls; nds_hinge(machine(), closed ? 1 : 0); }

DRASTIC(void, setWhitenoiseFeed)(JNIEnv *env, jclass cls, jboolean enabled)
{ (void)env; (void)cls; nds_whitenoise(machine(), enabled ? 1 : 0); }

DRASTIC(jboolean, getRumbleState)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_rumble_state(machine()) != 0 ? JNI_TRUE : JNI_FALSE; }

/* ---- frame / video ---------------------------------------------------- */

DRASTIC(jint, getFrameInfo)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return (jint)nds_frame_word(machine()); }

DRASTIC(jint, getPerformanceCounters)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return (jint)nds_perf_word(machine()); }

DRASTIC(void, signalScreen)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; nds_signal_screen(machine()); }

DRASTIC(void, waitScreen)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; nds_wait_screen(machine()); }

DRASTIC(void, clearScreens)(JNIEnv *env, jclass cls, jint top, jint bottom)
{ (void)env; (void)cls; nds_clear_screens(machine(), (uint32_t)top, (uint32_t)bottom); }

DRASTIC(void, renderFrame)(JNIEnv *env, jclass cls, jint first, jint second, jboolean flag)
{ (void)env; (void)cls; nds_render_frame(machine(), (uint32_t)first, (uint32_t)second, flag ? 1 : 0); }

DRASTIC(void, renderFrameTex)(JNIEnv *env, jclass cls, jint texture, jint index)
{ (void)env; (void)cls; nds_draw_screen(machine(), (uint32_t)texture, (uint32_t)index); }

DRASTIC(void, renderFrameTexExt)(JNIEnv *env, jclass cls, jint texture, jint index)
{ (void)env; (void)cls; nds_draw_screen_ext(machine(), (uint32_t)texture, (uint32_t)index); }

DRASTIC(jint, fxLoad)(JNIEnv *env, jclass cls, jstring recipe, jint voff, jint toff)
{
    (void)cls;
    const char *utf = recipe != NULL ? (*env)->GetStringUTFChars(env, recipe, NULL) : NULL;
    int32_t r = nds_fx_load(machine(), utf, (uint32_t)voff, (uint32_t)toff);
    if (utf != NULL)
        (*env)->ReleaseStringUTFChars(env, recipe, utf);
    return r;
}

DRASTIC(void, fxSetup)(JNIEnv *env, jclass cls, jint sw, jint sh, jint x, jint y, jint vw, jint vh)
{ (void)env; (void)cls; nds_fx_setup(machine(), sw, sh, x, y, vw, vh); }

DRASTIC(void, fxRender)(JNIEnv *env, jclass cls, jint tex_top, jint tex_bottom, jint vert_top,
                        jint vert_bottom, jint vert_mid, jint tw, jint th, jint bw, jint bh,
                        jboolean flag)
{
    (void)env; (void)cls;
    nds_fx_frame_t f;
    f.texture_top = (uint32_t)tex_top;
    f.texture_bottom = (uint32_t)tex_bottom;
    f.vertex_top = (uint32_t)vert_top;
    f.vertex_bottom = (uint32_t)vert_bottom;
    f.vertex_intermediate = (uint32_t)vert_mid;
    f.top_width = (uint32_t)tw;
    f.top_height = (uint32_t)th;
    f.bottom_width = (uint32_t)bw;
    f.bottom_height = (uint32_t)bh;
    f.flag = flag ? 1 : 0;
    nds_fx_render(machine(), &f);
}

DRASTIC(jint, extfxLoad)(JNIEnv *env, jclass cls, jstring recipe, jint voff, jint toff)
{
    (void)cls;
    const char *utf = recipe != NULL ? (*env)->GetStringUTFChars(env, recipe, NULL) : NULL;
    int32_t r = nds_extfx_load(machine(), utf, (uint32_t)voff, (uint32_t)toff);
    if (utf != NULL)
        (*env)->ReleaseStringUTFChars(env, recipe, utf);
    return r;
}

DRASTIC(void, extfxSetup)(JNIEnv *env, jclass cls, jint sw, jint sh, jint x, jint y, jint vw, jint vh)
{ (void)env; (void)cls; nds_extfx_setup(machine(), sw, sh, x, y, vw, vh); }

DRASTIC(void, extfxRender)(JNIEnv *env, jclass cls, jint texture, jint index, jint a, jint b,
                           jint c, jint d)
{
    (void)env; (void)cls;
    nds_extfx_render(machine(), (uint32_t)texture, (uint32_t)index, (uint32_t)a, (uint32_t)b,
                     (uint32_t)c, (uint32_t)d);
}

/* ---- screenshots / snapshots ----------------------------------------- */

DRASTIC(void, getScreenBuffers)(JNIEnv *env, jclass cls, jintArray top, jintArray bottom)
{
    (void)cls;
    if (top == NULL || bottom == NULL)
        return;
    jsize tn = (*env)->GetArrayLength(env, top);
    jsize bn = (*env)->GetArrayLength(env, bottom);
    if (tn < 256 * 192 || bn < 256 * 192)
        return;
    jint *t = (*env)->GetIntArrayElements(env, top, NULL);
    jint *b = (*env)->GetIntArrayElements(env, bottom, NULL);
    if (t != NULL && b != NULL)
        nds_screens_rgba(machine(), t, b);
    if (b != NULL) (*env)->ReleaseIntArrayElements(env, bottom, b, 0);
    if (t != NULL) (*env)->ReleaseIntArrayElements(env, top, t, 0);
}

DRASTIC(void, getScreenshot)(JNIEnv *env, jclass cls, jintArray out)
{
    (void)cls;
    if (out == NULL)
        return;
    jsize n = (*env)->GetArrayLength(env, out);
    jint *p = (*env)->GetIntArrayElements(env, out, NULL);
    if (p != NULL) {
        nds_screenshot(machine(), p, (size_t)n * sizeof(jint));
        (*env)->ReleaseIntArrayElements(env, out, p, 0);
    }
}

#define SNAP_BYTES (256 * 192 * 2)

DRASTIC(void, getSnapshots16)(JNIEnv *env, jclass cls, jint slot, jintArray top, jintArray bottom)
{
    (void)cls;
    if (top == NULL || bottom == NULL)
        return;
    if ((size_t)(*env)->GetArrayLength(env, top) * 4 < SNAP_BYTES ||
        (size_t)(*env)->GetArrayLength(env, bottom) * 4 < SNAP_BYTES)
        return;
    jint *t = (*env)->GetIntArrayElements(env, top, NULL);
    jint *b = (*env)->GetIntArrayElements(env, bottom, NULL);
    if (t != NULL && b != NULL)
        nds_snapshot_slot(machine(), slot, t, b);
    if (b != NULL) (*env)->ReleaseIntArrayElements(env, bottom, b, 0);
    if (t != NULL) (*env)->ReleaseIntArrayElements(env, top, t, 0);
}

DRASTIC(void, getSnapshots16Direct)(JNIEnv *env, jclass cls, jstring path, jintArray top,
                                    jintArray bottom)
{
    (void)cls;
    if (path == NULL || top == NULL || bottom == NULL)
        return;
    if ((size_t)(*env)->GetArrayLength(env, top) * 4 < SNAP_BYTES ||
        (size_t)(*env)->GetArrayLength(env, bottom) * 4 < SNAP_BYTES)
        return;
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    jint *t = (*env)->GetIntArrayElements(env, top, NULL);
    jint *b = (*env)->GetIntArrayElements(env, bottom, NULL);
    if (utf != NULL && t != NULL && b != NULL)
        nds_snapshot_file(machine(), utf, t, b);
    if (b != NULL) (*env)->ReleaseIntArrayElements(env, bottom, b, 0);
    if (t != NULL) (*env)->ReleaseIntArrayElements(env, top, t, 0);
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, path, utf);
}

DRASTIC(void, getSnapshots16TopGreyscale)(JNIEnv *env, jclass cls, jstring path, jintArray top)
{
    (void)cls;
    if (path == NULL || top == NULL)
        return;
    if ((size_t)(*env)->GetArrayLength(env, top) * 4 < SNAP_BYTES)
        return;
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    jint *t = (*env)->GetIntArrayElements(env, top, NULL);
    uint16_t *scratch = (uint16_t *)malloc(SNAP_BYTES);
    if (utf != NULL && t != NULL && scratch != NULL) {
        if (nds_snapshot_file(machine(), utf, t, scratch)) {
            uint16_t *px = (uint16_t *)t;
            for (size_t i = 0; i < (size_t)(256 * 192); i++) {
                unsigned v = px[i];
                unsigned r = (v >> 11) & 31u;
                unsigned g = (v >> 5) & 63u;
                unsigned b = v & 31u;
                unsigned y = (r * 77u * 2u + g * 150u + b * 29u * 2u) >> 8; /* ~0..63 */
                if (y > 63u) y = 63u;
                px[i] = (uint16_t)(((y >> 1) << 11) | (y << 5) | (y >> 1));
            }
        }
    }
    free(scratch);
    if (t != NULL) (*env)->ReleaseIntArrayElements(env, top, t, 0);
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, path, utf);
}

/* ---- save states ------------------------------------------------------ */

DRASTIC(jboolean, saveState)(JNIEnv *env, jclass cls, jint slot, jboolean flag)
{ (void)env; (void)cls; (void)flag; return nds_state_save(machine(), slot) == 0 ? JNI_TRUE : JNI_FALSE; }

DRASTIC(jboolean, loadState)(JNIEnv *env, jclass cls, jint slot)
{ (void)env; (void)cls; return nds_state_load(machine(), slot) == 0 ? JNI_TRUE : JNI_FALSE; }

DRASTIC(jboolean, isSaving)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_state_saving(machine()) != 0 ? JNI_TRUE : JNI_FALSE; }

DRASTIC(jint, getSavingSlot)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_state_slot(machine()); }

/* ---- ROM info --------------------------------------------------------- */

DRASTIC(jboolean, isNdsFile)(JNIEnv *env, jclass cls, jstring path)
{
    (void)cls;
    if (path == NULL) return JNI_FALSE;
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    int r = utf != NULL ? nds_rom_is_nds(utf) : 0;
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, path, utf);
    return r ? JNI_TRUE : JNI_FALSE;
}

DRASTIC(jint, getRomType)(JNIEnv *env, jclass cls, jstring path)
{
    (void)cls;
    if (path == NULL) return -1;
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    int r = utf != NULL ? nds_rom_type(utf) : -1;
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, path, utf);
    return r;
}

DRASTIC(jlong, getRomSize)(JNIEnv *env, jclass cls, jstring path)
{
    (void)cls;
    if (path == NULL) return 0;
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    jlong r = utf != NULL ? (jlong)nds_rom_size(utf) : 0;
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, path, utf);
    return r;
}

DRASTIC(jboolean, getRomIconData)(JNIEnv *env, jclass cls, jstring path, jintArray palette,
                                  jbyteArray pixels, jbyteArray title)
{
    (void)cls;
    if (path == NULL || palette == NULL || pixels == NULL || title == NULL)
        return JNI_FALSE;
    if ((*env)->GetArrayLength(env, palette) < NDS_ROM_ICON_PALETTE_WORDS ||
        (*env)->GetArrayLength(env, pixels) < NDS_ROM_ICON_PIXEL_BYTES ||
        (*env)->GetArrayLength(env, title) < NDS_ROM_ICON_TITLE_BYTES)
        return JNI_FALSE;
    const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
    jint *pal = (*env)->GetIntArrayElements(env, palette, NULL);
    jbyte *pix = (*env)->GetByteArrayElements(env, pixels, NULL);
    jbyte *tit = (*env)->GetByteArrayElements(env, title, NULL);
    int ok = 0;
    if (utf != NULL && pal != NULL && pix != NULL && tit != NULL)
        ok = nds_rom_icon(utf, (uint32_t *)pal, (uint8_t *)pix, (uint8_t *)tit);
    if (tit != NULL) (*env)->ReleaseByteArrayElements(env, title, tit, 0);
    if (pix != NULL) (*env)->ReleaseByteArrayElements(env, pixels, pix, 0);
    if (pal != NULL) (*env)->ReleaseIntArrayElements(env, palette, pal, 0);
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, path, utf);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* ---- cheats ----------------------------------------------------------- */

extern int seedless_wfc_online; /* wifi/infra_stack.cpp: el juego usa WFC online */

DRASTIC(void, updateCheats)(JNIEnv *env, jclass cls, jboolean enabled)
{ (void)env; (void)cls; nds_cheat_update(machine(), (enabled && !seedless_wfc_online) ? 1 : 0); }

DRASTIC(jint, getCheatCount)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_cheat_count(machine()); }

DRASTIC(jboolean, getCheatEnabled)(JNIEnv *env, jclass cls, jint i)
{ (void)env; (void)cls; return nds_cheat_enabled(machine(), i) ? JNI_TRUE : JNI_FALSE; }

DRASTIC(void, setCheatEnabled)(JNIEnv *env, jclass cls, jint i, jboolean on)
{ (void)env; (void)cls; nds_cheat_set_enabled(machine(), i, (on && !seedless_wfc_online) ? 1 : 0); }

DRASTIC(jbyteArray, getCheatName)(JNIEnv *env, jclass cls, jint i)
{ (void)cls; return bytes_from_cstr(env, nds_cheat_name(machine(), i)); }

DRASTIC(jbyteArray, getCheatNote)(JNIEnv *env, jclass cls, jint i)
{ (void)cls; return bytes_from_cstr(env, nds_cheat_note(machine(), i)); }

DRASTIC(jint, getCheatFolderCount)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_cheat_folder_count(machine()); }

DRASTIC(jint, getCheatFolderId)(JNIEnv *env, jclass cls, jint i)
{ (void)env; (void)cls; return nds_cheat_folder_id(machine(), i); }

DRASTIC(jbyteArray, getCheatFolderName)(JNIEnv *env, jclass cls, jint i)
{ (void)cls; return bytes_from_cstr(env, nds_cheat_folder_name(machine(), i)); }

DRASTIC(jbyteArray, getCheatFolderNote)(JNIEnv *env, jclass cls, jint i)
{ (void)cls; return bytes_from_cstr(env, nds_cheat_folder_note(machine(), i)); }

DRASTIC(jboolean, getCheatFolderExpanded)(JNIEnv *env, jclass cls, jint i)
{ (void)env; (void)cls; return nds_cheat_folder_expanded(machine(), i) ? JNI_TRUE : JNI_FALSE; }

DRASTIC(jboolean, getCheatFolderMultiSelect)(JNIEnv *env, jclass cls, jint i)
{ (void)env; (void)cls; return nds_cheat_folder_multi_select(machine(), i) ? JNI_TRUE : JNI_FALSE; }

DRASTIC(void, setCheatFolderExpanded)(JNIEnv *env, jclass cls, jint i, jboolean on)
{ (void)env; (void)cls; nds_cheat_set_folder_expanded(machine(), i, on ? 1 : 0); }

DRASTIC(jint, getCustomCheatCount)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_cheat_custom_count(machine()); }

DRASTIC(jboolean, getCustomCheatEnabled)(JNIEnv *env, jclass cls, jint i)
{ (void)env; (void)cls; return nds_cheat_custom_enabled(machine(), i) ? JNI_TRUE : JNI_FALSE; }

DRASTIC(void, setCustomCheatEnabled)(JNIEnv *env, jclass cls, jint i, jboolean on)
{ (void)env; (void)cls; nds_cheat_set_custom_enabled(machine(), i, on ? 1 : 0); }

DRASTIC(jbyteArray, getCustomCheatName)(JNIEnv *env, jclass cls, jint i)
{ (void)cls; return bytes_from_cstr(env, nds_cheat_custom_name(machine(), i)); }

DRASTIC(jintArray, getCustomCheatData)(JNIEnv *env, jclass cls, jint i)
{
    (void)cls;
    uint32_t words = 0;
    const int32_t *data = nds_cheat_custom_data(machine(), i, &words);
    jintArray out = (*env)->NewIntArray(env, data != NULL ? (jsize)words : 0);
    if (out != NULL && data != NULL && words != 0)
        (*env)->SetIntArrayRegion(env, out, 0, (jsize)words, (const jint *)data);
    return out;
}

DRASTIC(void, removeCustomCheat)(JNIEnv *env, jclass cls, jint i)
{ (void)env; (void)cls; nds_cheat_remove_custom(machine(), i); }

DRASTIC(jint, addCustomCheat)(JNIEnv *env, jclass cls, jstring name, jintArray codes,
                              jint words, jboolean enabled)
{
    (void)cls;
    if (name == NULL || codes == NULL)
        return NDS_CHEAT_ADD_FAILED;
    jsize have = (*env)->GetArrayLength(env, codes);
    if (words > have) words = have;
    if (words < 0) words = 0;
    const char *utf = (*env)->GetStringUTFChars(env, name, NULL);
    jint *c = (*env)->GetIntArrayElements(env, codes, NULL);
    int r = NDS_CHEAT_ADD_FAILED;
    if (utf != NULL && c != NULL)
        r = nds_cheat_add_custom(machine(), utf, (const int32_t *)c, (uint32_t)words, enabled ? 1 : 0);
    if (c != NULL) (*env)->ReleaseIntArrayElements(env, codes, c, JNI_ABORT);
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, name, utf);
    return r;
}

DRASTIC(jint, findCustomCheat)(JNIEnv *env, jclass cls, jintArray codes, jint words)
{
    (void)cls;
    if (codes == NULL)
        return -1;
    jsize have = (*env)->GetArrayLength(env, codes);
    if (words > have) words = have;
    if (words < 0) words = 0;
    jint *c = (*env)->GetIntArrayElements(env, codes, NULL);
    int r = -1;
    if (c != NULL)
        r = nds_cheat_find_custom(machine(), (const int32_t *)c, (uint32_t)words);
    if (c != NULL) (*env)->ReleaseIntArrayElements(env, codes, c, JNI_ABORT);
    return r;
}

/* ---- Lua scripting ---------------------------------------------------- */

DRASTIC(jboolean, luaIsActive)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return nds_script_active(machine()) ? JNI_TRUE : JNI_FALSE; }

DRASTIC(jint, luaGetOverrides)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return (jint)nds_script_overrides(machine()); }

DRASTIC(void, luaUpdateAxisValues)(JNIEnv *env, jclass cls, jfloat a, jfloat b, jfloat c, jfloat d)
{
    (void)env; (void)cls;
    float axes[4] = { a, b, c, d };
    nds_script_axis(machine(), axes, 4);
}

DRASTIC(void, luaUpdateRotation)(JNIEnv *env, jclass cls, jint rotation)
{ (void)env; (void)cls; nds_script_rotation(machine(), (float)rotation); }

/* ---- Multiplayer (com.dsemu.drastic.Multiplayer) --------------------- */

static char g_mp_diag[320];

static void make_mac(const char *name, uint8_t mac[6])
{
    uint32_t h = 2166136261u;
    for (const char *p = name != NULL ? name : ""; *p; p++)
        h = (h ^ (uint8_t)*p) * 16777619u;
    mac[0] = 0x00; mac[1] = 0x09; mac[2] = 0xBF;
    mac[3] = (uint8_t)(h >> 16); mac[4] = (uint8_t)(h >> 8); mac[5] = (uint8_t)h;
}

static int name_is_lan(const char *n)
{
    static const char *const good[] = { "wlan", "ap", "swlan", "softap", "eth", "wigig", "p2p", NULL };
    for (int i = 0; good[i] != NULL; i++)
        if (strncmp(n, good[i], strlen(good[i])) == 0)
            return 1;
    return 0;
}

/* getifaddrs() only exists since Android 7.0 (API 24): look it up at run time, and on Android 5/6
 * build the same list (IPv4 interfaces) with SIOCGIFCONF so the library still loads there. */
#define COMPAT_IFS 16
static struct ifaddrs compat_list[COMPAT_IFS];
static struct ifreq compat_req[COMPAT_IFS], compat_mask[COMPAT_IFS];

static int list_interfaces(struct ifaddrs **out)
{
    int (*real)(struct ifaddrs **) = (int (*)(struct ifaddrs **))dlsym(RTLD_DEFAULT, "getifaddrs");
    if (real != NULL)
        return real(out);

    struct ifconf conf;
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0)
        return -1;
    conf.ifc_len = sizeof(compat_req);
    conf.ifc_req = compat_req;
    if (ioctl(fd, SIOCGIFCONF, &conf) != 0) {
        close(fd);
        return -1;
    }
    int total = conf.ifc_len / (int)sizeof(struct ifreq), n = 0;
    for (int i = 0; i < total; i++) {
        struct ifreq q = compat_req[i];
        if (ioctl(fd, SIOCGIFFLAGS, &q) != 0)
            continue;
        struct ifaddrs *e = &compat_list[n];
        memset(e, 0, sizeof(*e));
        e->ifa_name = compat_req[i].ifr_name;
        e->ifa_flags = (unsigned short)q.ifr_flags;
        e->ifa_addr = &compat_req[i].ifr_addr;
        compat_mask[n] = compat_req[i];
        if (ioctl(fd, SIOCGIFNETMASK, &compat_mask[n]) == 0)
            e->ifa_netmask = &compat_mask[n].ifr_netmask;
        if (n > 0)
            compat_list[n - 1].ifa_next = e;
        n++;
    }
    close(fd);
    *out = n > 0 ? compat_list : NULL;
    return 0;
}

static void free_interfaces(struct ifaddrs *list)
{
    void (*real)(struct ifaddrs *) = (void (*)(struct ifaddrs *))dlsym(RTLD_DEFAULT, "freeifaddrs");
    if (list != NULL && list != compat_list && real != NULL)
        real(list);
}

/* Picks the network interface used for the LAN room. For a joiner the interface
 * on the same subnet as the host is preferred. Addresses are in network byte order. */
static int pick_interface(const char *owner_text, int host, int vpn, uint32_t *local, uint32_t *owner,
                          unsigned *index, char *ip_text, size_t ip_cap)
{
    struct ifaddrs *list = NULL, *it;
    uint32_t want_owner = 0;
    int best_score = -1;

    if (!host) {
        struct in_addr in;
        if (owner_text == NULL || inet_pton(AF_INET, owner_text, &in) != 1)
            return -1;
        want_owner = in.s_addr;
    }
    if (list_interfaces(&list) != 0)
        return -2;
    for (it = list; it != NULL; it = it->ifa_next) {
        if (it->ifa_addr == NULL || it->ifa_addr->sa_family != AF_INET)
            continue;
        if ((it->ifa_flags & IFF_UP) == 0 || (it->ifa_flags & IFF_LOOPBACK) != 0)
            continue;
        uint32_t addr = ((struct sockaddr_in *)it->ifa_addr)->sin_addr.s_addr;
        uint32_t mask = it->ifa_netmask != NULL
                            ? ((struct sockaddr_in *)it->ifa_netmask)->sin_addr.s_addr
                            : 0xffffffffu;
        unsigned idx = if_nametoindex(it->ifa_name);
        /* mobile data and VPN interfaces cannot reach players on the local network */
        if (strncmp(it->ifa_name, "rmnet", 5) == 0 || strncmp(it->ifa_name, "ccmni", 5) == 0
            || strncmp(it->ifa_name, "ppp", 3) == 0)
            continue;
        /* ZeroTier mode uses only the VPN (tun) interface; normal mode never does */
        if ((strncmp(it->ifa_name, "tun", 3) == 0) != (vpn != 0))
            continue;
        int score = name_is_lan(it->ifa_name) ? 10 : 1;
        if (host && (strncmp(it->ifa_name, "ap", 2) == 0 || strncmp(it->ifa_name, "swlan", 5) == 0
            || strncmp(it->ifa_name, "softap", 6) == 0))
            score += 2; /* this phone is the hotspot */
        if (idx == 0)
            continue;
        if (!host && ((addr & mask) == (want_owner & mask)))
            score += 100;
        if (score > best_score) {
            best_score = score;
            *local = addr;
            *index = idx;
            if (ip_text != NULL)
                inet_ntop(AF_INET, &((struct sockaddr_in *)it->ifa_addr)->sin_addr, ip_text, (socklen_t)ip_cap);
        }
    }
    free_interfaces(list);
    if (best_score < 0)
        return -3;
    *owner = host ? *local : want_owner;
    return 0;
}

extern int enet_skip_device_bind;
extern volatile int seedless_mp_connect_cancel;

/* Las dos instancias en el mismo telefono pueden hablarse por loopback, con o sin Wi-Fi o datos. */
static int pick_loopback(uint32_t *local, uint32_t *owner, unsigned *index, char *ip_text, size_t ip_cap)
{
    *index = if_nametoindex("lo");
    if (*index == 0)
        return -3;
    *local = *owner = htonl(0x7F000001u);
    snprintf(ip_text, ip_cap, "127.0.0.1");
    return 0;
}

/* mode: 1 = host, 2 = join (owner = host IPv4 text); add 16 to use ZeroTier/VPN. Returns 0 on success. */
MULTI(jint, nativeStart)(JNIEnv *env, jclass cls, jint mode, jstring name, jstring owner, jint maximum)
{
    (void)cls;
    const char *n = name != NULL ? (*env)->GetStringUTFChars(env, name, NULL) : NULL;
    const char *o = owner != NULL ? (*env)->GetStringUTFChars(env, owner, NULL) : NULL;
    uint8_t mac[6];
    uint32_t local = 0, own = 0;
    unsigned index = 0;
    char ip[64] = "";
    char diag[200] = "";
    int r;

    g_mp_diag[0] = 0;
    int vpn = (mode & 16) != 0;
    mode &= ~16;
    /* MAC de la consola (firmware real, o la generada/estable si era la de relleno; distinta en cada instancia).
     * Sin consola cargada todavia se usa la derivada del nombre, como antes. */
    if (g_nds == NULL || !nds_console_mac(g_nds, mac)) make_mac(n, mac);
    if (mode != 1 && o != NULL && strcmp(o, "127.0.0.1") == 0) {
        r = pick_loopback(&local, &own, &index, ip, sizeof ip);
    } else {
        r = pick_interface(o, mode == 1, vpn, &local, &own, &index, ip, sizeof ip);
        /* sin red local, solo el enlace entre instancias puede usar loopback */
        if (r != 0 && !vpn && mode == 1 && enet_skip_device_bind)
            r = pick_loopback(&local, &own, &index, ip, sizeof ip);
    }
    if (r != 0) {
        snprintf(g_mp_diag, sizeof g_mp_diag, "no usable Wi-Fi/LAN interface or bad address (code %d)", r);
        r = -10;
    } else {
        r = seedless_mp_start_direct_report(mode, n != NULL ? n : "DraStic", local, own, index, mac,
                                            maximum > 1 ? maximum : 2, diag, sizeof diag);
        snprintf(g_mp_diag, sizeof g_mp_diag, "mode=%d local=%s if=%u result=%d %s", (int)mode, ip,
                 index, r, diag);
    }
    LOGI("multiplayer start: %s", g_mp_diag);
    if (o != NULL) (*env)->ReleaseStringUTFChars(env, owner, o);
    if (n != NULL) (*env)->ReleaseStringUTFChars(env, name, n);
    return r;
}

/* true: abort the guest connection that is waiting (returns -4 from nativeStart); false: re-arm */
MULTI(void, nativeCancelConnect)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    seedless_mp_connect_cancel = on ? 1 : 0;
    LOGI("MPREASON connect cancel=%d", on ? 1 : 0);
}

extern int seedless_mp_app_build(void);

MULTI(jint, nativeAppBuild)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_app_build();
}

extern volatile int seedless_mp_peer_build;
extern volatile int seedless_mp_rejected_build;
extern volatile int seedless_mp_rejected_count;

/* version de la app del anfitrion que rechazo la union (0 = no se sabe) */
MULTI(jint, nativePeerBuild)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_peer_build;
}

/* anfitrion: cuantas veces alguien con otra version de la app intento entrar a la sala */
MULTI(jint, nativeRejectedCount)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_rejected_count;
}

/* anfitrion: version de la app del ultimo que intento entrar con otra version */
MULTI(jint, nativeRejectedBuild)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_rejected_build;
}

MULTI(jstring, nativeLocalAddress)(JNIEnv *env, jclass cls)
{
    (void)cls;
    uint32_t local = 0, own = 0;
    unsigned index = 0;
    char ip[64] = "";
    if (pick_interface(NULL, 1, 0, &local, &own, &index, ip, sizeof ip) != 0)
        ip[0] = 0;
    return jstr(env, ip);
}

MULTI(jstring, nativeVpnAddress)(JNIEnv *env, jclass cls)
{
    (void)cls;
    uint32_t local = 0, own = 0;
    unsigned index = 0;
    char ip[64] = "";
    if (pick_interface(NULL, 1, 1, &local, &own, &index, ip, sizeof ip) != 0)
        ip[0] = 0;
    return jstr(env, ip);
}

MULTI(void, nativeSelfLink)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    enet_skip_device_bind = on ? 1 : 0;
}

/* trucos personalizados: permitidos cuando la sala es solo el enlace entre las 2 instancias del mismo telefono */
extern int seedless_cheats_ok; /* definido en core/src/wifi/wifi_session.cpp */

JNIEXPORT jstring JNICALL Java_com_dsemu_drastic_Pokewalker_nativeWalker(JNIEnv *env, jclass cls, jstring cmd)
{
    extern void walker_command(const char *, char *, size_t);
    char out[4096];
    (void)cls;
    const char *c = (*env)->GetStringUTFChars(env, cmd, NULL);
    if (c == NULL) return NULL;
    walker_command(c, out, sizeof out);
    (*env)->ReleaseStringUTFChars(env, cmd, c);
    return (*env)->NewStringUTF(env, out);
}

MULTI(void, nativeCheatsOk)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    seedless_cheats_ok = on ? 1 : 0;
}

/* 1 si el juego esta usando Nintendo WFC (trucos y avance rapido bloqueados) */
extern int seedless_wfc_online;

extern int seedless_wfc_refused;

MULTI(jboolean, nativeWfcRefused)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return seedless_wfc_refused ? JNI_TRUE : JNI_FALSE; }

MULTI(jboolean, nativeWfcOnline)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return seedless_wfc_online ? JNI_TRUE : JNI_FALSE; }

MULTI(jboolean, nativeIsSelfLink)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return enet_skip_device_bind ? JNI_TRUE : JNI_FALSE; }

extern int audio_force_mute;
extern void audio_out_reapply_volume(void);

MULTI(void, nativeMuteAudio)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    audio_force_mute = on ? 1 : 0;
    /* the volume is only written when the game sets it: redo it so un-muting is audible right away */
    audio_out_reapply_volume();
}

extern void files_set_firmware_dir(const char *dir);

/* carpeta fija de BIOS y firmware (Android/data/<app>/files/firmware); la app la indica antes de abrir juegos */
MULTI(void, nativeSetFirmwareDir)(JNIEnv *env, jclass cls, jstring dir)
{
    (void)cls;
    const char *utf = dir != NULL ? (*env)->GetStringUTFChars(env, dir, NULL) : NULL;
    files_set_firmware_dir(utf);
    LOGI("carpeta de firmware: %s", utf != NULL ? utf : "(ninguna)");
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, dir, utf);
}

extern int seedless_boot_firmware_with_cart;

MULTI(jboolean, nativePoweredOff)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return spi_console_powered_off ? JNI_TRUE : JNI_FALSE; }

/* "Arrancar juego desde firmware": the next startGame boots through the DS firmware with the cartridge inserted */
MULTI(void, nativeFirmwareBoot)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    seedless_boot_firmware_with_cart = on ? 1 : 0;
}

extern int seedless_boot_firmware_fellback;

/* true (once) when the last game was asked to boot through the firmware but started normally because the files were missing */
MULTI(jboolean, nativeFirmwareFellBack)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    int v = seedless_boot_firmware_fellback;
    seedless_boot_firmware_fellback = 0;
    if (v) life_log("arranque por firmware cancelado: faltan BIOS/firmware en la carpeta de datos");
    return v ? JNI_TRUE : JNI_FALSE;
}

MULTI(jint, nativeFrames)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    nds_t *m = g_nds;
    if (m == NULL)
        return 0;
    nds_frame_info_t fi;
    memset(&fi, 0, sizeof fi);
    nds_frame_info(m, &fi);
    return (jint)fi.frame_counter;
}

MULTI(jstring, nativeConsoleMac)(JNIEnv *env, jclass cls)
{
    (void)cls;
    nds_t *m = g_nds;
    uint8_t mac[6];
    if (m == NULL || !nds_console_mac(m, mac))
        return NULL;
    char buf[24];
    snprintf(buf, sizeof buf, "%02X:%02X:%02X:%02X:%02X:%02X", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
    return (*env)->NewStringUTF(env, buf);
}

MULTI(jstring, nativeDiagnostic)(JNIEnv *env, jclass cls)
{ (void)cls; return jstr(env, g_mp_diag); }

MULTI(jint, nativeStop)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return seedless_mp_stop(); }

MULTI(jint, nativeLeave)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return seedless_mp_leave(); }

MULTI(void, nativeNote)(JNIEnv *env, jclass cls, jstring text)
{
    (void)cls;
    const char *utf = text != NULL ? (*env)->GetStringUTFChars(env, text, NULL) : NULL;
    LOGI("MPREASON java: %s", utf != NULL ? utf : "(null)");
    if (utf != NULL) (*env)->ReleaseStringUTFChars(env, text, utf);
}

MULTI(jint, nativeKick)(JNIEnv *env, jclass cls, jint id)
{ (void)env; (void)cls; return seedless_mp_kick(id); }

MULTI(jint, nativePause)(JNIEnv *env, jclass cls, jint paused)
{ (void)env; (void)cls; return seedless_mp_pause(paused); }

MULTI(jboolean, nativeEnabled)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return seedless_mp_enabled() ? JNI_TRUE : JNI_FALSE; }

MULTI(jstring, nativeSnapshot)(JNIEnv *env, jclass cls)
{
    (void)cls;
    char buffer[4096];
    buffer[0] = 0;
    size_t n = seedless_mp_snapshot(buffer, sizeof buffer);
    if (n >= sizeof buffer)
        buffer[sizeof buffer - 1] = 0;
    return jstr(env, buffer);
}
