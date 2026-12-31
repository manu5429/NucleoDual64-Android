/* Se activa solo en HeartGold/SoulSilver y solo si existe pokewalker.txt (en DraStic/ o en la carpeta de
 * la app). El numero del archivo son los pasos a sumar; se suman al abrir el juego, una vez por cada vez
 * que se guarda el archivo. GPL-3.0-or-later. */
#include "walker.h"
#include "VirtualPokewalker.h"
#include "PwText.h"
#include <cstdio>
#include <ctime>
#include <cstring>
#include <mutex>
#include <random>
#include <vector>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

#ifndef WALKER_ROOT
#define WALKER_ROOT "/storage/emulated/0"
#endif

namespace {
std::mutex lock_;
pokewalker::VirtualPokewalker *walker;
bool active;
uint32_t last_code;

std::string process_name() {
    char name[128] = {0};
    if (FILE *f = std::fopen("/proc/self/cmdline", "r")) {
        if (!std::fread(name, 1, sizeof name - 1, f)) name[0] = 0;
        std::fclose(f);
    }
    return name;
}

/* Regalos entre las 2 instancias. La 1ra lee la imagen de la 2da (sin escribirla: la tiene abierta otro
 * proceso) y le deja su regalo en un archivo; la 2da lo guarda en su Pokewalker antes de hablar con el juego. */
std::string gift_path;          /* regalo pendiente para esta instancia */
bool second_instance;

void deliver() {
    if (!active || gift_path.empty() || walker->SessionActive()) return;
    FILE *f = std::fopen(gift_path.c_str(), "r");
    if (!f) return;
    unsigned item = 0;
    if (std::fscanf(f, "%u", &item) != 1) item = 0;
    std::fclose(f);
    std::string error;
    if (walker->StoreGift((uint16_t)item, &error)) std::remove(gift_path.c_str());
}

std::string app_dir();

std::string tag(bool species, unsigned id) {
    const char *en = species ? pokewalker::SpeciesName(id) : pokewalker::ItemName(id);
    return std::string(species ? "@s" : "@i") + std::to_string(id) + "{" + en + "}";
}

int radar_slot = -1;            /* minijuego en curso: ya se pagaron los vatios */
unsigned dowsing_item;

/* lo que lleva y los ultimos 7 dias: LLEVAS|pokemon|capturados|objetos|regalos|hoy|d1..d7|total */
std::string carried(const pokewalker::VirtualPokewalker::Snapshot &s) {
    namespace pw = pokewalker;
    const uint8_t *m = walker->Image();
    auto list = [m](unsigned base, int count, int stride, bool species) {
        std::string out;
        for (int i = 0; i < count; i++) {
            const uint16_t id = pw::rd16le(m + base + i * stride);
            if (!id || id == 0xffff) continue;
            out += (out.empty() ? "" : ", ") + tag(species, id);
        }
        return out.empty() ? std::string("-") : out;
    };
    std::string r = "LLEVAS|" + (s.hasPokemon ? tag(true, pw::rd16le(m + pw::ee::RouteInfo)) : std::string("-"))
        + "|" + list(pw::ee::Caught, pw::ee::CaughtCount, 16, true)
        + "|" + list(pw::ee::Dowsed, pw::ee::DowsedCount, 4, false)
        + "|" + list(pw::ee::Gifted, pw::ee::GiftedCount, 4, false)
        + "|" + std::to_string(s.todaySteps);
    for (int i = 0; i < 7; i++) r += "|" + std::to_string(s.history[i]);
    return r + "|" + std::to_string(s.totalSteps);
}

/* un objeto al azar de la ruta de ese Pokewalker; 0 si no esta de paseo */
unsigned route_item(const uint8_t *image) {
    namespace pw = pokewalker;
    if (!(image[pw::ee::Identity1 + pw::id::Flags] & pw::id::FlagHasPokemon)) return 0;
    unsigned items[10], n = 0;
    for (int i = 0; i < 10; i++) {
        const unsigned item = pw::rd16le(image + pw::ee::RouteInfo + pw::route::Items + i * 2);
        if (item && item != 0xffffu) items[n++] = item;
    }
    static std::mt19937 random{std::random_device{}()};
    return n ? items[random() % n] : 0;
}

bool has_gift(const uint8_t *image) { return pokewalker::rd16le(image + pokewalker::ee::Gifted) != 0; }

std::string connect() {
    const std::string other = app_dir() + (second_instance ? "/pokewalker" : "/pokewalker_2");
    std::vector<uint8_t> peer(pokewalker::ee::Size);
    FILE *f = std::fopen((other + ".bin").c_str(), "rb");
    const bool read = f && std::fread(peer.data(), 1, peer.size(), f) == peer.size();
    if (f) std::fclose(f);
    if (!read) return "SIN_OTRO";
    const unsigned mine = route_item(walker->Image()), theirs = route_item(peer.data());
    if (!mine) return "FALTA_MIO";
    if (!theirs) return "FALTA_OTRO";
    struct stat st {};
    const std::string pending = other + "_regalo.txt";
    if (has_gift(walker->Image()) || has_gift(peer.data()) || stat(pending.c_str(), &st) == 0)
        return "YA";
    FILE *out = std::fopen(pending.c_str(), "w");
    if (!out) return "ERROR_REGALO";
    const bool wrote = std::fprintf(out, "%u", mine) > 0;
    if (std::fclose(out) != 0 || !wrote) { std::remove(pending.c_str()); return "ERROR_REGALO"; }
    std::string error;
    if (!walker->StoreGift((uint16_t)theirs, &error)) { std::remove(pending.c_str()); return "ERROR_REGALO"; }
    return "CONECTADOS";
}

/* Pasos escritos (menu o pokewalker.txt): 10000 cada 12 horas desde el primero. El sensor no gasta cupo. */
constexpr unsigned kQuota = 10000;
constexpr long long kWindow = 12 * 60 * 60;

struct Quota { long long since; unsigned used; };

std::string quota_path() {
    return app_dir() + (second_instance ? "/pokewalker_2_cupo.txt" : "/pokewalker_cupo.txt");
}

Quota quota() {
    Quota q{0, 0};
    if (FILE *f = std::fopen(quota_path().c_str(), "r")) {
        if (std::fscanf(f, "%lld %u", &q.since, &q.used) != 2) q = Quota{0, 0};
        std::fclose(f);
    }
    const long long now = std::time(nullptr);
    if (q.since > now) q.since = now;            /* reloj atrasado: no regala cupo */
    if (now - q.since >= kWindow) q = Quota{0, 0};
    if (q.used > kQuota) q.used = kQuota;
    return q;
}

bool save_quota(const Quota &q) {
    FILE *f = std::fopen(quota_path().c_str(), "w");
    if (!f) return false;
    const bool wrote = std::fprintf(f, "%lld %u", q.since, q.used) > 0;
    return std::fclose(f) == 0 && wrote;
}

/* CUPO|disponible|tiempo para renovar */
std::string quota_reply(const char *key) {
    const Quota q = quota();
    const long long left = q.since ? (q.since + kWindow - std::time(nullptr) + 59) / 60 : 0;
    return std::string(key) + "|" + std::to_string(kQuota - q.used) + "|"
        + (q.since ? std::to_string(left / 60) + " h " + std::to_string(left % 60) + " min" : std::string("-"));
}

/* descuenta del cupo antes de sumar: si no se puede anotar, no se suma */
bool spend(unsigned steps) {
    Quota q = quota();
    if (steps > kQuota - q.used) return false;
    if (!q.since) q.since = std::time(nullptr);
    q.used += steps;
    return save_quota(q);
}

void start(uint32_t code) {
    active = false;
    last_code = code;
    const uint32_t kind = code & 0xffffffu;           /* "IPK" HeartGold, "IPG" SoulSilver */
    if (kind != 0x4b5049u && kind != 0x475049u) return;
    std::string name = process_name();
    const size_t colon = name.find(':');
    const bool second = colon != std::string::npos && name.compare(colon, 2, ":b") == 0;
    const std::string pkg = name.empty() ? "com.dsemu.drastic" : name.substr(0, colon);
    const std::string app = std::string(WALKER_ROOT) + "/Android/data/" + pkg + "/files";
    const std::string suffix = second ? "_2" : "";

    std::string control = std::string(WALKER_ROOT) + "/DraStic/pokewalker.txt";
    struct stat st {};
    if (stat(control.c_str(), &st) != 0) {
        control = app + "/pokewalker.txt";
        if (stat(control.c_str(), &st) != 0) return;  /* apagado: todo queda como antes */
    }

    if (!walker) walker = new pokewalker::VirtualPokewalker();
    const std::string log_path = app + "/pokewalker" + suffix + "_log.txt";
    walker->SetLogger([log_path](const std::string &m) {
        /* sin DraStic/wfc_logs.txt no se crea pokewalker_log.txt */
        if (access((std::string(WALKER_ROOT) + "/DraStic/wfc_logs.txt").c_str(), F_OK) != 0) return;
        if (FILE *f = std::fopen(log_path.c_str(), "a")) {
            std::fprintf(f, "%s\n", m.c_str());
            std::fclose(f);
        }
    });
    std::string error;
    if (!walker->IsOpen() && !walker->Open(app + "/pokewalker" + suffix + ".bin", &error)) return;
    walker->SetGame(code);
    walker->OnCartReset();
    active = true;
    second_instance = second;
    gift_path = app + "/pokewalker" + suffix + "_regalo.txt";
    deliver();

    unsigned steps = 0;
    if (FILE *f = std::fopen(control.c_str(), "r")) {
        if (std::fscanf(f, "%u", &steps) != 1) steps = 0;
        std::fclose(f);
    }
    /* marca del archivo ya contado: no hace falta poder escribir en la carpeta del usuario */
    const std::string mark = app + "/pokewalker" + suffix + "_pasos.txt";
    char now[64], before[64] = {0};
    std::snprintf(now, sizeof now, "%lld.%ld %u", (long long)st.st_mtim.tv_sec, (long)st.st_mtim.tv_nsec, steps);
    if (FILE *f = std::fopen(mark.c_str(), "r")) {
        if (!std::fgets(before, sizeof before, f)) before[0] = 0;
        std::fclose(f);
    }
    if (!steps || std::strcmp(now, before) == 0) return;
    /* primero la marca: si no se puede escribir, no se suman (evita contarlos cada vez) */
    FILE *f = std::fopen(mark.c_str(), "w");
    if (!f) return;
    std::fputs(now, f);
    std::fclose(f);
    const unsigned left = kQuota - quota().used;
    if (steps > left) steps = left;
    if (steps && spend(steps)) walker->AddSteps(steps, 0, &error);
}

std::string app_dir() {
    std::string name = process_name();
    const std::string pkg = name.empty() ? "com.dsemu.drastic" : name.substr(0, name.find(':'));
    return std::string(WALKER_ROOT) + "/Android/data/" + pkg + "/files";
}

std::string command(const std::string &cmd) {
    const uint32_t kind = last_code & 0xffffffu;
    if (kind != 0x4b5049u && kind != 0x475049u)
        return "SIN_JUEGO";
    if (cmd == "activar") {
        const std::string path = app_dir() + "/pokewalker.txt";
        FILE *f = std::fopen(path.c_str(), "a");
        if (f) std::fclose(f);
        start(last_code);
        return active ? "ACTIVADO" : "NO_ACTIVADO";
    }
    if (cmd == "desactivar") {
        std::remove((app_dir() + "/pokewalker.txt").c_str());
        std::remove((std::string(WALKER_ROOT) + "/DraStic/pokewalker.txt").c_str());
        active = false;
        return "DESACTIVADO";
    }
    if (!active) return "APAGADO";
    if (walker->SessionActive()) return "OCUPADO";
    deliver();
    if (cmd == "conectar") return connect();
    std::string error, json;
    const auto s = walker->GetSnapshot();
    if (cmd.compare(0, 6, "pasos:") == 0) {
        unsigned n = 0;
        if (std::sscanf(cmd.c_str() + 6, "%u", &n) != 1 || !n || n > 99999u) return "RANGO";
        if (!walker->AddSteps(n, 0, &error)) return "ERROR_PASOS";
        return "SUMADOS|" + std::to_string(n);
    }
    if (cmd == "cupo") return quota_reply("CUPO");
    if (cmd.compare(0, 9, "escritos:") == 0) {
        unsigned n = 0;
        if (std::sscanf(cmd.c_str() + 9, "%u", &n) != 1 || !n || n > kQuota) return "RANGO";
        if (n > kQuota - quota().used) return quota_reply("SIN_CUPO");
        if (!spend(n) || !walker->AddSteps(n, 0, &error)) return "ERROR_PASOS";
        return "SUMADOS|" + std::to_string(n);
    }
    if (cmd == "llevas") return carried(s);
    if (cmd == "ruta") {   /* RUTA|pasos de hoy, y por cada Pokemon: nombre|% por intento|pasos que faltan */
        namespace pw = pokewalker;
        if (!s.hasPokemon) return "SIN_PASEO";
        const uint8_t *ri = walker->Image() + pw::ee::RouteInfo;
        int last = -1;
        for (int i = 0; i < 3; i++) {
            const unsigned sp = pw::rd16le(ri + pw::route::Pokemon + i * 16);
            if (sp != 0 && sp != 0xFFFF) last = i;
        }
        std::string out = "RUTA|" + std::to_string(s.todaySteps);
        double left = 100.0;   /* mismo orden que RadarEncounter: el ultimo se queda con el resto */
        for (int i = 0; i <= last; i++) {
            const unsigned sp = pw::rd16le(ri + pw::route::Pokemon + i * 16);
            if (sp == 0 || sp == 0xFFFF) continue;
            const unsigned need = pw::rd16le(ri + pw::route::PokemonSteps + i * 2);
            const unsigned pct = ri[pw::route::PokemonPercent + i] > 100 ? 100 : ri[pw::route::PokemonPercent + i];
            const unsigned missing = i != last && need > s.todaySteps ? need - s.todaySteps : 0;
            const double chance = i == last ? left : missing ? 0.0 : left * pct / 100.0;
            left -= chance;
            out += "|" + tag(true, sp) + "|" + std::to_string(int(chance + 0.5)) + "|" + std::to_string(missing);
        }
        return out;
    }
    if (cmd == "imagen") {          /* Pokemon de paseo: 64x48, 2 cuadros de 2 bits, que envia el juego */
        if (!s.hasPokemon) return "-";
        std::string hex;
        for (int i = 0; i < 0x600; i++) {
            const unsigned b = walker->Image()[0x933E + i];
            hex += "0123456789abcdef"[b >> 4];
            hex += "0123456789abcdef"[b & 15];
        }
        return hex;
    }
    if (cmd == "radar" || cmd == "zahori") {
        const bool radar = cmd == "radar";
        const unsigned cost = radar ? pokewalker::VirtualPokewalker::RadarCost : pokewalker::VirtualPokewalker::DowsingCost;
        if (!s.hasPokemon) return "SIN_PASEO";
        if (s.watts < cost) return "FALTAN|" + std::to_string(cost) + "|" + std::to_string(s.watts);
        if (radar) {
            int slot = 0;
            if (!walker->RadarEncounter(&slot, &json, &error, true)) return "LLENO";
            radar_slot = slot;
            return "JUEGO|" + tag(true, pokewalker::rd16le(walker->Image() + pokewalker::ee::RouteInfo + pokewalker::route::Pokemon + slot * 16));
        }
        uint16_t item = 0;
        if (!walker->DowsingStart(&item, &json, &error, true)) return "LLENO";
        dowsing_item = item;
        return "JUEGO|" + tag(false, item);
    }
    /* "..._ganar" guarda en un hueco libre; si no hay, responde ELIGE y "..._ganar:N" reemplaza el N */
    if (cmd.compare(0, 11, "radar_ganar") == 0 || cmd.compare(0, 12, "zahori_ganar") == 0) {
        namespace pw = pokewalker;
        const bool radar = cmd[0] == 'r';
        const size_t colon = cmd.find(':');
        const int replace = colon == std::string::npos ? -1 : cmd[colon + 1] - '0';
        if (radar ? radar_slot < 0 : !dowsing_item) return "LLENO";
        const bool ok = radar ? walker->StoreCaught(radar_slot, &error, replace)
                              : walker->StoreDowsed((uint16_t)dowsing_item, &error, replace);
        if (!ok) {
            if (replace >= 0) return "LLENO";
            std::string r = "ELIGE";
            for (int i = 0; i < 3; i++)
                r += "|" + tag(radar, pw::rd16le(walker->Image() + (radar ? pw::ee::Caught + i * 16 : pw::ee::Dowsed + i * 4)));
            return r;
        }
        if (radar) radar_slot = -1; else dowsing_item = 0;
        return "GUARDADO";
    }
    if (cmd == "desvincular" || cmd == "reiniciar") {
        if (!(cmd == "desvincular" ? walker->Unpair(&error) : walker->ResetToFactory(&error))) return "NO_HECHO";
        if (!gift_path.empty()) std::remove(gift_path.c_str());
        radar_slot = -1;
        dowsing_item = 0;
        return "HECHO";
    }
    return "ESTADO|" + std::to_string(s.todaySteps) + "|" + std::to_string(s.totalSteps)
        + "|" + std::to_string(s.watts) + "|" + (s.hasPokemon ? "SI" : "NO");
}
}

extern "C" {
void walker_command(const char *cmd, char *out, size_t size) {
    std::lock_guard<std::mutex> g(lock_);
    std::snprintf(out, size, "%s", command(cmd).c_str());
}
void walker_load(uint32_t code) { std::lock_guard<std::mutex> g(lock_); start(code); }
int walker_active(void) { return active; }
void walker_send(const uint8_t *d, size_t n) { std::lock_guard<std::mutex> g(lock_); if (active) { deliver(); walker->OnGameSend(d, n); } }
int walker_poll(uint8_t *o, size_t max) { std::lock_guard<std::mutex> g(lock_); return active ? walker->OnGamePoll(o, max) : 0; }
void walker_saved(void) { std::lock_guard<std::mutex> g(lock_); if (active) walker->OnGameSave(false); }
}
