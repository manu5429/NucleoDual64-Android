/* Infrarrojo entre las 2 instancias del mismo telefono o con otro telefono (solo 64 bits).
 * Cartuchos con codigo 'I...' (HeartGold/SoulSilver, Blanco/Negro y 2, Walk with Me). El primer byte de cada
 * seleccion es la orden del chip: 00 = pasar a la memoria de guardado, 01 = leer (longitud y datos),
 * 02 = enviar, 08 = identificacion (AA). Cada envio viaja como un datagrama UDP por 127.0.0.1 y la instancia 1 tambien
 * a otro telefono, pero solo al jugador de su misma sala que se eligio en la app (files/ir_peer.txt); sin eleccion,
 * no habla con ningun telefono. */
#include "ir.h"
#include "pokewalker/walker.h"
#include "../spi/spi.h"
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <net/if.h>
#include <netinet/in.h>
#include <sys/ioctl.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

extern int seedless_mp_peers(uint32_t *ips, int maximum);   /* los demas jugadores de la sala */
int seedless_ir_used;                   /* 1: ya hubo infrarrojo con otro telefono; los trucos dependen del anfitrion */

enum { IR_COMMAND, IR_SAVE, IR_READ, IR_SEND, IR_ID };
#define IR_MAX 255
#define IR_PORT 47611          /* instancia 1; la 2 usa el siguiente */
#define IR_OLD_MS 1000u        /* un aviso mas viejo ya no sirve: como apuntar tarde */

static int phase, sock = -1, self;
static uint8_t tx[IR_MAX], rx[IR_MAX];
static unsigned tx_len, rx_len, rx_pos;
static int save_first, save_wrote;
static in_addr_t peer;                  /* 0 = sin otro telefono */
static uint32_t peer_read;
static int peer_checked;
/* Diagnostico: se ve en Multijugador > Local > Infrarrojo con otro telefono. */
static unsigned n_read, n_sent, n_fail, n_got, n_other, n_old;
static uint32_t diag_time;
static unsigned last_tx, last_rx;       /* tamano del ultimo envio y recibo */
static uint8_t head_tx[4], head_rx[4];  /* sus primeros bytes */
static int last_error;                  /* errno del ultimo envio fallido */
static in_addr_t found_peer;            /* telefono que respondio por el Wi-Fi local */
static uint32_t found_time;
/* Saludos por tipo (0xFC aviso, 0xFA y 0xF8 respuestas; en el aire van XOR 0xAA): hasta donde llega la conexion. */
static unsigned sent_kind[4], got_kind[4], n_late;

static int kind(const uint8_t *d) {
    switch (d[0] ^ 0xaa) {
    case 0xfc: return 0;
    case 0xfa: return 1;
    case 0xf8: return 2;
    default: return 3;
    }
}
#define IR_FOUND_MS 15000u              /* sin noticias: volver a buscar */

static uint32_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint32_t)(t.tv_sec * 1000 + t.tv_nsec / 1000000);
}

static struct sockaddr_in address(int second) {
    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    a.sin_port = htons((uint16_t)(IR_PORT + second));
    return a;
}

/* La 2da instancia corre en el proceso "paquete:b..." (la misma regla que wfcdiag.c). */
static int second_process(void) {
    char name[128] = {0};
    int fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd < 0) return 0;
    if (read(fd, name, sizeof name - 1) < 0) name[0] = 0;
    close(fd);
    const char *colon = strchr(name, ':');
    return colon && colon[1] == 'b';
}

/* IP del otro jugador que la app guarda en files/; 0 si no hay. */
static in_addr_t read_ip(const char *file) {
    char pkg[128] = {0}, path[256], ip[32] = {0};
    int fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd < 0) return 0;
    if (read(fd, pkg, sizeof pkg - 1) < 0) pkg[0] = 0;
    close(fd);
    char *colon = strchr(pkg, ':');
    if (colon) *colon = 0;
    snprintf(path, sizeof path, "/data/user/%u/%s/files/%s", (unsigned)(getuid() / 100000u), pkg, file);
    fd = open(path, O_RDONLY);
    if (fd < 0) return 0;
    ssize_t n = read(fd, ip, sizeof ip - 1);
    close(fd);
    if (n <= 0) return 0;
    ip[strcspn(ip, "\r\n ")] = 0;
    struct in_addr a;
    return inet_pton(AF_INET, ip, &a) == 1 ? a.s_addr : 0;
}

static void diag(int now) {
    if (!now && diag_time && now_ms() - diag_time < 1000u) return;
    diag_time = now_ms();
    char pkg[128] = {0}, path[256];
    int fd = open("/proc/self/cmdline", O_RDONLY);
    if (fd < 0) return;
    if (read(fd, pkg, sizeof pkg - 1) < 0) pkg[0] = 0;
    close(fd);
    char *colon = strchr(pkg, ':');
    if (colon) *colon = 0;
    snprintf(path, sizeof path, "/data/user/%u/%s/files/ir_diag_%d.txt", (unsigned)(getuid() / 100000u), pkg, self + 1);
    char with[INET_ADDRSTRLEN] = "-";          /* la app la usa para mostrar con quien esta conectado */
    if (found_peer && now_ms() - found_time < IR_FOUND_MS) inet_ntop(AF_INET, &found_peer, with, sizeof with);
    FILE *f = fopen(path, "w");
    if (!f) return;
    time_t t = time(0);
    struct tm when;
    localtime_r(&t, &when);
    fprintf(f, "%02d:%02d:%02d socket=%d ip=%d lecturas=%u enviados=%u fallos=%u(e%d) recibidos=%u otra_ip=%u viejos=%u "
               "env=%u:%02x%02x%02x%02x rec=%u:%02x%02x%02x%02x FC=%u/%u FA=%u/%u F8=%u/%u datos=%u/%u tarde=%u con=%s\n",
            when.tm_hour, when.tm_min, when.tm_sec, sock >= 0, peer != 0, n_read, n_sent, n_fail, last_error,
            n_got, n_other, n_old, last_tx, head_tx[0], head_tx[1], head_tx[2], head_tx[3],
            last_rx, head_rx[0], head_rx[1], head_rx[2], head_rx[3],
            sent_kind[0], got_kind[0], sent_kind[1], got_kind[1], sent_kind[2], got_kind[2],
            sent_kind[3], got_kind[3], n_late, with);
    fclose(f);
}

/* 1 si ip es de una red de este telefono. */
static int own_address(int s, in_addr_t ip) {
    struct ifreq list[16];
    struct ifconf conf;
    conf.ifc_len = sizeof list;
    conf.ifc_req = list;
    if (ioctl(s, SIOCGIFCONF, &conf) != 0) return 0;
    for (unsigned i = 0; i < (unsigned)conf.ifc_len / sizeof list[0]; i++) {
        struct sockaddr_in a;
        memcpy(&a, &list[i].ifr_addr, sizeof a);
        if (a.sin_addr.s_addr == ip) return 1;
    }
    return 0;
}

static int listed(const uint32_t *ips, int count, in_addr_t ip) {
    for (int i = 0; i < count; i++)
        if (ips[i] == ip) return 1;
    return 0;
}

/* 1 si ip es el jugador elegido y sigue en la sala. */
static int accepted(in_addr_t ip) {
    uint32_t room[16];
    int count = seedless_mp_peers(room, 16);
    return peer != 0 && ip == peer && listed(room, count, ip);
}

static int ready(void) {
    /* revisar el archivo como mucho una vez por segundo: se puede cambiar con el juego abierto */
    if (!peer_checked || now_ms() - peer_read >= 1000u) {
        if (!peer_checked) self = second_process();
        in_addr_t found = self ? 0 : read_ip("ir_peer.txt");  /* el jugador elegido */
        if (found != peer && sock >= 0) { close(sock); sock = -1; }
        peer = found;
        peer_read = now_ms();
        peer_checked = 1;
    }
    if (sock >= 0) return 1;
    int s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return 0;
    struct sockaddr_in a = address(self);
    if (!self) a.sin_addr.s_addr = htonl(INADDR_ANY);
    int on = 1;
    if (bind(s, (struct sockaddr *)&a, sizeof a) != 0 || fcntl(s, F_SETFL, O_NONBLOCK) != 0
        || setsockopt(s, SOL_SOCKET, SO_TIMESTAMP, &on, sizeof on) != 0) {
        close(s);
        return 0;
    }
    fcntl(s, F_SETFD, FD_CLOEXEC);
    sock = s;
    return 1;
}

/* Milisegundos desde que el datagrama llego a este telefono (no depende del reloj del otro). */
static long age_ms(struct msghdr *m) {
    for (struct cmsghdr *c = CMSG_FIRSTHDR(m); c; c = CMSG_NXTHDR(m, c)) {
        if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_TIMESTAMP) {
            struct timeval got, now;
            memcpy(&got, CMSG_DATA(c), sizeof got);
            gettimeofday(&now, 0);
            return (long)(now.tv_sec - got.tv_sec) * 1000 + (now.tv_usec - got.tv_usec) / 1000;
        }
    }
    return 0;
}

static void receive(void) {
    uint8_t p[IR_MAX + 1];
    rx_len = rx_pos = 0;
    if (walker_active()) {                       /* HeartGold/SoulSilver con Pokewalker virtual */
        int got = walker_poll(rx, sizeof rx);
        rx_len = got > 0 ? (unsigned)got : 0u;
        return;
    }
    n_read++;
    int open_ok = ready();
    diag(0);
    if (!open_ok) return;
    for (;;) {
        struct sockaddr_in from;
        struct iovec io = { p, sizeof p };
        union { struct cmsghdr align; char room[CMSG_SPACE(sizeof(struct timeval))]; } control;
        struct msghdr m;
        memset(&m, 0, sizeof m);
        m.msg_name = &from;
        m.msg_namelen = sizeof from;
        m.msg_iov = &io;
        m.msg_iovlen = 1;
        m.msg_control = control.room;
        m.msg_controllen = sizeof control.room;
        ssize_t n = recvmsg(sock, &m, 0);
        if (n < 0) return;                       /* nada pendiente */
        int local = from.sin_addr.s_addr == htonl(INADDR_LOOPBACK);
        if (!local) {
            if (own_address(sock, from.sin_addr.s_addr)) continue;       /* de este mismo telefono */
            if (self || !accepted(from.sin_addr.s_addr)) { n_other++; continue; }
        }
        if (n == 0 || n > IR_MAX || age_ms(&m) > (long)IR_OLD_MS) {
            n_old++;
            continue;
        }
        n_got++;
        got_kind[kind(p)]++;
        if (!local) { found_peer = from.sin_addr.s_addr; found_time = now_ms(); seedless_ir_used = 1; }
        rx_len = (unsigned)n;
        memcpy(rx, p, rx_len);
        last_rx = rx_len;
        memset(head_rx, 0, sizeof head_rx);
        memcpy(head_rx, p, rx_len < 4 ? rx_len : 4);
        diag(n_got == 1);
        return;
    }
}

/* El infrarrojo no guarda nada: lo que llego del otro telefono antes de que el juego envie ya no es respuesta
 * a este envio. Sin descartarlo, los avisos atrasados por la red se leen en lugar de la contestacion. */
static void drop_late(void) {
    uint8_t p[IR_MAX + 1];
    struct sockaddr_in from;
    for (;;) {
        socklen_t len = sizeof from;
        if (recvfrom(sock, p, sizeof p, MSG_PEEK, (struct sockaddr *)&from, &len) < 0) return;
        if (from.sin_addr.s_addr == htonl(INADDR_LOOPBACK)) return;    /* la otra instancia: como antes */
        ssize_t n = recv(sock, p, sizeof p, 0);
        if (n < 0) return;
        if (!own_address(sock, from.sin_addr.s_addr)) n_late++;
    }
}

static void transmit(void) {
    if (tx_len && walker_active()) { walker_send(tx, tx_len); return; }
    if (!tx_len || !ready()) return;
    if (!self) drop_late();
    struct sockaddr_in to = address(!self);
    sendto(sock, tx, tx_len, 0, (struct sockaddr *)&to, sizeof to);
    if (!self && accepted(peer)) {               /* la instancia 1 del telefono elegido */
        to = address(0);
        to.sin_addr.s_addr = peer;
        if (sendto(sock, tx, tx_len, 0, (struct sockaddr *)&to, sizeof to) < 0) { n_fail++; last_error = errno; }
    }
    n_sent++;
    sent_kind[kind(tx)]++;
    last_tx = tx_len;
    memset(head_tx, 0, sizeof head_tx);
    memcpy(head_tx, tx, tx_len < 4 ? tx_len : 4);
    diag(n_sent == 1);
}

static int has_ir(const cart_t *cart) { return (cart->game_code & 0xffu) == 'I'; }

uint32_t cart_aux_transfer(cart_t *cart, uint32_t value) {
    if (!has_ir(cart)) return spi_memory_transfer_byte(&cart->backup, value);
    value &= 0xffu;
    switch (phase) {
    case IR_COMMAND:
        ready();                                 /* escuchar desde el primer acceso */
        if (value == 0x00) { phase = IR_SAVE; save_first = 1; return 0; }
        if (value == 0x01) { phase = IR_READ; receive(); return 0; }
        if (value == 0x02) { phase = IR_SEND; tx_len = 0; return 0; }
        if (value == 0x08) { phase = IR_ID; return 0; }
        phase = IR_SAVE;                         /* orden desconocida: como antes */
        return spi_memory_transfer_byte(&cart->backup, value);
    case IR_READ:
        if (rx_pos > rx_len) return 0;
        if (rx_pos++ == 0) return rx_len;
        return rx[rx_pos - 2];
    case IR_SEND:
        if (tx_len < IR_MAX) tx[tx_len++] = (uint8_t)value;
        return 0;
    case IR_ID:
        return 0xaa;
    default:
        if (save_first) { save_first = 0; save_wrote = value == 0x02 || value == 0x0a; }   /* orden de escritura */
        return spi_memory_transfer_byte(&cart->backup, value);
    }
}

void cart_aux_release(cart_t *cart) {
    if (has_ir(cart)) {
        if (phase == IR_SEND) transmit();
        phase = IR_COMMAND;
    }
    spi_memory_deselect(&cart->backup);
    if (save_wrote) { save_wrote = 0; walker_saved(); }
}
