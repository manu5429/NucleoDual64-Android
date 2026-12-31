/* WFC en 32 bits, prueba v9: AP virtual, conexion y red (con libnetd.so) (32 bits, libdrastic_compat): captura lo que el ARM9 manda al ARM7.
 * El WFC de la version de 64 bits emula el servicio WM, no el chip: el primer paso es
 * ver los pedidos del juego en la cola IPC (0x04000188). v7: SI modifica la respuesta del ARM7 a WM_StartScanEx.
 * v6: ademas lee el comando WM que hay detras de cada puntero (RAM principal de la DS). */
typedef unsigned int u32;
typedef unsigned short u16;
typedef unsigned char u8;
typedef __SIZE_TYPE__ size_t;
struct phdr_info { u32 addr; const char *name; };
struct ts { long sec, nsec; };
extern int dl_iterate_phdr(int (*cb)(struct phdr_info *, size_t, void *), void *data);
extern void *mmap(void *, size_t, int, int, int, long);
extern void *mremap(void *, size_t, size_t, int, ...);
extern int mprotect(void *, size_t, int);
extern long syscall(long, ...);
extern int clock_gettime(int, struct ts *);
extern int pthread_create(long *, const void *, void *(*)(void *), void *);
extern int usleep(u32);
extern char *strstr(const char *, const char *);
extern void *fopen(const char *, const char *);
extern int fprintf(void *, const char *, ...);
extern int fclose(void *);
extern int socketpair(int, int, int, int *);
extern long send(int, const void *, size_t, int);
extern long recv(int, void *, size_t, int);
extern int fork(void);
extern int dup2(int, int);
extern int close(int);
extern long read(int, void *, size_t);
extern int execv(const char *, char *const *);
extern void _exit(int);
extern int access(const char *, int);
extern int open(const char *, int, ...);
extern char *fgets(char *, int, void *);
extern unsigned long strtoul(const char *, char **, int);
extern int getpid(void);

#ifndef NR_VM_READV
#define NR_VM_READV 376      /* process_vm_readv en ARM de 32 bits */
#endif
struct iov { void *p; size_t n; };

/* lectura que falla con error en vez de cerrar la app */
static int peek(u32 src, void *dst, u32 n)
{
    struct iov l = { dst, n }, r = { (void *)(size_t)src, n };
    return syscall(NR_VM_READV, (long)getpid(), &l, 1L, &r, 1L, 0L) == (long)n;
}

#include "fwpatch.h"

/* La cabecera del cartucho queda copiada en 0x027FFE00 (offset 0x3FFE00 de la RAM).
 * Se busca el logo de Nintendo (+0xC0) y se comprueba su CRC (+0x15C = 0xCF56). */
#define NC 64
struct cand { u32 base, start, header; };
static struct cand work[NC], cands[NC];
static volatile u32 candidates;
static u32 ram, scans, nwork, scan_ms;

/* El primer pedido del WM (0 = Initialize, 3 = Enable) lleva tres punteros a la RAM principal
 * (buzon ARM7, estado y FIFO). Es lo unico que se acepta: una coincidencia floja elegia basura. */
static int is_wm_init(u32 b, u32 off)
{
    u32 w[4];
    if (!peek(b + off, w, 16)) return 0;
    u32 id = w[0];
    if (id != 0u && id != 3u) return 0;
    return (w[1] >> 24) == 2u && (w[2] >> 24) == 2u && (w[3] >> 24) == 2u;
}

/* las candidatas con la cabecera del cartucho desplazan a las que no la tienen */
static void add(u32 b, u32 start, u32 header)
{
    u32 k;
    for (k = 0; k < nwork; k++) if (work[k].base == b) { work[k].header |= header; return; }
    if (nwork < NC) k = nwork++;
    else {
        if (!header) return;
        for (k = 0; k < NC && work[k].header; k++) ;
        if (k == NC) return;
    }
    work[k].base = b; work[k].start = start; work[k].header = header;
}

static u32 now_ms(void)
{
    struct ts t = { 0, 0 };
    clock_gettime(1, &t);                   /* CLOCK_MONOTONIC */
    return (u32)t.sec * 1000u + (u32)(t.nsec / 1000000);
}

static volatile u32 rescan;              /* se cargo otro juego: hay que volver a buscar */

/* Cada juego reserva su memoria de nuevo: lo encontrado para el anterior ya no vale. */
void wfc_new_game(void)
{
    ram = 0;
    candidates = 0;
    rescan = 1;
}

/* Recorre toda la memoria: SOLO se llama desde el hilo de fondo (antes iba en el de emulacion).
 * Devuelve cuantas candidatas tienen la cabecera del cartucho. */
static u32 find_ram(void)
{
    char line[512];
    void *f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    u32 t0 = now_ms();
    scans++; nwork = 0;
    while (fgets(line, sizeof line, f)) {
        char *e;
        u32 a = (u32)strtoul(line, &e, 16);
        if (*e != '-') continue;
        u32 z = (u32)strtoul(e + 1, &e, 16);
        if (e[0] != ' ' || e[1] != 'r' || e[2] != 'w') continue;
        /* la memoria de Java nunca es la RAM del juego, y leerla entera puede cargarla en RAM */
        if (strstr(e, "dalvik")) continue;
        /* de /dev solo interesan ashmem (ahi reserva el motor) y zero */
        if (strstr(e, "/dev/") && !strstr(e, "/dev/ashmem") && !strstr(e, "/dev/zero")) continue;
        if (z - a >= 0x400000u) add(a, a, 0);    /* por si la RAM empieza donde el mapeo */
        for (u32 at = a; at < z; at += 0x1000u) {
            u32 logo[2], hit = at + 0xec0u; u16 crc;
            if (!peek(hit, logo, 8) || logo[0] != 0x51aeff24u || logo[1] != 0x21a29a69u) continue;
            u32 bb = hit - 0x3ffec0u;
            if (peek(bb + 0x3fff5cu, &crc, 2) && crc == 0xcf56u) add(bb, a, 1);
        }
    }
    fclose(f);
    u32 headers = 0;
    candidates = 0;
    __sync_synchronize();
    for (u32 i = 0; i < nwork; i++) { cands[i] = work[i]; headers += work[i].header; }
    __sync_synchronize();
    candidates = nwork;
    scan_ms = now_ms() - t0;
    return headers;
}

/* barato: elige entre las candidatas; primero las que tienen la cabecera del cartucho */
static void pick_ram(u32 off)
{
    u32 n = candidates;
    for (u32 pass = 0; pass < 2 && !ram; pass++)
        for (u32 i = 0; i < n; i++)
            if (cands[i].header == !pass && is_wm_init(cands[i].base, off)) { ram = cands[i].base; break; }
}

#define IOW9 0x01b51cu   /* escritura de 32 bits de I/O del ARM9 */
#define IOW7 0x01fae0u   /* escritura de 32 bits de I/O del ARM7 */
typedef void (*write_t)(void *, u32, u32);
static u32 base;

#define NEV 1500
struct ev { u32 arm7, word, patched, data[6], ms; };
static struct ev evs[NEV];
static volatile u32 nev, total, injected;
static u32 scan[8], have_scan;   /* ultimo pedido WM_StartScanEx */

/* AP virtual: el mismo que usa la version de 64 bits */
static const u8 apmac[6] = { 0x02, 0x50, 0x57, 0x49, 0x46, 0x49 };

static volatile u8 *guest(u32 addr, u32 len)
{
    u32 off = addr & 0x3fffffu;
    if (!ram || (addr >> 24) != 2u || off + len > 0x400000u) return 0;
    return (volatile u8 *)(size_t)(ram + off);
}
static void put16(volatile u8 *p, u32 v) { p[0] = (u8)v; p[1] = (u8)(v >> 8); }
static void put32(volatile u8 *p, u32 v) { put16(p, v); put16(p + 2, v >> 16); }

/* agrega el AP a la respuesta del escaneo; devuelve 1 si la modifico */
static u32 inject(u32 replyaddr)
{
    volatile u8 *r = guest(replyaddr, 112);
    const u8 *q = (const u8 *)scan;
    if (!r || !have_scan) return 0;
    u32 mask = scan[0] >> 16, buf = scan[1], size = scan[2] & 0xffffu;
    if (!(mask & 1u) || size < 64u) return 0;          /* el AP esta en el canal 1 */
    int any = 1, same = 1;                             /* filtro por BSSID */
    for (int i = 0; i < 6; i++) { if (q[12 + i] != 0xff) any = 0; if (q[12 + i] != apmac[i]) same = 0; }
    if (!any && !same) return 0;
    u32 sl = q[20] | (q[21] << 8);                     /* filtro por nombre de red */
    for (u32 i = 0; i < sl && i < 10u; i++) if (i >= 7u || q[22 + i] != (u8)"Drastic"[i]) return 0;
    volatile u8 *b = guest(buf, 64);
    if (!b) return 0;
    for (int i = 0; i < 64; i++) b[i] = 0;
    put16(b, 32);                 /* longitud en medias palabras */
    put16(b + 2, 0xa0);           /* senal */
    for (int i = 0; i < 6; i++) b[4 + i] = apmac[i];
    put16(b + 10, 7);
    for (int i = 0; i < 7; i++) b[12 + i] = (u8)"Drastic"[i];
    put16(b + 0x2c, 0x21);        /* sin clave */
    put16(b + 0x2e, 3);
    put16(b + 0x30, 3);
    put16(b + 0x32, 100);
    put16(b + 0x34, 1);
    put16(b + 0x36, 1);           /* canal */
    put16(r + 2, 0);              /* sin error */
    put16(r + 8, 5);              /* red encontrada */
    put16(r + 10, mask);
    put16(r + 14, 1);
    put32(r + 16, buf);
    put16(r + 80, 3);
    injected++;
    return 1;
}

static u32 status, ours, linked, dcfs, sent, snap_status, snap_ofs;
static u8 snap[0x200];

/* La memoria de estado del WM cambia de sitio segun la version del SDK del juego. Se distingue
 * por la mascara de canales permitidos (+0x1F4 nueva, +0x1F0 anterior). */
static int mask_like(u32 v) { return v != 0 && (v & ~0x7ffeu) == 0 && (v & (v >> 1)) != 0; }
static u32 layout_shift(volatile u8 *st)
{
    u32 a = st[0x1f4] | (st[0x1f5] << 8), b = st[0x1f0] | (st[0x1f1] << 8);
    return (!mask_like(a) && mask_like(b)) ? 4u : 0u;
}

static u32 connected(u32 replyaddr)
{
    volatile u8 *r = guest(replyaddr, 32), *st = guest(status, 0x200);
    if (!r || !st) return 0;
    for (int i = 0; i < 0x200; i++) snap[i] = st[i];
    snap_status = status;
    u32 d = snap_ofs = layout_shift(st);
    put16(r + 2, 0); put32(r + 4, 0);
    put16(r + 8, 7);                      /* conectado */
    put16(r + 10, 1);                     /* numero de cliente */
    for (int i = 0; i < 6; i++) r[16 + i] = apmac[i];
    put16(st, 8);                         /* estado WM: hijo conectado */
    put16(st + 0xe6 - d, 2);
    put16(st + 0x182 - d, 1);
    put16(st + 0xbc - d, 3);
    put16(st + 0x188 - d, 1);
    put16(st + 0x190 - d, 1);
    for (int i = 0; i < 6; i++) st[0x18a - d + i] = apmac[i];
    linked++;
    return 1;
}

/* respuestas del ARM7 despues del escaneo */
static u32 patch_link(u32 addr, u32 api, u32 err)
{
    volatile u8 *r = guest(addr, 32), *st = guest(status, 0x200);
    if (!ours || !r) return 0;
    if (api == 12u && err) return connected(addr);
    if (!linked || !st) return 0;
    if (api == 17u) {                     /* StartDCF */
        if (err) { put16(r + 2, 0); put16(r + 4, 14); put16(r + 8, 14); }
        put16(st, 11);
        if (!(st[0x10] | st[0x11] | st[0x12] | st[0x13])) put32(st + 0x10, 1);
        dcfs++;
        return err != 0;
    }
    if (api == 18u && err) { put16(r + 2, 0); put32(r + 4, 0); return 1; }   /* SetDCFData */
    if (api == 19u) { if (err) put16(r + 2, 0); put16(st, 8); return 1; }    /* EndDCF */
    return 0;
}

/* ---- red: tramas entre el juego y netd ---- */
#define NRX 64
#define FRAME 1516
static u8 rxq[NRX][FRAME];
static u16 rxlen[NRX];
static volatile u32 rxhead, rxtail, to_net, from_net, delivered;
static int netfd = -1;
static u32 dcfbuf, wmreply, dcf_on;
static write_t orig9, orig7;

static volatile u32 net_state;       /* de netd: bit0 en linea, bit1 rechazado por trucos */
static volatile int cheats = -1;     /* de la app: -1 sin informar */

static void send_cheats(void)
{
    u8 m[2] = { 'C', (u8)(cheats != 0) };
    if (netfd >= 0 && cheats >= 0) send(netfd, m, 2, 0x4040);
}

#ifdef WM64
extern int seedless_wfc_online, seedless_wfc_refused, seedless_cheats_running; /* infra_stack.cpp */
extern int wm64_wifi_used(void);
extern int wm64_online(void);
#endif

/* Multiplayer.nativeWfc32(trucos): guarda el aviso y devuelve bit0 en linea, bit1 rechazado, bit2 juego conectado. */
__attribute__((visibility("default")))
int Java_com_dsemu_drastic_Multiplayer_nativeWfc32(void *env, void *cls, int value)
{
    (void)env; (void)cls;
    if (value >= 0 && value != cheats) { cheats = value; send_cheats(); }
#ifdef WM64
    /* v55: con WM64 no hay netd; internet va por InfraStack dentro de este proceso, y de ahi sale el aviso */
    if (cheats >= 0) seedless_cheats_running = cheats != 0;
    return (wm64_online() ? 1 : 0) | (seedless_wfc_refused ? 2 : 0) | (wm64_wifi_used() ? 4 : 0);
#else
    return (int)(net_state | (linked ? 4u : 0u));
#endif
}

static void net_reset(void)
{
    u8 z = 0;
    rxtail = rxhead;
    if (netfd >= 0) send(netfd, &z, 1, 0x4040);   /* MSG_DONTWAIT | MSG_NOSIGNAL */
}

/* WM_SetDCFData: destino en +4, puntero en +12, longitud en +16; los datos empiezan con LLC/SNAP */
static void net_send(volatile u8 *rq)
{
    static u8 f[FRAME];
    u32 ptr = rq[12] | (rq[13] << 8) | (rq[14] << 16) | ((u32)rq[15] << 24);
    u32 size = rq[16] | (rq[17] << 8);
    if (netfd < 0 || size < 8 || size > 1508) return;
    volatile u8 *d = guest(ptr, size), *st = guest(status, 0x200);
    if (!d || !st || d[0] != 0xaa || d[1] != 0xaa || d[2] != 0x03) return;
    for (int i = 0; i < 6; i++) { f[i] = rq[4 + i]; f[6 + i] = st[0xe0 - snap_ofs + i]; }
    f[12] = d[6]; f[13] = d[7];
    for (u32 i = 8; i < size; i++) f[14 + i - 8] = d[i];
    if (send(netfd, f, 14 + size - 8, 0x4040) > 0) to_net++;
}

/* entrega una trama al juego como aviso de WM_StartDCF (estado 15) */
static void pump(void *state)
{
    static u32 busy;
    if (!dcf_on || busy || rxtail == rxhead) return;
    volatile u8 *flag = guest(0x027fff96u, 2), *r = guest(wmreply, 32), *st = guest(status, 2);
    if (!flag || !r || !st || (flag[0] & 1) || st[0] != 11) return;
    u8 *f = rxq[rxtail % NRX];
    u32 n = rxlen[rxtail % NRX];
    u32 length = n - 14 + 8, total_ = 0x2c + ((length + 1u) & ~1u);
    volatile u8 *b = guest(dcfbuf, total_);
    if (n < 14 || !b) { rxtail++; return; }
    busy = 1;
    for (u32 i = 0; i < total_; i++) b[i] = 0;
    put16(b + 6, length);
    put16(b + 0x0e, 0xc200);
    for (int i = 0; i < 6; i++) { b[0x18 + i] = f[i]; b[0x1e + i] = f[6 + i]; b[0x24 + i] = apmac[i]; }
    b[0x2c] = 0xaa; b[0x2d] = 0xaa; b[0x2e] = 0x03;
    for (u32 i = 12; i < n; i++) b[0x32 + i - 12] = f[i];
    for (int i = 0; i < 32; i++) r[i] = 0;
    put16(r, 17);
    put16(r + 4, 15);
    put32(r + 8, dcfbuf);
    flag[0] |= 1;
    rxtail++;
    delivered++;
    orig7(state, 0x188u, (wmreply << 6) | 10u);
    busy = 0;
}

#include "lan.h"

/* El motor de 32 bits deja la MAC de relleno 00:01:02:03:04:05, igual en todos los telefonos, y en una
 * partida cada uno necesita la suya. Se usa la de la fila "MAC" de la app (system/nds_mac_user.bin). */
static u8 my_mac[6];
/* la 2da instancia corre en el proceso ":b" */
static int second_instance(void)
{
    char name[96] = { 0 };
    int fd = open("/proc/self/cmdline", 0);
    if (fd < 0) return 0;
    long n = read(fd, name, sizeof name - 1);
    close(fd);
    for (long i = 1; i < n && name[i]; i++) if (name[i - 1] == ':' && name[i] == 'b') return 1;
    return 0;
}
static int read_mac(const char *path)
{
    int fd = open(path, 0), ok = 0;
    if (fd >= 0) { ok = read(fd, my_mac, 6) == 6 && !(my_mac[0] & 1) && (my_mac[0] | my_mac[1] | my_mac[2] | my_mac[3]); close(fd); }
    return ok;
}
/* la MAC que la app ya resolvio (misma regla que en 64 bits, con cualquier carpeta de DraStic) */
static u8 app_mac[6];
static int app_mac_set;
void wfc_set_mac(const u8 *mac)
{
    app_mac_set = mac != 0;
    for (int i = 0; mac && i < 6; i++) app_mac[i] = mac[i];
}
static void load_mac(void)
{
    if (app_mac_set) { for (int i = 0; i < 6; i++) my_mac[i] = app_mac[i]; return; }
    /* como firmware.c en 64 bits: MAC propia de la instancia 2, o la de la 1 cambiando el ultimo bit */
    if (second_instance()) {
        if (read_mac("/storage/emulated/0/DraStic/system/nds_mac_user2.bin")) return;
        if (access("/storage/emulated/0/DraStic/system/nds_mac_fw2.bin", 0) != 0
            && read_mac("/storage/emulated/0/DraStic/system/nds_mac_user.bin")) { my_mac[5] ^= 1; return; }
        for (int i = 0; i < 6; i++) my_mac[i] = 0;
        my_mac[1] = 0x09; my_mac[2] = 0xbf;           /* sin MAC: wm64 crea una al azar para este proceso */
        return;
    }
    int fd = open("/storage/emulated/0/DraStic/system/nds_mac_user.bin", 0);
    int ok = 0;
    if (fd >= 0) { ok = read(fd, my_mac, 6) == 6 && !(my_mac[0] & 1) && (my_mac[0] | my_mac[1] | my_mac[2] | my_mac[3]); close(fd); }
    if (ok) return;
    my_mac[0] = 0x00; my_mac[1] = 0x09; my_mac[2] = 0xbf;
    my_mac[3] = (u8)(room_id >> 4); my_mac[4] = (u8)(room_id >> 12); my_mac[5] = (u8)(room_id >> 20);
}
/* como wifi_core.c en 64 bits: en una sala el juego usa la MAC de la sala; sin sala, la elegida */
extern int seedless_mp_enabled(void);
extern void seedless_mp_mac(u8 mac[6]);
static u8 used_mac[6];
const u8 *wfc_current_mac(void)
{
    if (seedless_mp_enabled()) seedless_mp_mac(used_mac);
    else for (int i = 0; i < 6; i++) used_mac[i] = my_mac[i];
    return used_mac;
}
static void fix_mac(volatile u8 *m)
{
    if (!m || !room_id) return;
    for (int i = 0; i < 6; i++) if (m[i] != i) return;          /* solo se cambia la de relleno */
    const u8 *mac = wfc_current_mac();
    for (int i = 0; i < 6; i++) m[i] = mac[i];
}
static void fix_macs(void)
{
    volatile u8 *st = guest(status, 0x200);
    fix_mac(guest(0x027ffcf4u, 6));                              /* la que lee OS_GetMacAddress */
    if (st) fix_mac(st + 0xe0 - layout_shift(st));
}

static void *reader(void *arg)
{
    (void)arg;
    for (;;) {
        static u8 f[FRAME];
        long n = recv(netfd, f, FRAME, 0);
        if (n <= 0) { if (n == 0) break; usleep(10000); continue; }
        if (n == 2 && f[0] == 'S') { net_state = f[1] & 3u; continue; }
        if (n < 14 || rxhead - rxtail >= NRX) continue;      /* cola llena: se pierde, como en Wi-Fi */
        for (long i = 0; i < n; i++) rxq[rxhead % NRX][i] = f[i];
        rxlen[rxhead % NRX] = (u16)n;
        from_net++;
        __sync_synchronize();
        rxhead++;
    }
    return 0;
}

static const char *net_status = "sin iniciar";
static int logs_on(void);
extern int mkdir(const char *, unsigned int);
static void net_start(const char *libpath)
{
    static char exe[512];
    int i = 0, slash = -1, sv[2];
    for (; libpath[i] && i < 490; i++) { exe[i] = libpath[i]; if (libpath[i] == '/') slash = i; }
    const char *name = "libnetd.so";
    for (i = 0; name[i]; i++) exe[slash + 1 + i] = name[i];
    exe[slash + 1 + i] = 0;
    if (access(exe, 1) != 0) { net_status = "no se encuentra libnetd.so ejecutable"; return; }
    if (socketpair(1, 5, 0, sv) != 0) { net_status = "socketpair fallo"; return; }
    int log = -1;                                     /* wfc_net.txt solo con el interruptor de registros */
    if (logs_on()) {
        mkdir("/storage/emulated/0/DraStic/logs", 0775);
        log = open("/storage/emulated/0/DraStic/logs/wfc_net.txt", 01101, 0644);
        if (log < 0) log = open("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_net.txt", 01101, 0644);
    }
    char *argv[2] = { exe, 0 };
    int pid = fork();
    if (pid == 0) {
        dup2(sv[1], 0);
        if (log >= 0) dup2(log, 2);
        for (int fd = 3; fd < 1024; fd++) close(fd);
        execv(exe, argv);
        _exit(127);
    }
    close(sv[1]);
    if (log >= 0) close(log);
    if (pid < 0) { net_status = "fork fallo"; close(sv[0]); return; }
    netfd = sv[0];
    long t;
    pthread_create(&t, 0, reader, 0);
    net_status = "netd iniciado";
}

#define NLAST 200
static struct ev last[NLAST];                 /* los ultimos, aunque el registro principal se llene */
static u32 nlast, t0, asked[64], answered[64], lasterr[64], detailed[64];

static void push(struct ev e)
{
    e.ms = now_ms() - t0;
    last[nlast++ % NLAST] = e;
    if (nev < NEV) { evs[nev] = e; nev++; }
}

/* bloque de memoria del juego, en filas de 24 bytes marcadas "datos (tag)" */
static void detail(u32 tag, u32 addr, u32 len)
{
    volatile u8 *d = len ? guest(addr, len) : 0;
    for (u32 o = 0; d && o < len; o += 24) {
        struct ev x = { 2, tag, 0, { 0, 0, 0, 0, 0, 0 } };
        for (u32 i = 0; i < 24 && o + i < len; i++) x.data[i / 4] |= (u32)d[o + i] << (8 * (i & 3));
        push(x);
    }
}

/* lo que hace falta para la etapa 3: conexion (12), inicio MP (14), envio (15) y fin (16) */
static void mp_detail(u32 api, u32 addr, volatile u8 *rq)
{
    if (api < 12u || api > 16u || detailed[api] >= (api == 15u ? 40u : 6u)) return;
    detailed[api]++;
    detail(api * 100u, addr, 48);
    if (api == 12u) detail(1201u, le32(rq + 4), BSS_LEN);
    if (api == 15u) {
        u32 len = le16(rq + 8);
        detail(1501u, le32(rq + 4), len > 96u ? 96u : len);
    }
}

static u32 wm14;                              /* ultimo pedido de StartMP */
static void *state7;

static u32 record(u32 arm7, u32 value)     /* devuelve 1 si el pedido no debe llegar al motor */
{
    u32 addr = value >> 6;
    if (!arm7) {
        u32 off = addr & 0x3fffffu;
        if (!ram && (addr >> 24) == 2u && off <= 0x3fffe0u) pick_ram(off);
    }
    struct ev e = { arm7, value, 0, { 0, 0, 0, 0, 0, 0 } };
    volatile u8 *p = guest(addr, 32);
    if (p) for (int i = 0; i < 6; i++) e.data[i] = ((volatile u32 *)p)[i];
    if (p && !arm7 && (e.data[0] & 0x7fffu) == 38u) {
        for (int i = 0; i < 8; i++) scan[i] = ((volatile u32 *)p)[i];
        have_scan = 1;
    }
    if (p) {
        u32 a = e.data[0] & (arm7 ? 0xffffu : 0x7fffu);
        if (a < 64u && arm7) { answered[a]++; if (e.data[0] >> 16) lasterr[a] = e.data[0] >> 16; }
        else if (a < 64u) asked[a]++;
    }
    if (p && !arm7) {
        u32 api = e.data[0] & 0x7fffu;
        if (api == 14u) wm14 = addr;
        lan_request(p, api);
        if (api == 1u || api >= 7u) fix_macs();
        if ((api == 15u || api == 16u) && mp_on) {
            static u32 shown;
            if (shown < 12u) { shown++; push(e); mp_detail(api, addr, p); }
            return mp_request(addr, api);
        }
        if (api >= 12u && api <= 16u) {
            push(e);
            mp_detail(api, addr, p);
            if (api == 13u) { dcf_on = 0; rxtail = rxhead; ours = 0; }
            if (api != 12u) return 0;
        }
        if (api == 0u || api == 3u) { status = e.data[2]; wmreply = e.data[3]; }
        if (api == 7u) {                  /* modo local: parametros de la sala (64 bytes) y sus datos del juego */
            volatile u8 *pp = guest(e.data[1], 64);
            if (pp) {
                u32 info = *(volatile u32 *)pp, len = *(volatile u16 *)(pp + 4);
                volatile u8 *gi = len && len <= 112u ? guest(info, 112) : 0;
                push(e);
                for (int k = 0; k < 3; k++) {          /* "datos (7)": parametros */
                    struct ev x = { 2, 7, 0, { 0, 0, 0, 0, 0, 0 } };
                    for (int i = 0; i < 6 && k * 6 + i < 16; i++) x.data[i] = ((volatile u32 *)pp)[k * 6 + i];
                    push(x);
                }
                for (int k = 0; gi && k < 5; k++) {    /* "datos (112)": informacion de la sala */
                    struct ev x = { 2, 112, 0, { 0, 0, 0, 0, 0, 0 } };
                    for (int i = 0; i < 6 && k * 6 + i < 28; i++) x.data[i] = ((volatile u32 *)gi)[k * 6 + i];
                    push(x);
                }
                return 0;
            }
        }
        if (api == 17u && linked) { dcfbuf = e.data[1]; net_reset(); dcf_on = 1; }
        if (api == 1u || api == 2u || api == 6u || api == 13u || api == 19u) { dcf_on = 0; rxtail = rxhead; }
        if (api == 18u && dcf_on) net_send(p);
        if (api == 1u || api == 2u || api == 6u || api == 13u) ours = 0;
        if (api == 12u) {                 /* pide conectarse: es a nuestra red? */
            volatile u8 *bss = guest(e.data[1], 16);
            ours = bss != 0;
            for (int i = 0; bss && i < 6; i++) if (bss[4 + i] != apmac[i]) ours = 0;
        }
        if (api == 18u) {                 /* datos que envia el juego */
            u32 len = e.data[4] & 0xffffu;
            volatile u8 *d = guest(e.data[3], 48);
            push(e);
            if (d) {
                struct ev x = { 2, len, 0, { 0, 0, 0, 0, 0, 0 } };
                for (int k = 0; k < 2; k++) {
                    for (int i = 0; i < 6; i++) x.data[i] = ((volatile u32 *)(d + 24 * k))[i];
                    push(x);
                }
                sent++;
            }
            return 0;
        }
    }
    if (p && arm7) e.patched |= patch_link(addr, e.data[0] & 0xffffu, e.data[0] >> 16);
    if (p && arm7) e.patched |= lan_reply(addr, e.data[0]);
    if (p && arm7 && (e.data[0] & 0xffffu) <= 4u) fix_macs();
    if (p && arm7 && (e.data[0] & 0xffffu) == 14u && !(p[2] | p[3]) && le16(p + 4) == 10u && wm14) {
        volatile u8 *rq = guest(wm14, 32);
        if (rq) mp_start(rq);
    }
    /* en la respuesta: +2 error, +8 estado (3 inicio, 4 sin red, 5 encontrada) */
    if (p && arm7 && (e.data[0] & 0xffffu) == 38u) {
        u32 st = e.data[2] & 0xffffu;
        if (st == 4u || st == 5u || (e.data[0] >> 16)) e.patched |= inject(addr);
    }
    /* la busqueda se repite sin parar: se guardan las primeras para no llenar el registro */
    static u32 scan_events, measure_events;
    u32 cmd = p ? e.data[0] & (arm7 ? 0xffffu : 0x7fffu) : 0u;
    if (cmd == 10u && !e.patched && ++scan_events > 24u) return 0;
    if (cmd == 30u && ++measure_events > 12u) return 0;
    if (cmd == 12u && !arm7) return 0;        /* ya guardado con su detalle */
    push(e);
    return 0;
}

/* v23: el modo inalambrico lo atiende WMService (64 bits) a traves de wm64.cpp */
extern int wm64_request(u8 *ram, const u8 *mac, u32 word, void (*send)(u32));
extern void wm64_tick(void);
extern void wm64_ipc(u32 word);
extern void wm64_engine(u32 word);
extern void wm64_report(void *file);
extern void wm64_memory(int second);
extern int wm64_game_seen(void);
extern int seedless_mp_enabled(void);
extern void wm64_note(const char *text);
extern void wm64_ipc7(u32 word);
static void wm64_send(u32 word)
{
    if (state7) { wm64_ipc7(word); orig7(state7, 0x188u, word); }
    else wm64_note("RESPUESTA perdida: el motor aun no tiene estado del ARM7");
}

static void hook9(void *state, u32 addr, u32 value)
{
#ifdef WM64
    if (addr == 0x188u) wm64_ipc(value);
    if (addr == 0x188u && (value & 31u) == 10u) {
        u32 a = value >> 6, off = a & 0x3fffffu;
        total++;
        if (!ram && (a >> 24) == 2u && off <= 0x3fffe0u) pick_ram(off);
        const u8 *mac = wfc_current_mac();
        /* La MAC que lee el juego (OS_GetMacAddress) sigue siendo la de relleno 00:01:02:03:04:05, igual en
         * las dos instancias, y en la Sala Union la otra no aparecia. El parche del camino viejo (fix_macs)
         * no se ejecuta con WM64, asi que se pone aqui, antes de atender cada pedido. */
        volatile u8 *own = guest(0x027ffcf4u, 6);
        if (own && (mac[3] | mac[4] | mac[5])
            && own[0] == 0 && own[1] == 1 && own[2] == 2 && own[3] == 3 && own[4] == 4 && own[5] == 5)
            for (int i = 0; i < 6; i++) own[i] = mac[i];
        if (wm64_request((u8 *)(size_t)ram, mac, value, wm64_send)) return;
    }
    orig9(state, addr, value);
    wm64_tick();
    return;
#endif
    if (addr == 0x188u) {
        total++;
        if ((value & 31u) == 10u && record(0, value)) { mp_tick(state7); return; }
    }
    orig9(state, addr, value);
    pump(state);
    mp_tick(state7);
}

/* invitado: el motor no sabe que la conexion existe y a los pocos segundos la corta; si el anfitrion
 * sigue ahi, ese aviso se descarta */
static int engine_cut(u32 value)
{
    volatile u8 *p = guest(value >> 6, 32), *flag = guest(0x027fff96u, 2);
    if (!p || !flag || le16(p + 8) != 9u) return 0;
    if (room_linked) { if (le16(p) != 12u || now_ms() - far_time > 3000u) return 0; }
    else if (le16(p) != 8u || !hosting || !guest_in) return 0;   /* lo mismo en el anfitrion */
    flag[0] &= ~1;
    volatile u8 *st = guest(status, 0x200);
    if (st && mp_on) { put16(st, room_linked ? 10 : 9); put32(st + 0xc, 1); }
    mp_cuts++;
    return 1;
}

static void hook7(void *state, u32 addr, u32 value)
{
    state7 = state;
#ifdef WM64
    if (addr == 0x188u) wm64_ipc7(value);
    if (addr == 0x188u && (value & 31u) == 10u) wm64_engine(value);
    orig7(state, addr, value);
    wm64_tick();
    return;
#endif
    if (addr == 0x188u && (value & 31u) == 10u) {
        if (engine_cut(value)) return;
        if (mp_pending) { mp_clash++; mp_pending = 0; }
        record(1, value);                       /* antes de que el juego la lea */
    }
    orig7(state, addr, value);
    pump(state);
    if (addr == 0x188u) host_tick(state);
    mp_tick(state);
}

static int hook(u32 off, u32 i0, u32 i1, write_t repl, write_t *orig)
{
    volatile u32 *fn = (volatile u32 *)(base + off);
    if (fn[0] != i0 || fn[1] != i1) return 0;
    u32 *tr = mmap(0, 0x1000, 3, 0x22, -1, 0);
    if (tr == (u32 *)-1) return 0;
    tr[0] = fn[0]; tr[1] = fn[1]; tr[2] = 0xe51ff004u; tr[3] = base + off + 8;
    if (mprotect(tr, 0x1000, 5) != 0) return 0;
    syscall(0xf0002, tr, tr + 4, 0);
    *orig = (write_t)(u32)tr;
    u32 page = (base + off) & ~0xfffu;
    u32 *copy = mmap(0, 0x1000, 3, 0x22, -1, 0);
    if (copy == (u32 *)-1) return 0;
    for (int i = 0; i < 0x400; i++) copy[i] = ((volatile u32 *)page)[i];
    u32 *p = copy + ((base + off - page) >> 2);
    p[0] = 0xe51ff004u;                 /* ldr pc, [pc, #-4] */
    p[1] = (u32)repl;
    if (mprotect(copy, 0x1000, 5) != 0) return 0;
    if (mremap(copy, 0x1000, 0x1000, 3, (void *)page) != (void *)page) return 0;
    syscall(0xf0002, page, page + 0x1000, 0);
    return 1;
}

static const char *install(void)
{
    /* primero el ARM7: sin ese desvio no hay prueba */
    if (!hook(IOW7, 0xe92d4df0u, 0xe28db018u, hook7, &orig7)) return "no se pudo desviar el ARM7";
    if (!hook(IOW9, 0xe92d4bf0u, 0xe28db018u, hook9, &orig9)) return "no se pudo desviar el ARM9";
    return "desvios instalados";
}

extern int rename(const char *, const char *);
static u32 wm_status(void) { return status; }   /* dentro de report, "status" es otra cosa */

/* v57: en 32 bits los registros van apagados; se encienden creando el archivo DraStic/wfc_logs.txt */
static int logs_on(void) { return access("/storage/emulated/0/DraStic/wfc_logs.txt", 0) == 0; }

static void report(const char *status)
{
    if (!logs_on()) return;
    mkdir("/storage/emulated/0/DraStic/logs", 0775);
#ifdef WM64
    wm64_memory(second_instance());
#endif
    static const char *paths[] = { "/storage/emulated/0/DraStic/logs/wfc_diag.txt",
        "/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_diag.txt",
        "/storage/emulated/0/DraStic/logs/wfc_partida.txt",     /* solo con conexion: abrir la app no la borra */
        "/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_partida.txt" };
    static u32 kept;
    if (!kept && !second_instance()) {
        kept = 1;
        rename(paths[0], "/storage/emulated/0/DraStic/logs/wfc_diag_anterior.txt");
        rename(paths[1], "/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_diag_anterior.txt");
    }
    if (second_instance()) {                          /* la 2da instancia escribe sus propios archivos */
        paths[0] = "/storage/emulated/0/DraStic/logs/wfc_diag_2.txt";
        paths[1] = "/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_diag_2.txt";
        paths[2] = "/storage/emulated/0/DraStic/logs/wfc_partida_2.txt";
        paths[3] = "/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_partida_2.txt";
    }
    for (int k = 0; k < 4; k++) {
        if (k >= 2 && !join_recv && !join_ok) continue;
        void *f = fopen(paths[k], "w");
        if (!f) continue;
        u32 n = nev;
        #ifdef WM64
        fprintf(f, "diagnostico v57\nestado: %s\n", status);
        fprintf(f, "ram: %s %08x (candidatas %u)\n", ram ? "encontrada" : "NO encontrada", ram, candidates);
        fprintf(f, "en linea: %d  rechazado: %d  trucos: %d\n", seedless_wfc_online, seedless_wfc_refused, cheats);
        wm64_report(f);
        fclose(f);
        continue;
#endif
        fprintf(f, "diagnostico v22\nestado: %s\n", status);
        fprintf(f, "ram: %s %08x (candidatas %u)\n", ram ? "encontrada" : "NO encontrada", ram, candidates);
        fprintf(f, "busqueda de RAM en segundo plano: %u veces, la ultima %u ms\n", scans, scan_ms);
        fprintf(f, "en linea: %u  rechazado: %u  trucos: %d\n", net_state & 1u, (net_state >> 1) & 1u, cheats);
        fprintf(f, "redes inyectadas: %u\neventos WM: %u (9=juego, 7=respuesta)\n", injected, n);
        fprintf(f, "conectado: %u  StartDCF: %u  paquetes del juego: %u  estado=%08x variante=%u\n",
                linked, dcfs, sent, snap_status, snap_ofs);
        if (linked) for (int i = 0; i < 0x200; i += 32) {
            fprintf(f, "st %03x", i);
            for (int j = 0; j < 32; j += 4) fprintf(f, " %08x", *(u32 *)(snap + i + j));
            fprintf(f, "\n");
        }
        fprintf(f, "red: %s  al exterior=%u  del exterior=%u  entregadas al juego=%u\n",
                net_status, to_net, from_net, delivered);
        fprintf(f, "modo local: red %s  anunciando=%u  anuncios enviados=%u fallidos=%u  recibidos=%u\n",
                lan_status, hosting, lan_tx, lan_tx_fail, lan_rx);
        fprintf(f, "modo local: busquedas del juego=%u  sala entregada al juego=%u\n", lan_scans, lan_shown);
        fprintf(f, "conexion: pedidos enviados=%u recibidos=%u  aceptada en este telefono=%u  avisos al juego=%u\n",
                join_sent, join_recv, join_ok, join_told);
        {
            volatile u8 *st = guest(wm_status(), 0x200);
            fprintf(f, "papel: %s%s\n", asked[8] ? "ANFITRION " : "", join_sent ? "INVITADO" : "");
            if (st) {
                u32 d = layout_shift(st);
                volatile u8 *m = st + 0xe0 - d;
                fprintf(f, "estado WM=%u  variante=%u  mi MAC=%02x:%02x:%02x:%02x:%02x:%02x  sala=%06x\n",
                        le16(st), d, m[0], m[1], m[2], m[3], m[4], m[5], room_id & 0xffffffu);
            }
        }
        fprintf(f, "partida: activa=%u  rondas=%u  pedidos de envio=%u  mensajes enviados=%u recibidos=%u  avisos=%u  cortes ignorados=%u\n",
                mp_on, mp_rounds, mp_reqs, mp_tx_msgs, mp_rx_msgs, mp_cbs, mp_cuts);
        fprintf(f, "ultima partida (%u): papel=%s  rondas=%u  enviados=%u  recibidos=%u  en cola=%u  avisos pisados=%u  avisos de sala=%u\n",
                mp_ses, room_linked ? "INVITADO" : hosting ? "ANFITRION" : "-", ses_rounds, ses_tx, ses_rx, outt - outh, mp_clash, mp_beacons);
        {
            u32 end = nmsg, from = end > NMSG ? end - NMSG : 0;
            for (u32 i = from; i < end; i++) {
                struct mmsg *m = &msgs[i % NMSG];
                fprintf(f, "msg t=%u..%u x%u %s %u:", m->ms, m->last, m->times, m->tag == 8001u ? "envia" : "recibe", m->len);
                for (int j = 0; j < 5; j++) fprintf(f, " %08x", m->w[j]);
                fprintf(f, "\n");
            }
        }
        fprintf(f, "resumen (comando: pedidos/respuestas/ultimo error):");
        for (u32 a = 0; a < 64; a++)
            if (asked[a] || answered[a]) fprintf(f, "  %u:%u/%u/%u", a, asked[a], answered[a], lasterr[a]);
        fprintf(f, "\n");
        if (n >= NEV) {
            u32 total = nlast, from = total > NLAST ? total - NLAST : 0;
            fprintf(f, "--- ultimos eventos (registro principal lleno) ---\n");
            for (u32 i = from; i < total; i++) {
                struct ev *e = &last[i % NLAST];
                fprintf(f, "t=%u %u %u", e->ms, e->arm7, e->word);
                for (int j = 0; j < 6; j++) fprintf(f, " %08x", e->data[j]);
                fprintf(f, "\n");
            }
            fprintf(f, "--- registro principal ---\n");
        }
        u32 rep = 0;
        for (u32 i = 0; i < n; i++) {
            struct ev *e = &evs[i];
            if (i + 2 < n) {               /* agrupa el ciclo repetido pedido+respuesta */
                struct ev *d = &evs[i + 2];
                int eq = d->arm7 == e->arm7 && d->patched == e->patched;
                for (int j = 0; j < 6; j++) if (d->data[j] != e->data[j]) eq = 0;
                if (eq) { rep++; continue; }
            }
            fprintf(f, "%3u t=%u %s", i, e->ms, e->arm7 == 2 ? "datos" : e->arm7 ? "7" : "9");
            if (e->arm7 == 2) fprintf(f, " (%u)", e->word);
            for (int j = 0; j < 6; j++) fprintf(f, " %08x", e->data[j]);
            fprintf(f, "%s\n", e->patched ? "  +mod" : "");
        }
        fprintf(f, "(omitidos por repetidos: %u)\n", rep);
        fclose(f);
    }
}

static const char *libpath;
static int find(struct phdr_info *i, size_t n, void *out)
{
    (void)n;
    if (i->name && strstr(i->name, "libdrastic_compat.so")) { *(u32 *)out = i->addr; libpath = i->name; return 1; }
    return 0;
}

/* partida nueva: la MAC elegida puede haber cambiado */
void wfc_reload_mac(void) { load_mac(); }

static void *worker(void *arg)
{
    const char *status = "no se encontro libdrastic_compat";
    (void)arg;
    /* Se espera sin limite al interruptor "Conexion WFC" (su archivo se puede crear con la app ya abierta)
     * y a que el motor este cargado. */
    int told = 0;
    for (;;) {
        int on = access("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_infra.txt", 0) == 0;
#ifdef WM64
        if (seedless_mp_enabled()) on = 1;          /* Wi-Fi local no necesita el interruptor WFC */
#endif
        if (on && !base) dl_iterate_phdr(find, &base);
        if (on && base) break;
        static u32 last_report;                     /* tambien cada 3 s: la sala puede caer en el menu */
        if (told != 1 + on || now_ms() - last_report >= 3000u) {
            told = 1 + on;
            last_report = now_ms();
            report(on ? "WFC activada, esperando al motor" : "Conexion WFC desactivada (esperando)");
        }
        usleep(on ? 2000 : 500000);
    }
    t0 = now_ms();
    #ifdef WM64
    if (base) { load_mac(); status = install(); }
#else
    if (base) { net_start(libpath); lan_start(); load_mac(); status = install(); }
#endif
    syscall(97, 0L, 0L, 10L);      /* setpriority: este hilo cede el paso a la emulacion */
    u32 wait = 0;
    for (;;) {
        /* cada 3 s hasta ver un cartucho; despues cada 9 s, hasta confirmar la RAM */
        if (rescan) { rescan = 0; wait = 0; }
#ifdef WM64
        /* sin juego abierto no hay nada que buscar: no se recorre la memoria en el menu */
        if (base && !ram && !wait && wm64_game_seen()) wait = find_ram() ? 3 : 1;
#else
        if (base && !ram && !wait) wait = find_ram() ? 3 : 1;
#endif
        report(status);
        usleep(3000000);
        if (wait) wait--;
    }
    return 0;
}

__attribute__((constructor)) static void start(void)
{
    long t;
    pthread_create(&t, 0, worker, 0);
}
