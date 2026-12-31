// netd: ejecuta InfraStack (la misma pila de red de la version de 64 bits) para el motor de 32 bits.
// El descriptor 0 es un socket SEQPACKET: cada mensaje es una trama Ethernet. 1 byte = reiniciar.
#include "infra_stack.h"
#include <arpa/inet.h>
#include <atomic>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <ifaddrs.h>
#include <string>
#include <netinet/in.h>
#include <poll.h>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>
#include <vector>

// Estado de infra_stack.cpp. La app (otro proceso) avisa si hay trucos y netd le avisa si esta en linea.
extern "C" {
extern int seedless_wfc_online;
extern int seedless_cheats_running;
extern int seedless_wfc_refused;
}

// ---- v10: autoprueba de red del proceso netd (solo diagnostico, no cambia el trafico del juego) ----
namespace {
std::atomic<bool> testing{false};

// Nombre de la interfaz con esa IP: tun* = VPN; rmnet*/ccmni* = datos moviles; wlan* = Wi-Fi.
std::string IfName(const in_addr& ip)
{
    std::string name = "?";
    ifaddrs* list = nullptr;
    if (getifaddrs(&list) != 0) return name;
    for (ifaddrs* i = list; i; i = i->ifa_next)
        if (i->ifa_addr && i->ifa_addr->sa_family == AF_INET
            && reinterpret_cast<sockaddr_in*>(i->ifa_addr)->sin_addr.s_addr == ip.s_addr) name = i->ifa_name;
    freeifaddrs(list);
    return name;
}

// Consulta A de conntest.nintendowifi.net por un socket propio, "conectado" para ver los errores ICMP.
void TestUdpDns(const char* server)
{
    static const unsigned char query[] = "\x12\x34\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00"
        "\x08" "conntest" "\x0c" "nintendowifi" "\x03" "net" "\x00" "\x00\x01\x00\x01";
    const int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) { std::fprintf(stderr, "prueba UDP %s: socket errno=%d %s\n", server, errno, std::strerror(errno)); return; }
    sockaddr_in to{};
    to.sin_family = AF_INET;
    to.sin_port = htons(53);
    inet_pton(AF_INET, server, &to.sin_addr);
    if (connect(fd, reinterpret_cast<sockaddr*>(&to), sizeof to) != 0) {
        std::fprintf(stderr, "prueba UDP %s: connect errno=%d %s\n", server, errno, std::strerror(errno));
        close(fd); return;
    }
    sockaddr_in me{};
    socklen_t len = sizeof me;
    char local[INET_ADDRSTRLEN] = "?";
    if (getsockname(fd, reinterpret_cast<sockaddr*>(&me), &len) == 0) inet_ntop(AF_INET, &me.sin_addr, local, sizeof local);
    if (send(fd, query, sizeof query - 1, 0) < 0) {
        std::fprintf(stderr, "prueba UDP %s: desde %s send errno=%d %s\n", server, local, errno, std::strerror(errno));
        close(fd); return;
    }
    pollfd p{fd, POLLIN, 0};
    if (poll(&p, 1, 4000) <= 0) std::fprintf(stderr, "prueba UDP %s: desde %s (%s) SIN RESPUESTA\n", server, local, IfName(me.sin_addr).c_str());
    else {
        unsigned char r[512];
        const long n = recv(fd, r, sizeof r, 0);
        if (n < 0) std::fprintf(stderr, "prueba UDP %s: desde %s recv errno=%d %s\n", server, local, errno, std::strerror(errno));
        else std::fprintf(stderr, "prueba UDP %s: desde %s (%s) RESPONDE %ld bytes rcode=%d\n", server, local, IfName(me.sin_addr).c_str(), n, n >= 4 ? r[3] & 15 : -1);
    }
    close(fd);
}

void TestTcp(const char* server, int port)
{
    const int fd = socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK, 0);
    if (fd < 0) { std::fprintf(stderr, "prueba TCP %s:%d socket errno=%d\n", server, port, errno); return; }
    sockaddr_in to{};
    to.sin_family = AF_INET;
    to.sin_port = htons(port);
    inet_pton(AF_INET, server, &to.sin_addr);
    int error = connect(fd, reinterpret_cast<sockaddr*>(&to), sizeof to) == 0 ? 0 : errno;
    if (error == EINPROGRESS) {
        pollfd p{fd, POLLOUT, 0};
        socklen_t len = sizeof error;
        if (poll(&p, 1, 4000) <= 0) error = ETIMEDOUT;
        else getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &len);
    }
    std::fprintf(stderr, "prueba TCP %s:%d %s\n", server, port, error ? std::strerror(error) : "CONECTA");
    close(fd);
}

// La misma consulta por TCP (con sus 2 bytes de longitud delante).
void TestTcpDns(const char* server)
{
    static const unsigned char query[] = "\x00\x2b" "\x12\x35\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00"
        "\x08" "conntest" "\x0c" "nintendowifi" "\x03" "net" "\x00" "\x00\x01\x00\x01";
    const int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return;
    timeval wait{4, 0};
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &wait, sizeof wait);
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &wait, sizeof wait);
    sockaddr_in to{};
    to.sin_family = AF_INET;
    to.sin_port = htons(53);
    inet_pton(AF_INET, server, &to.sin_addr);
    unsigned char r[512];
    if (connect(fd, reinterpret_cast<sockaddr*>(&to), sizeof to) != 0)
        std::fprintf(stderr, "prueba DNS-TCP %s: no conecta (%s)\n", server, std::strerror(errno));
    else if (send(fd, query, sizeof query - 1, MSG_NOSIGNAL) < 0)
        std::fprintf(stderr, "prueba DNS-TCP %s: send %s\n", server, std::strerror(errno));
    else {
        const long n = recv(fd, r, sizeof r, 0);
        if (n >= 6) std::fprintf(stderr, "prueba DNS-TCP %s: RESPONDE %ld bytes rcode=%d\n", server, n, r[5] & 15);
        else std::fprintf(stderr, "prueba DNS-TCP %s: SIN RESPUESTA\n", server);
    }
    close(fd);
}

// Pide al DNS de WFC la IP de un nombre y la anota (sirve para saber que responde con VPN).
void TestName(const char* server, const char* name)
{
    unsigned char q[300] = { 0x22, 0x22, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0 };
    size_t n = 12;
    for (const char* a = name; *a;) {
        const char* dot = std::strchr(a, '.');
        const size_t len = dot ? size_t(dot - a) : std::strlen(a);
        q[n++] = static_cast<unsigned char>(len);
        std::memcpy(q + n, a, len); n += len;
        a += len + (dot ? 1 : 0);
    }
    q[n++] = 0; q[n++] = 0; q[n++] = 1; q[n++] = 0; q[n++] = 1;
    const int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return;
    sockaddr_in to{};
    to.sin_family = AF_INET;
    to.sin_port = htons(53);
    inet_pton(AF_INET, server, &to.sin_addr);
    unsigned char r[512];
    long got = -1;
    pollfd p{fd, POLLIN, 0};
    if (connect(fd, reinterpret_cast<sockaddr*>(&to), sizeof to) == 0 && send(fd, q, n, 0) == long(n) && poll(&p, 1, 3000) > 0)
        got = recv(fd, r, sizeof r, 0);
    close(fd);
    // La direccion A son los ultimos 4 bytes cuando la respuesta trae un solo registro.
    if (got >= long(n) + 16 && r[7] >= 1)
        std::fprintf(stderr, "nombre %s = %u.%u.%u.%u (registros=%u)\n", name, r[got - 4], r[got - 3], r[got - 2], r[got - 1], r[7]);
    else std::fprintf(stderr, "nombre %s sin direccion\n", name);
}

// La comprobacion HTTP que hace la DS, directa a la IP (sin DNS).
void TestHttp(const char* server)
{
    static const char req[] = "GET / HTTP/1.0\r\nHost: conntest.nintendowifi.net\r\nConnection: close\r\n\r\n";
    const int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return;
    timeval wait{4, 0};
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &wait, sizeof wait);
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &wait, sizeof wait);
    sockaddr_in to{};
    to.sin_family = AF_INET;
    to.sin_port = htons(80);
    inet_pton(AF_INET, server, &to.sin_addr);
    std::string text;
    if (connect(fd, reinterpret_cast<sockaddr*>(&to), sizeof to) == 0 && send(fd, req, sizeof req - 1, MSG_NOSIGNAL) > 0) {
        char r[512];
        long n;
        while (text.size() < 600 && (n = recv(fd, r, sizeof r, 0)) > 0) text.append(r, size_t(n));
    }
    close(fd);
    for (char& c : text) if (c == '\r' || c == '\n') c = '|';
    std::fprintf(stderr, "prueba HTTP %s: %s\n", server, text.empty() ? "SIN RESPUESTA" : text.substr(0, 400).c_str());
}

void SelfTest(const char* when)
{
    if (testing.exchange(true)) return;
    std::thread([when] {
        std::fprintf(stderr, "autoprueba (%s) uid=%d\n", when, int(getuid()));
        TestUdpDns("1.1.1.1");
        TestUdpDns("8.8.8.8");
        TestUdpDns("178.62.43.212");
        TestUdpDns("167.235.229.36");
        TestTcpDns("1.1.1.1");
        TestTcpDns("8.8.8.8");
        TestTcpDns("178.62.43.212");
        TestTcpDns("167.235.229.36");
        for (const char* name : { "conntest.nintendowifi.net", "nas.nintendowifi.net", "gpcm.gs.nintendowifi.net" })
            TestName("178.62.43.212", name);
        TestHttp("178.62.43.212");
        std::fprintf(stderr, "autoprueba (%s) terminada\n", when);
        testing = false;
    }).detach();
}
}

int main()
{
    std::setvbuf(stderr, nullptr, _IOLBF, 0);
    std::fprintf(stderr, "netd v13 en marcha\n");
    melonDS::InfraStack stack;
    stack.LoadConfig("/storage/emulated/0/Android/data/com.dsemu.drastic/files/wfc_dns.txt");
    unsigned char buf[2048];
    unsigned in = 0, out = 0;
    SelfTest("inicio");
    seedless_cheats_running = 1; // hasta que la app informe: sin ese dato no se sale a internet
    int told = 0;
    for (;;) {
        std::vector<melonDS::InfraStack::Frame> replies;
        pollfd p{0, POLLIN, 0};
        if (poll(&p, 1, 5) > 0) {
            const long n = recv(0, buf, sizeof buf, 0);
            if (n <= 0) return 0;                         // la app se cerro
            if (n == 1) { stack.Reset(); SelfTest("StartDCF"); }
            else if (n == 2 && buf[0] == 'C') {
                seedless_cheats_running = buf[1] != 0;
                if (!seedless_cheats_running) seedless_wfc_refused = 0;
                std::fprintf(stderr, "la app informa: trucos %s\n", buf[1] ? "ACTIVOS" : "desactivados");
            }
            else if (n >= 14) {
                if (++in <= 40) std::fprintf(stderr, "juego -> red %ld bytes tipo=%02X%02X\n", n, buf[12], buf[13]);
                stack.HandleFrame(buf, size_t(n), replies);
            }
        }
        stack.Poll(replies);
        // El aviso sale antes que las respuestas: la app bloquea antes de que el juego reciba nada.
        const int state = (seedless_wfc_online ? 1 : 0) | (seedless_wfc_refused ? 2 : 0);
        if (state != told) {
            const unsigned char msg[2] = { 'S', static_cast<unsigned char>(state) };
            if (send(0, msg, 2, MSG_NOSIGNAL) == 2) told = state;
        }
        for (const auto& f : replies) {
            if (++out <= 40) std::fprintf(stderr, "red -> juego %u bytes\n", unsigned(f.size()));
            send(0, f.data(), f.size(), MSG_NOSIGNAL);
        }
    }
}
