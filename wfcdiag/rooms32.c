/* Salas de Wi-Fi local en 32 bits: las mismas funciones de Multiplayer que da drastic_jni.c en 64 bits.
 * La sala en si es core/src/wifi/wifi_session.cpp + LAN.cpp, sin cambios. */
#include <arpa/inet.h>
#include <dlfcn.h>
#include <ifaddrs.h>
#include <jni.h>
#include <net/if.h>
#include <netinet/in.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>
#include "seedlessds/multiplayer.h"

#define MULTI(ret, name) JNIEXPORT ret JNICALL Java_com_dsemu_drastic_Multiplayer_##name
extern void wm64_note(const char *text);
extern void wm64_new_game(void);
extern void wfc_new_game(void);
extern void wfc_reload_mac(void);
extern void wfc_set_mac(const uint8_t *mac);
extern const uint8_t *wfc_current_mac(void);
#define ROOMLOG(...) do { char t_[320]; snprintf(t_, sizeof t_, __VA_ARGS__); wm64_note(t_); } while (0)
static jstring jstr(JNIEnv *env, const char *s) { return (*env)->NewStringUTF(env, s != NULL ? s : ""); }
extern int seedless_cheats_ok;
extern int enet_skip_device_bind, enet_self_link_any;
extern volatile int seedless_mp_connect_cancel, seedless_mp_peer_build, seedless_mp_rejected_build, seedless_mp_rejected_count;
extern int seedless_mp_app_build(void);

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
    make_mac(n, mac);
    /* con 127.0.0.1 tambien se crea la sala por loopback (enlace entre las 2 instancias) */
    if (o != NULL && strcmp(o, "127.0.0.1") == 0) {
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
    ROOMLOG("multiplayer start: %s", g_mp_diag);
    if (o != NULL) (*env)->ReleaseStringUTFChars(env, owner, o);
    if (n != NULL) (*env)->ReleaseStringUTFChars(env, name, n);
    return r;
}

MULTI(void, nativeCancelConnect)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    seedless_mp_connect_cancel = on ? 1 : 0;
    ROOMLOG("MPREASON connect cancel=%d", on ? 1 : 0);
}

MULTI(jint, nativeAppBuild)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_app_build();
}

MULTI(jint, nativePeerBuild)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_peer_build;
}

MULTI(jint, nativeRejectedCount)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    return seedless_mp_rejected_count;
}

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
    enet_self_link_any = on ? 1 : 0;
}

MULTI(void, nativeCheatsOk)(JNIEnv *env, jclass cls, jboolean on)
{
    (void)env; (void)cls;
    seedless_cheats_ok = on ? 1 : 0;
}

MULTI(jboolean, nativeIsSelfLink)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return enet_skip_device_bind ? JNI_TRUE : JNI_FALSE; }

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
    ROOMLOG("MPREASON java: %s", utf != NULL ? utf : "(null)");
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

MULTI(void, nativeSetMac32)(JNIEnv *env, jclass cls, jbyteArray mac)
{
    (void)cls;
    uint8_t m[6];
    if (mac == NULL || (*env)->GetArrayLength(env, mac) != 6) { wfc_set_mac(NULL); return; }
    (*env)->GetByteArrayRegion(env, mac, 0, 6, (jbyte *)m);
    wfc_set_mac(m);
}

MULTI(jstring, nativeConsoleMac)(JNIEnv *env, jclass cls)
{
    (void)cls;
    const uint8_t *m = wfc_current_mac();
    char buf[24];
    if ((m[0] & 1) || !(m[0] | m[1] | m[2] | m[3] | m[4] | m[5])) return NULL;
    snprintf(buf, sizeof buf, "%02X:%02X:%02X:%02X:%02X:%02X", m[0], m[1], m[2], m[3], m[4], m[5]);
    return jstr(env, buf);
}

MULTI(void, nativeGameStarted32)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; wfc_reload_mac(); wfc_new_game(); wm64_new_game(); seedless_mp_game_started(0); }

MULTI(void, nativeGameStopped32)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; seedless_mp_game_stopped(); }

/* sin acceso al contador de cuadros del motor cerrado: 0 = no se muestran FPS */
MULTI(jint, nativeFrames)(JNIEnv *env, jclass cls)
{ (void)env; (void)cls; return 0; }
