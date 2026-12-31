/* Modo local, etapa 1: que la sala de un telefono aparezca en la busqueda del otro.
 * El anfitrion lee los parametros de WM_SetParentParam (7) y, tras WM_StartParent (8), anuncia la sala por
 * UDP broadcast. El que busca recibe el anuncio en la respuesta de WM_StartScan (10).
 * El formato de la ficha (192 bytes) y de la respuesta es el de la version de 64 bits (WMService.cpp).
 * Etapa 2: conexion. Etapa 3 (datos de la partida): mp.h. */
#ifndef LAN_PORT
#define LAN_PORT 17064
#endif
#ifndef LAN_TARGET
#define LAN_TARGET 0xffffffffu       /* 255.255.255.255 (ya en orden de red) */
#endif
#define BSS_LEN 192
#define PKT_LEN (8 + BSS_LEN)

extern int socket(int, int, int);
extern int bind(int, const void *, u32);
extern int setsockopt(int, int, int, const void *, u32);
extern long sendto(int, const void *, size_t, int, const void *, u32);
extern long recvfrom(int, void *, size_t, int, void *, u32 *);

#ifndef LAN_BIND
#define LAN_BIND 0u
#endif
struct sin4 { u16 family, port; u32 addr; u8 zero[8]; };

static u8 my_room[BSS_LEN], far_room[BSS_LEN];
static volatile u32 my_seq, far_seq;          /* impar = se esta escribiendo */
static volatile u32 hosting, far_time, room_id;
static u32 have_room, scan_ch, scan_buf, have_req;
static u8 scan_mac[6];
static u32 lan_tx, lan_tx_fail, lan_rx, lan_shown, lan_scans;
static const char *lan_status = "sin iniciar";

static u32 le16(const volatile u8 *p) { return p[0] | ((u32)p[1] << 8); }
static u32 le32(const volatile u8 *p) { return le16(p) | (le16(p + 2) << 16); }

/* copia estable de una ficha que otro hilo puede estar cambiando */
static int snapshot(u8 *dst, const u8 *src, volatile u32 *seq)
{
    for (int tries = 0; tries < 4; tries++) {
        u32 a = *seq;
        __sync_synchronize();
        for (int i = 0; i < BSS_LEN; i++) dst[i] = ((const volatile u8 *)src)[i];
        __sync_synchronize();
        if (!(a & 1u) && a == *seq) return 1;
    }
    return 0;
}

static void push(struct ev e);

static void write_room(const u8 *bss)
{
    my_seq++;
    __sync_synchronize();
    for (int i = 0; i < BSS_LEN; i++) my_room[i] = bss[i];
    __sync_synchronize();
    my_seq++;
    have_room = 1;
}

/* parametros de la sala (64 bytes, estructura WMParentParam) -> ficha de 192 bytes */
static void build_room(u32 param)
{
    volatile u8 *p = guest(param, 64), *st = guest(status, 0x200);
    have_room = 0;
    if (!p) return;
    u32 len = le16(p + 4);
    if (len > 112u) return;
    volatile u8 *info = len ? guest(le32(p), len) : 0;
    if (len && !info) return;
    u32 legacy = st && layout_shift(st) == 4u;
    u8 b[BSS_LEN];
    for (int i = 0; i < BSS_LEN; i++) b[i] = 0;
    put16(b, BSS_LEN / 2);
    b[4] = 0x02; b[5] = 0x44; b[6] = 0x53;               /* MAC de la sala, unica por proceso */
    b[7] = (u8)room_id; b[8] = (u8)(room_id >> 8); b[9] = (u8)(room_id >> 16);
    put16(b + 10, 32);
    for (int i = 0; i < 6; i++) b[12 + i] = p[8 + i];    /* ggid + tgid */
    put16(b + 0x2c, 2); put16(b + 0x2e, 3); put16(b + 0x30, 3);
    put16(b + 0x32, le16(p + 0x18));                     /* periodo del anuncio */
    put16(b + 0x36, le16(p + 0x32));                     /* canal */
    put16(b + 0x3c, 16 + len);
    u8 *g = b + 0x40;
    put16(g, 1);
    g[2] = legacy ? 0 : 1;
    put32(g + 4, le32(p + 8));                           /* ggid */
    put16(g + 8, le16(p + 0x0c));                        /* tgid */
    g[10] = (u8)len;
    g[11] = (u8)((le16(p + 0x0e) ? 1 : 0) | (le16(p + 0x12) ? 2 : 0) | (le16(p + 0x14) ? 4 : 0)
                 | (legacy && le16(p + 0x16) ? 8 : 0));
    put16(g + 12, le16(p + 0x34));
    put16(g + 14, le16(p + 0x36));
    for (u32 i = 0; i < len; i++) g[16 + i] = info[i];
    write_room(b);
}

/* WM_SetGameInfo (24): el juego cambia los datos de la sala ya abierta */
static void update_room(volatile u8 *rq)
{
    u32 len = le16(rq + 8);
    if (!have_room || len > 112u) return;
    volatile u8 *info = len ? guest(le32(rq + 4), len) : 0;
    if (len && !info) return;
    u8 b[BSS_LEN], *g = b + 0x40;
    for (int i = 0; i < BSS_LEN; i++) b[i] = my_room[i];
    u32 flags = rq[20];
    for (int i = 0; i < 4; i++) g[4 + i] = b[12 + i] = rq[12 + i];
    g[8] = b[16] = rq[16]; g[9] = b[17] = rq[17];
    g[10] = (u8)len;
    g[11] = (u8)(flags & (g[2] ? 7u : 15u));
    for (u32 i = 0; i < 112u; i++) g[16 + i] = i < len ? info[i] : 0;
    put16(b + 0x3c, 16 + len);
    write_room(b);
}

/* ---- etapa 2: conexion (un solo invitado) ----
 * invitado: DSJ1 id(4) mac_sala(6) ggid+tgid(6) ssid(24) mac_propia(6)
 * anfitrion: DSA1 id(4) id_invitado(4) error(2) aid(2) tam_padre(2) tam_hijo(2)
 * invitado: DSL1 id(4) mac_sala(6) */
#define JOIN_LEN 50
#define ACC_LEN 20
static int lan_sock = -1;
static struct sin4 host_addr, guest_addr;
static u8 join_pkt[JOIN_LEN], guest_info[36];            /* ssid(24) + mac(6) + ggid,tgid(6) */
static volatile u32 join_want, join_answered, join_error, join_aid, join_psize, join_csize, room_linked;
static volatile u32 guest_id, guest_new, guest_in, guest_left;
static u32 join_sent, join_recv, join_ok, join_told;

static int same6(const u8 *a, const volatile u8 *b)
{
    for (int i = 0; i < 6; i++) if (a[i] != b[i]) return 0;
    return 1;
}

static void header(u8 *p, char kind)
{
    p[0] = 'D'; p[1] = 'S'; p[2] = (u8)kind; p[3] = '1';
    put32(p + 4, room_id);
}

/* invitado: el juego pide conectarse (12) a la sala que le entregamos */
static void join_request(volatile u8 *rq)
{
    volatile u8 *bss = guest(le32(rq + 4), BSS_LEN), *st = guest(status, 0x200);
    u8 far[BSS_LEN];
    join_want = 0;
    if (!bss || !st || !far_time || !snapshot(far, far_room, &far_seq) || !same6(far + 4, bss + 4)) return;
    u32 d = layout_shift(st);
    header(join_pkt, 'J');
    for (int i = 0; i < 6; i++) {
        join_pkt[8 + i] = far[4 + i];
        join_pkt[14 + i] = bss[0x44 + i];
        join_pkt[44 + i] = st[0xe0 - d + i];
    }
    for (int i = 0; i < 24; i++) join_pkt[20 + i] = rq[8 + i];
    join_answered = 0;
    join_want = 1;
    if (lan_sock >= 0) sendto(lan_sock, join_pkt, JOIN_LEN, 0x4040, &host_addr, sizeof host_addr);
    join_sent++;
}

/* invitado: el motor original da la conexion por fallida; si el anfitrion acepto, se cambia a exito */
static u32 join_reply(u32 addr)
{
    for (int i = 0; i < 60 && !join_answered; i++) usleep(5000);     /* espera maxima 300 ms */
    volatile u8 *r = guest(addr, 32), *st = guest(status, 0x200);
    if (!join_answered || join_error || !r || !st) return 0;
    u32 d = layout_shift(st), aid = join_aid;
    u8 *mac = join_pkt + 8;
    put16(r + 2, 0); put32(r + 4, 0);
    put16(r + 8, 7);                      /* conectado */
    put16(r + 10, aid);
    if (!d) {
        for (int i = 0; i < 6; i++) r[16 + i] = mac[i];
        put16(r + 22, join_psize); put16(r + 24, join_csize);
    }
    put16(st, 8);                         /* estado WM: hijo */
    put16(st + 0xe6 - d, 2);
    put16(st + 0x182 - d, 1);
    put16(st + 0xbc - d, 3);
    put16(st + 0x188 - d, aid);
    put16(st + 0x190 - d, scan_ch);
    for (int i = 0; i < 6; i++) st[0x18a - d + i] = mac[i];
    if (d) {
        put16(st + 0x86, 1);
        put16(st + 0xbe, 1);
        put16(st + 0xb6, le16(join_pkt + 18));
        u32 keys = far_room[0x4b] & 4u;                      /* tamanos que comprueba el juego al enviar */
        put16(st + 0x18e, join_csize + 2u + (keys ? 6u : 0u));
        put16(st + 0x190, join_psize + 4u + (keys ? 42u : 0u));
    }
    room_linked = 1;
    join_want = 0;
    join_ok++;
    return 1;
}

static void join_leave(void)
{
    join_want = 0;
    if (!room_linked) return;
    room_linked = 0;
    u8 p[14];
    header(p, 'L');
    for (int i = 0; i < 6; i++) p[8 + i] = join_pkt[8 + i];
    if (lan_sock >= 0) sendto(lan_sock, p, 14, 0x4040, &host_addr, sizeof host_addr);
}

/* anfitrion: avisa a su juego (respuesta asincrona de StartParent). Solo desde el hilo del ARM7. */
static void host_tick(void *state)
{
    static u32 busy;
    u32 left = guest_left;
    if (busy || (!guest_new && !left)) return;
    volatile u8 *flag = guest(0x027fff96u, 2), *r = guest(wmreply, 48), *st = guest(status, 0x200);
    if (!hosting || !flag || !r || !st || (flag[0] & 1)) return;
    u32 d = layout_shift(st);
    busy = 1;
    for (int i = 0; i < 48; i++) r[i] = 0;
    put16(r, 8);
    put16(r + 8, left ? 9 : 7);           /* 7 = llego un jugador, 9 = se fue */
    for (int i = 0; i < 6; i++) r[10 + i] = guest_info[24 + i];
    put16(r + 16, 1);                     /* numero de jugador */
    if (!left) for (int i = 0; i < 24; i++) r[20 + i] = guest_info[i];
    else if (d) put16(r + 18, 3);
    if (!d) { put16(r + 44, le16(my_room + 0x4c)); put16(r + 46, le16(my_room + 0x4e)); }
    put16(st + 0x182 - d, left ? 0 : 2);  /* mascara de jugadores */
    put16(st + 0xbc - d, left ? 0 : 3);
    for (int i = 0; i < 6; i++) st[0x128 - d + i] = left ? 0 : guest_info[24 + i];
    if (d) put16(st + 0x86, 0);
    flag[0] |= 1;
    if (left) { guest_left = 0; guest_in = 0; guest_id = 0; }
    else { guest_new = 0; guest_in = 1; }
    join_told++;
    orig7(state, 0x188u, (wmreply << 6) | 10u);
    busy = 0;
}

static void send_accept(int s, u32 error)
{
    u8 p[ACC_LEN];
    header(p, 'A');
    put32(p + 8, guest_id);
    put16(p + 12, error);
    put16(p + 14, error ? 0 : 1);
    put16(p + 16, le16(my_room + 0x4c));
    put16(p + 18, le16(my_room + 0x4e));
    sendto(s, p, ACC_LEN, 0x4040, &guest_addr, sizeof guest_addr);
}

/* paquetes de conexion (hilo de red) */
static void join_packet(int s, const u8 *p, long n, const struct sin4 *from)
{
    u32 id = le32(p + 4);
    if (p[2] == 'J' && n == JOIN_LEN && hosting && same6(p + 8, my_room + 4)) {
        u32 error = 0;
        if (!(my_room[0x4b] & 1)) error = 11;                 /* sala cerrada */
        else if (!same6(p + 14, my_room + 0x44)) error = 6;   /* otra partida */
        else if (guest_id && guest_id != id) error = 12;      /* sala llena */
        guest_addr = *from;
        if (error) {
            u32 keep = guest_id;
            guest_id = id; send_accept(s, error); guest_id = keep;
            return;
        }
        join_recv++;
        if (guest_id != id) {
            for (int i = 0; i < 24; i++) guest_info[i] = p[20 + i];
            for (int i = 0; i < 6; i++) guest_info[24 + i] = p[44 + i];
            guest_id = id;
            __sync_synchronize();
            guest_new = 1;
        }
    }
    if (p[2] == 'A' && n == ACC_LEN && join_want && le32(p + 8) == room_id) {
        join_error = le16(p + 12);
        join_aid = le16(p + 14);
        join_psize = le16(p + 16);
        join_csize = le16(p + 18);
        __sync_synchronize();
        join_answered = 1;
    }
    if (p[2] == 'L' && n == 14 && id == guest_id && guest_in) guest_left = 1;
}

#include "mp.h"

/* pedidos del juego (ARM9) */
static void lan_request(volatile u8 *rq, u32 api)
{
    if (api <= 4u || api == 9u || api == 13u) mp_stop();
    if (api == 14u) mp_params(rq);
    if (api <= 4u || api == 9u) { hosting = 0; guest_id = guest_new = guest_in = guest_left = 0; }
    if (api <= 4u || api == 13u) join_leave();
    if (api == 12u) join_request(rq);
    if (api == 7u) { hosting = 0; build_room(le32(rq + 4)); }
    if (api == 24u) update_room(rq);
    if (api == 10u) {
        scan_ch = le16(rq + 2);
        scan_buf = le32(rq + 4);
        for (int i = 0; i < 6; i++) scan_mac[i] = rq[10 + i];
        have_req = 1;
        lan_scans++;
    }
}

/* respuestas del ARM7; devuelve 1 si la modifico */
static u32 lan_reply(u32 addr, u32 word)
{
    u32 api = word & 0xffffu, err = word >> 16;
    if (api == 8u && !err && have_room) hosting = 1;
    if (api == 12u && err && join_want) return join_reply(addr);
    if (api == 14u && err && (room_linked || hosting)) {  /* StartMP que el motor rechaza */
        volatile u8 *m = guest(addr, 32), *st = guest(status, 2);
        if (!m || !st) return 0;
        put16(m + 2, 0); put16(m + 4, 10); put16(st, room_linked ? 10 : 9);
        return 1;
    }
    if (api != 10u || err || !have_req) return 0;
    volatile u8 *r = guest(addr, 0x38 + 128);
    if (!r || le16(r + 8) != 4u) return 0;                /* solo si no encontro nada */
    if (!far_time || now_ms() - far_time > 2000u) return 0;
    u8 b[BSS_LEN];
    if (!snapshot(b, far_room, &far_seq)) return 0;
    if (le16(b + 0x36) != scan_ch) return 0;
    int any = 1, same = 1;
    for (int i = 0; i < 6; i++) {
        u8 want = scan_mac[i];
        if (want != 0xff) any = 0;
        if ((i ? want : (u8)(want & ~1u)) != b[4 + i]) same = 0;
    }
    if (!any && !same) return 0;
    u32 len = le16(b + 0x3c);
    volatile u8 *dst = guest(scan_buf, BSS_LEN);
    if (!dst || len < 16u || len > 128u) return 0;
    for (int i = 0; i < BSS_LEN; i++) dst[i] = b[i];
    put16(r + 8, 5);                                      /* sala encontrada */
    for (int i = 0; i < 6; i++) r[10 + i] = b[4 + i];
    put16(r + 0x10, scan_ch);
    put16(r + 0x12, 3);                                   /* senal */
    put16(r + 0x14, 32);
    for (int i = 0; i < 32; i++) r[0x16 + i] = b[12 + i];
    put16(r + 0x36, len);
    for (u32 i = 0; i < len; i++) r[0x38 + i] = b[0x40 + i];
    lan_shown++;
    return 1;
}


static void *lan_thread(void *arg)
{
    (void)arg;
    int s = socket(2, 2 | 02000000, 0), one = 1;          /* AF_INET, SOCK_DGRAM | SOCK_CLOEXEC */
    if (s < 0) { lan_status = "socket fallo"; return 0; }
    setsockopt(s, 1, 2, &one, sizeof one);                /* SO_REUSEADDR */
    setsockopt(s, 1, 6, &one, sizeof one);                /* SO_BROADCAST */
    struct ts wait = { 0, 250000 };                       /* timeval: 250 ms */
    setsockopt(s, 1, 20, &wait, sizeof wait);             /* SO_RCVTIMEO */
    struct sin4 me = { 2, (u16)__builtin_bswap16(LAN_PORT), LAN_BIND, { 0 } };
    struct sin4 to = { 2, (u16)__builtin_bswap16(LAN_PORT), LAN_TARGET, { 0 } };
    if (bind(s, &me, sizeof me) != 0) { lan_status = "puerto ocupado"; close(s); return 0; }
    lan_status = "activa";
    lan_sock = s;
    u32 last = 0;
    for (;;) {
        static u8 pkt[640];
        static u32 accepted;
        if (hosting && now_ms() - last >= 250u && snapshot(pkt + 8, my_room, &my_seq)) {
            last = now_ms();
            pkt[0] = 'D'; pkt[1] = 'S'; pkt[2] = 'R'; pkt[3] = '1';
            put32(pkt + 4, room_id);
            if (sendto(s, pkt, PKT_LEN, 0x4040, &to, sizeof to) == PKT_LEN) lan_tx++;
            else lan_tx_fail++;
        }
        if (guest_in && now_ms() - accepted >= 200u) { accepted = now_ms(); send_accept(s, 0); }  /* se repite por si se pierde */
        if (join_want && !join_answered) sendto(s, join_pkt, JOIN_LEN, 0x4040, &host_addr, sizeof host_addr);
        struct sin4 from;
        u32 flen = sizeof from;
        long n = recvfrom(s, pkt, sizeof pkt, 0, &from, &flen);
        if (n < 0) { usleep(5000); continue; }
        if (n >= 4 && pkt[0] == 'D' && pkt[1] == 'S' && pkt[3] == '1' && (pkt[2] == 'P' || pkt[2] == 'Q')) {
            mp_packet(pkt, n, &from);
            continue;
        }
        if (n >= 14 && pkt[0] == 'D' && pkt[1] == 'S' && pkt[3] == '1' && pkt[2] != 'R') {
            if (le32(pkt + 4) != room_id) join_packet(s, pkt, n, &from);
            continue;
        }
        if (n != PKT_LEN || pkt[0] != 'D' || pkt[1] != 'S' || pkt[2] != 'R' || pkt[3] != '1') continue;
        if (le32(pkt + 4) == room_id) continue;           /* mi propio anuncio */
        host_addr = from;
        far_seq++;
        __sync_synchronize();
        for (int i = 0; i < BSS_LEN; i++) far_room[i] = pkt[8 + i];
        __sync_synchronize();
        far_seq++;
        far_time = now_ms() | 1u;
        lan_rx++;
    }
    return 0;
}

static void lan_start(void)
{
    struct ts t = { 0, 0 };
    clock_gettime(1, &t);
    room_id = ((u32)t.nsec ^ ((u32)t.sec << 10) ^ ((u32)getpid() << 16)) | 1u;
    long th;
    pthread_create(&th, 0, lan_thread, 0);
}
