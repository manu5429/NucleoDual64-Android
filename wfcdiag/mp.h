/* Modo local, etapa 3: intercambio de datos de la partida (MP), un solo invitado.
 * El motor original no responde a WM_SetMPData, asi que aqui se atiende: el anfitrion abre una ronda (P),
 * el invitado contesta (Q) y cada lado entrega a su juego los avisos de WM_StartMP (14) y de puerto
 * (0x81 enviado, 0x82 recibido). Disposicion de los bufers: la de la version de 64 bits (WMService.cpp).
 * Una ronda se repite hasta que llega la respuesta, asi no se pierden datos.
 * La red solo deja el paquete en un buzon; todo lo demas corre en el hilo de emulacion. */
#define MP_DATA 512
#define MP_HDR 20
#define MP_PKT (MP_HDR + MP_DATA + 4)
#define NOUT 32
#define NCB 24

struct mpop { u32 addr, size, dest, to, port, func, arg, seq; u8 data[MP_DATA]; };
struct mpcb { u32 len, rxaddr, rxlen; u8 d[144]; u8 rx[MP_PKT + 64]; };

static struct mpop outq[NOUT], flight;
static struct mpcb cbq[NCB];
static u32 outh, outt, cbh, cbt, has_flight;
static volatile u32 mp_on;
static u32 mp_rx_addr, mp_rx_size, mp_sel, mp_session, far_session, mp_round, mp_waiting, mp_sent_ms;
static u16 mp_seq[8];
static u8 mp_out[MP_PKT], mp_in[MP_PKT];
static volatile u32 mp_in_len;                 /* buzon: 0 = libre */
static u32 mp_out_len;
static u32 mp_beacons;
static u32 mp_rounds, mp_tx_msgs, mp_rx_msgs, mp_cbs, mp_cuts, mp_reqs;

static int mp_is_host(void) { return hosting && !room_linked; }

/* los ultimos mensajes de la partida; los identicos seguidos (o alternados) solo suman al contador */
#define NMSG 96
struct mmsg { u32 ms, last, tag, len, times, w[5]; };
static u32 t0;                              /* inicio del registro, definido en wfcdiag.c */
static struct mmsg msgs[NMSG];
static u32 nmsg, mp_ses, ses_tx, ses_rx, ses_rounds, mp_pending, mp_clash;

static void mp_note(u32 tag, const u8 *p, u32 len)
{
    u32 w[5] = { 0, 0, 0, 0, 0 }, now = now_ms() - t0;
    for (u32 i = 0; i < 20u && i < len; i++) w[i / 4] |= (u32)p[i] << (8 * (i & 3));
    if (tag == 8001u) ses_tx++; else ses_rx++;
    for (u32 k = 1; k <= 4u && k <= nmsg; k++) {
        struct mmsg *m = &msgs[(nmsg - k) % NMSG];
        if (m->tag != tag || m->len != len) continue;
        u32 i = 0;
        while (i < 5u && m->w[i] == w[i]) i++;
        if (i == 5u) { m->times++; m->last = now; return; }
    }
    struct mmsg *m = &msgs[nmsg % NMSG];
    m->ms = m->last = now; m->tag = tag; m->len = len; m->times = 1;
    for (int i = 0; i < 5; i++) m->w[i] = w[i];
    nmsg++;
}

static struct mpcb *mp_cb(u32 api, u32 err)
{
    if (cbt - cbh >= NCB) return 0;
    struct mpcb *c = &cbq[cbt % NCB];
    for (u32 i = 0; i < sizeof c->d; i++) c->d[i] = 0;
    put16(c->d, api); put16(c->d + 2, err);
    c->len = 4; c->rxlen = 0;
    cbt++;
    return c;
}

/* WM_SetMPData terminado */
static void mp_complete(const struct mpop *o, u32 err)
{
    struct mpcb *c = mp_cb(0x81, err);
    if (!c) return;
    put16(c->d + 8, 20);
    put16(c->d + 10, o->port);
    put16(c->d + 12, o->dest);
    put16(c->d + 14, err ? o->to : 0);                   /* pendientes y enviados: solo los conectados */
    put16(c->d + 16, err ? 0 : o->to);
    put32(c->d + 20, o->addr);
    put16(c->d + 24, o->size);
    put16(c->d + 26, o->seq);
    put32(c->d + 28, o->func);
    put32(c->d + 32, o->arg);
    c->len = 36;
}

static void mp_stop(void)
{
    mp_on = 0;
    outh = outt = 0; cbh = cbt = 0;
    has_flight = mp_waiting = 0;
    mp_in_len = 0;
}

/* WM_StartMP (14): donde quiere el juego recibir */
static void mp_params(volatile u8 *rq)
{
    mp_rx_addr = le32(rq + 4);
    mp_rx_size = le32(rq + 8);
}

/* respuesta correcta de StartMP: se completa el estado que el motor no llena */
static void mp_start(volatile u8 *rq)
{
    volatile u8 *st = guest(status, 0x200);
    if (!st || !(room_linked || hosting) || !guest(mp_rx_addr, mp_rx_size * 2u)) return;
    u32 tx = le32(rq + 12), txsize = le32(rq + 16), d = layout_shift(st);
    mp_stop();
    mp_sel = 0; mp_round = 0; far_session = 0;
    mp_session = (mp_session + 1u) ? mp_session + 1u : 1u;
    for (int i = 0; i < 8; i++) mp_seq[i] = 0;
    put32(st + 0xc, 1);
    put16(st + 0x48 - d, 0);
    put16(st + 0x4a - d, mp_rx_size);
    put32(st + 0x4c - d, mp_rx_addr);
    put32(st + 0x50 - d, mp_rx_addr + mp_rx_size);
    put32(st + 0x54 - d, tx);
    put16(st + 0x58 - d, txsize);
    mp_ses++; ses_tx = ses_rx = ses_rounds = 0; mp_pending = 0;
    mp_on = 1;
}

/* WM_SetMPData (15) y WM_EndMP (16): los atiende este modulo y no llegan al motor */
static u32 mp_request(u32 addr, u32 api)
{
    volatile u8 *rq = guest(addr, 32), *st = guest(status, 0x200);
    if (!mp_on || !rq || !st || (api != 15u && api != 16u)) return 0;
    if (api == 16u) {
        while (outh != outt) mp_complete(&outq[outh++ % NOUT], 15);
        has_flight = mp_waiting = 0;
        mp_cb(16, 0);
        put32(st + 0xc, 0);
        put16(st, mp_is_host() ? 7 : 8);
        mp_on = 0;                              /* los avisos pendientes se siguen entregando */
    } else {
        mp_reqs++;
        struct mpop o;
        o.addr = le32(rq + 4); o.size = le16(rq + 8);
        o.dest = le16(rq + 12); o.port = le16(rq + 16);
        o.func = le32(rq + 24); o.arg = le32(rq + 28); o.seq = 0xffff;
        if (!mp_is_host()) o.dest = 1;
        o.to = !mp_is_host() ? 1u : guest_in ? o.dest & 2u : 0u;
        volatile u8 *d = o.size && o.size <= MP_DATA - 4u ? guest(o.addr, o.size) : 0;
        if (!d || o.port >= 16u) mp_complete(&o, 6);
        else if (!o.to) mp_complete(&o, 0);                /* nadie conectado entre los destinos */
        else if (outt - outh >= NOUT) mp_complete(&o, 10);
        else {
            for (u32 i = 0; i < o.size; i++) o.data[i] = d[i];
            if (o.size & 1u) o.data[o.size] = 0;
            outq[outt++ % NOUT] = o;
        }
    }
    put16(rq, api | 0x8000u);                   /* libera el pedido para el ARM9 */
    return 1;
}

/* pone en mp_out el siguiente mensaje (o ninguno); parent agrega el destino */
static void mp_build(char kind, u32 session, u32 round, int parent)
{
    mp_out[0] = 'D'; mp_out[1] = 'S'; mp_out[2] = (u8)kind; mp_out[3] = '1';
    put32(mp_out + 4, room_id);
    put32(mp_out + 8, session);
    put32(mp_out + 12, round);
    u32 header = 0, n = 0;
    has_flight = 0;
    if (outh != outt) {
        flight = outq[outh++ % NOUT];
        has_flight = 1;
        u32 len = (flight.size + 1u) & ~1u;
        header = (flight.port << 8) | ((len / 2u) & 255u) | (parent ? 0x1000u : 0u);
        for (u32 i = 0; i < len; i++) mp_out[MP_HDR + i] = flight.data[i];
        n = len;
        if (flight.port & 8u) {
            flight.seq = mp_seq[flight.port & 7u];
            mp_seq[flight.port & 7u] = (u16)((flight.seq + 2u) & 0xfffeu);
            put16(mp_out + MP_HDR + n, flight.seq >> 1); n += 2;
        }
        if (parent) { put16(mp_out + MP_HDR + n, flight.to); n += 2; }
        mp_tx_msgs++;
        mp_note(8001, flight.data, flight.size);
    }
    put16(mp_out + 16, parent ? header | 0x8000u : header);
    put16(mp_out + 18, n);
    mp_out_len = MP_HDR + n;
}

/* aviso "puerto recibido" (0x82) para el mensaje que trae el paquete */
static void mp_port(const u8 *p, u32 rxbase, u32 offset, u32 aid, u32 myaid, const u8 *mac)
{
    u32 header = le16(p + 16), n = le16(p + 18);
    if (!n) return;
    u32 port = (header >> 8) & 15u, len = (header & 255u) ? (header & 255u) * 2u : 512u;
    if (len > n) return;
    struct mpcb *c = mp_cb(0x82, 0);
    if (!c) return;
    put16(c->d + 4, 21);
    put16(c->d + 6, port);
    put32(c->d + 8, rxbase);
    put32(c->d + 12, rxbase + offset);
    put16(c->d + 16, len);
    put16(c->d + 18, aid);
    for (int i = 0; i < 6; i++) c->d[20 + i] = mac[i];
    if ((port & 8u) && len + 2u <= n) put16(c->d + 26, le16(p + MP_HDR + len) << 1);
    put16(c->d + 32, myaid);
    c->len = 36;
    mp_rx_msgs++;
    mp_note(8002, p + MP_HDR, len);
}

/* nuevo bufer de recepcion del juego (son dos y se alternan) */
static u32 mp_buffer(void)
{
    volatile u8 *st = guest(status, 0x200);
    mp_sel ^= 1u;
    if (st) put16(st + 0x48 - layout_shift(st), mp_sel);
    return mp_rx_addr + mp_sel * mp_rx_size;
}

/* anfitrion: llego la respuesta del invitado */
static void mp_host_reply(const u8 *p)
{
    volatile u8 *st = guest(status, 0x200);
    u32 n = le16(p + 18), stride = ((le16(my_room + 0x4e) + 15u) & ~1u), extent = 10u + stride;
    if (!st || extent > mp_rx_size || extent > sizeof cbq[0].rx || n + 20u > extent) return;
    u32 base_ = mp_buffer(), first = cbt;
    u8 rx[MP_PKT + 64];
    for (u32 i = 0; i < extent; i++) rx[i] = 0;
    put16(rx + 4, 1); put16(rx + 6, stride); put16(rx + 8, 1);
    put16(rx + 10, n); put16(rx + 12, 0xff14); put16(rx + 14, 1);
    put16(rx + 18, le16(p + 16));
    for (u32 i = 0; i < n; i++) rx[20 + i] = p[MP_HDR + i];
    mp_port(p, base_, 20, 1, 0, guest_info + 24);
    struct mpcb *c = mp_cb(14, 0);
    if (c) { put16(c->d + 4, 11); put32(c->d + 8, base_); c->len = 12; }
    if (cbt != first) {                          /* el bufer se escribe junto con el primer aviso */
        struct mpcb *f = &cbq[first % NCB];
        for (u32 i = 0; i < extent; i++) f->rx[i] = rx[i];
        f->rxaddr = base_; f->rxlen = extent;
    }
    put16(st + 0x86, 2);
    if (has_flight) mp_complete(&flight, 0);
    has_flight = 0;
    mp_rounds++; ses_rounds++;
}

/* invitado: llego una ronda nueva */
static void mp_child_poll(const u8 *p)
{
    volatile u8 *st = guest(status, 0x200);
    u32 n = le16(p + 18), extent = 50u + n, round = le32(p + 12), session = le32(p + 8);
    if (!st || extent > mp_rx_size || extent > sizeof cbq[0].rx) return;
    if (has_flight) mp_complete(&flight, 0);     /* si hay ronda nueva, la anterior llego */
    mp_build('Q', session, round, 0);
    u32 base_ = mp_buffer(), d = layout_shift(st), first = cbt;
    const u8 *mac = join_pkt + 8;
    struct mpcb *c = mp_cb(14, 0);
    if (c) {
        put16(c->d + 4, 12); put32(c->d + 8, base_); c->len = 12;
        struct mpcb *f = &cbq[first % NCB];
        for (u32 i = 0; i < extent; i++) f->rx[i] = 0;
        put16(f->rx + 6, n);
        put16(f->rx + 10, now_ms() * 62u); put16(f->rx + 12, now_ms() * 62u);
        put16(f->rx + 14, 0xff14);
        for (int i = 0; i < 6; i++) { f->rx[24 + i] = st[0xe0 - d + i]; f->rx[30 + i] = mac[i]; }
        put16(f->rx + 42, round << 4);
        put16(f->rx + 44, (join_csize + 32u) * 4u + 102u);
        put16(f->rx + 46, 1u << join_aid);
        put16(f->rx + 48, le16(p + 16));
        for (u32 i = 0; i < n; i++) f->rx[50 + i] = p[MP_HDR + i];
        f->rxaddr = base_; f->rxlen = extent;
    }
    mp_port(p, base_, 50, 0, join_aid, mac);
    c = mp_cb(14, 0);                             /* confirmacion de la respuesta */
    if (c) {
        put16(c->d + 4, 13);
        put16(c->d + 12, now_ms() * 62u); put16(c->d + 14, 0xff14);
        for (int i = 0; i < 6; i++) { c->d[16 + i] = st[0xe0 - d + i]; c->d[22 + i] = mac[i]; }
        put16(c->d + 28, round << 4);
        c->len = 34;
    }
    put16(st + 0x86, 1);
    mp_rounds++; ses_rounds++;
}

static void mp_send(const struct sin4 *to)
{
    if (lan_sock >= 0 && mp_out_len) sendto(lan_sock, mp_out, mp_out_len, 0x4040, to, sizeof *to);
}

/* hilo de red: solo deja el paquete en el buzon */
static void mp_packet(const u8 *p, long n, const struct sin4 *from)
{
    if (n < MP_HDR || n > MP_PKT || mp_in_len || (long)(MP_HDR + le16(p + 18)) != n) return;
    if (p[2] == 'Q' && !(guest_in && le32(p + 4) == guest_id)) return;
    if (p[2] == 'P' && !(room_linked && from->addr == host_addr.addr)) return;
    for (long i = 0; i < n; i++) mp_in[i] = p[i];
    __sync_synchronize();
    mp_in_len = (u32)n;
}

/* entrega al juego el aviso mas antiguo, si ya leyo el anterior */
static void mp_deliver(void *state7)
{
    if (cbh == cbt) return;
    volatile u8 *flag = guest(0x027fff96u, 2), *r = guest(wmreply, 256);
    if (!flag || !r || (flag[0] & 1)) return;
    mp_pending = 0;
    struct mpcb *c = &cbq[cbh % NCB];
    if (c->rxlen) {
        volatile u8 *dst = guest(c->rxaddr, c->rxlen);
        for (u32 i = 0; dst && i < c->rxlen; i++) dst[i] = c->rx[i];
    }
    u32 api = le16(c->d), st_ = le16(c->d + 4);
    u32 indication = api == 14u && st_ >= 11u && st_ <= 13u;
    for (u32 i = 0; i < (indication ? c->len : 256u); i++) {
        if (indication && (i == 6u || i == 7u)) continue;
        r[i] = i < c->len ? c->d[i] : 0;
    }
    cbh++;
    mp_cbs++;
    flag[0] |= 1;
    mp_pending = 1;
    orig7(state7, 0x188u, (wmreply << 6) | 10u);
}

/* Avisos periodicos que da la version de 64 bits mientras hay sala (SDK antiguo): al anfitrion, que su
 * anuncio salio (StartParent, estado 2); al invitado, los datos actuales de la sala (0x80, estado 16). */
static void mp_beacon(void)
{
    static u32 last;
    volatile u8 *st = guest(status, 0x200);
    u32 now = now_ms();
    if (!st || layout_shift(st) != 4u || now - last < 200u || cbt - cbh > 1u) return;
    if (hosting && guest_in) {
        struct mpcb *c = mp_cb(8, 0);
        if (!c) return;
        put16(c->d + 8, 2);
        c->len = 12;
    } else if (room_linked && le16(st + 0xbe)) {
        u8 b[BSS_LEN];
        if (!far_time || now - far_time > 2000u || !snapshot(b, far_room, &far_seq) || !same6(b + 4, join_pkt + 8)) return;
        u32 len = le16(b + 0x3c);
        if (len < 16u || len > 128u || le16(b + 0x48) != le16(join_pkt + 18)) return;
        struct mpcb *c = mp_cb(0x80, 0);
        if (!c) return;
        put16(c->d + 4, 16);
        put16(c->d + 6, le16(b + 0x48));
        put16(c->d + 8, le16(st));
        put16(c->d + 10, len);
        for (u32 i = 0; i < len; i++) c->d[12 + i] = b[0x40 + i];
        c->len = 12u + len;
    } else return;
    last = now;
    mp_beacons++;
}

/* se llama seguido desde el hilo de emulacion */
static void mp_tick(void *state7)
{
    static u32 busy, last_round;
    if (busy || !state7) return;
    busy = 1;
    if (mp_pending) { volatile u8 *flag = guest(0x027fff96u, 2); if (flag && !(flag[0] & 1)) mp_pending = 0; }
    host_tick(state7);                           /* avisos de entrada y salida del invitado */
    if (mp_on && !(room_linked || hosting)) mp_stop();
    if (mp_on && mp_is_host() && !guest_in) {    /* sin invitado no hay rondas */
        if (has_flight) mp_complete(&flight, 0);
        has_flight = mp_waiting = 0;
        mp_in_len = 0;
    }
    if (mp_on) {
        u32 now = now_ms();
        if (mp_in_len) {
            __sync_synchronize();
            u32 session = le32(mp_in + 8), round = le32(mp_in + 12);
            if (mp_in[2] == 'Q' && mp_is_host() && mp_waiting && session == mp_session && round == mp_round) {
                if (cbt - cbh <= NCB - 4u) { mp_waiting = 0; mp_host_reply(mp_in); mp_in_len = 0; }
            } else if (mp_in[2] == 'P' && room_linked) {
                if (session != far_session) { far_session = session; mp_round = 0; has_flight = 0; }
                if (round == mp_round) { mp_send(&host_addr); mp_in_len = 0; }     /* se perdio la respuesta */
                else if (cbt - cbh <= NCB - 4u) {
                    mp_round = round;
                    mp_child_poll(mp_in);
                    mp_send(&host_addr);
                    mp_in_len = 0;
                }
            } else mp_in_len = 0;
        }
        if (mp_is_host() && guest_in) {
            if (!mp_waiting && cbt - cbh <= 1u && now - last_round >= 16u) {
                last_round = now;
                mp_build('P', mp_session, ++mp_round, 1);
                mp_waiting = 1; mp_sent_ms = now;
                mp_send(&guest_addr);
            } else if (mp_waiting && now - mp_sent_ms >= 12u) {
                mp_sent_ms = now;
                mp_send(&guest_addr);
            }
        }
    }
    mp_beacon();
    mp_deliver(state7);
    busy = 0;
}
