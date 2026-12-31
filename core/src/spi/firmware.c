#include <stdint.h>
#include "hires_runtime.h"
#include "blob_symbols.h"
#include <string.h>
#include <stdarg.h>
#include <stddef.h>
#include "spi.h"
#include "firmware.h"
#include "core/nds_state.h"
#include "core_internals.h"
#include "mem_access.h"
#include "core/data_paths.h"
#include "seedlessds/platform.h"

uint32_t firmware_crc16(uint32_t acc, const unsigned char *data,
                            uint32_t count)
{
    if (count == 0)
        return acc;

    const uint32_t c0 = 0x00606080u;
    const uint32_t c1 = 0x00306040u;
    const uint32_t c2 = 0x00186020u;
    const uint32_t c3 = 0x000c6010u;
    const uint32_t c4 = 0x00066008u;
    const uint32_t c5 = 0x00036004u;
    const uint32_t c6 = 0x0001e002u;
    const uint32_t c7 = 0x0000a001u;

    do {
        uint32_t x = (uint32_t)*data;
        data++;
        x ^= acc;

        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c0) : t; }
        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c1) : t; }
        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c2) : t; }
        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c3) : t; }
        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c4) : t; }
        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c5) : t; }
        { uint32_t t = x >> 1; x = (x & 1u) ? (t ^ c6) : t; }
        { uint32_t t = x >> 1; acc = (x & 1u) ? (t ^ c7) : t; }

        count--;
    } while (count != 0);

    return acc;
}

void *firmware_header_build(firmware_header_t *h) {

    static const unsigned char mac_and_channels[8] = { 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0xfe, 0x3f };
    memcpy(h->mac_address, mac_and_channels, 6);
    memcpy(&h->wifi_enabled_channels, mac_and_channels + 6, 2);
    memcpy(h->identifier, "MACP", 4);
    h->console_type = 32;
    h->user_settings_offset = 0x7fc0;
    h->wifi_data_length = 312;
    h->unmapped_4 = 0xffff;
    h->rf_type = 2;
    h->rf_bits_per_entry = 0x18;
    h->rf_entry_count = 12;
    h->unmapped_5 = 1;
    h->wifi_calibration_rest[0x162 - 0x44] = 25;

    memset(h->wifi_calibration_rest + (0x1f0 - 0x44), 0xFF, 16);
    memset(h->wifi_calibration_rest + (0x163 - 0x44), 0xFF, 144);

    static const uint32_t K[8] = {
        0x00606080u, 0x00306040u, 0x00186020u, 0x000C6010u,
        0x00066008u, 0x00036004u, 0x0001E002u, 0x0000A001u,
    };
    const uint8_t *bytes = (const uint8_t *)h;
    uint32_t crc = 0;
    for (uint32_t i = FIRMWARE_WIFI_CALIBRATION_START; i != FIRMWARE_WIFI_CALIBRATION_END; i++) {
        crc ^= bytes[i];
        for (int k = 0; k < 8; k++) {
            uint32_t shifted = crc >> 1;

            crc = (crc & 1u) ? (shifted ^ K[k]) : shifted;
        }
    }
    h->wifi_crc16 = (uint16_t)crc;
    return h;
}

typedef size_t (*fn_wcslen)(const uint32_t *);

static const uint32_t POLY[8] = {
    0x606080u, 0x306040u, 0x186020u, 0xc6010u,
    0x66008u,  0x36004u,  0x1e002u,  0xa001u
};


static void decode_block(firmware_user_settings_t *b, const uint32_t *str, const uint16_t *conv,
                   size_t len, const uint8_t *text)
{
    b->version = 5;
    b->favorite_color = (uint8_t)rd32((const uint8_t *)str + 48);
    b->birthday_month = (uint8_t)(((const uint8_t *)str)[52] + 1);
    b->birthday_day = (uint8_t)rd32((const uint8_t *)str + 56);
    b->unmapped_0 = 0;

    memcpy(b->nickname, conv, sizeof b->nickname);
    b->nickname_length = (uint16_t)len;

    memcpy(b->message, text, 48);
    b->message[24] = 0x65;
    b->message[25] = 0;

    b->message_length = 0x19;
    b->alarm_hour = 0;
    b->alarm_minute = 0;
    b->unmapped_1[0] = 0;
    b->unmapped_1[1] = 0;
    b->alarm_flags = 0;
    b->touch_adc_x1 = 0x0200;
    b->touch_adc_y1 = 0x0200;
    b->touch_screen_x1 = 0x20;
    b->touch_screen_y1 = 0x20;
    b->touch_adc_x2 = 0x0e00;
    b->touch_adc_y2 = 0x0800;
    b->touch_screen_x2 = 0xe0;
    b->touch_screen_y2 = 0x80;
    b->language_flags = (uint16_t)rd32((const uint8_t *)str + 44);
    b->rtc_offset = 0;
    b->unmapped_2 = 0xff;
    b->update_counter = 0;

    const uint8_t *bytes = (const uint8_t *)b;
    uint32_t crc = 0xffffu;
    for (int i = 0; i < 0x70; i++) {
        crc ^= bytes[i];
        for (int k = 0; k < 8; k++) {
            uint32_t d = crc >> 1;
            crc = (crc & 1) ? (d ^ POLY[k]) : d;
        }
    }
    b->crc16 = (uint16_t)crc;

    memset(b->extended, 0, sizeof b->extended);
}

void firmware_user_settings_build(const uint32_t *str, uint8_t *image) {

    fn_wcslen p_wcslen = (fn_wcslen)sym_libc_wcslen;
    size_t len = p_wcslen(str);
    uint32_t n = (uint32_t)len;

    uint16_t conv[40];
    memset(conv, 0, sizeof conv);
    for (uint32_t i = 0; i < n && i < 39; i++)
        conv[i] = (uint16_t)str[i];
    conv[n < 40 ? n : 39] = 0;

    static const uint8_t default_message[48] = {
        0x64, 0x00, 0x65, 0x00, 0x73, 0x00, 0x70, 0x00, 0x65, 0x00, 0x72, 0x00,
        0x61, 0x00, 0x74, 0x00, 0x65, 0x00, 0x20, 0x00, 0x64, 0x00, 0x72, 0x00,
        0x61, 0x00, 0x73, 0x00, 0x74, 0x00, 0x69, 0x00, 0x63, 0x00, 0x20, 0x00,
        0x6d, 0x00, 0x65, 0x00, 0x61, 0x00, 0x73, 0x00, 0x75, 0x00, 0x72, 0x00,
    };
    const uint8_t *text = default_message;

    decode_block((firmware_user_settings_t *)(image + FIRMWARE_USER_SETTINGS_1), str, conv, len, text);
    decode_block((firmware_user_settings_t *)(image + FIRMWARE_USER_SETTINGS_2), str, conv, len, text);
}

int firmware_boot_image_state;

/* Firmware generado con melonDS: trae la conexion Wi-Fi 1 llamada "melonAP" (y las otras vacias). Se renombra a
 * "Drastic" al cargar la imagen, en memoria, y se recalcula el CRC de ese bloque (WFC: 3 bloques de 0x100 bytes
 * en 0x3FA00/0x3FB00/0x3FC00; SSID en +0x40, CRC16 en +0xFE sobre los 0xFE bytes anteriores). Como la imagen
 * se guarda luego en nds_firmware_boot.bin, el nombre queda corregido tambien en esa copia. */
void firmware_rename_foreign_ap(uint8_t *image) {
    static const char from[] = "melonAP";
    static const char to[]   = "Drastic";
    int slot;
    for (slot = 0; slot < 3; slot++) {
        uint8_t *b = image + 0x3FA00u + (uint32_t)slot * 0x100u;
        uint16_t crc;
        int i;
        if (memcmp(b + 0x40, to, 7) == 0 && b[0x47] >= '1' && b[0x47] <= '3') {
            /* version anterior: copia guardada como "Drastic2"/"Drastic3" -> volver a "Drastic" */
            for (i = 8; i < 32; i++) if (b[0x40 + i] != 0) break;
            if (i == 32) {
                b[0x47] = 0;
                crc = (uint16_t)firmware_crc16(0, b, 0xFE);
                b[0xFE] = (uint8_t)crc;
                b[0xFF] = (uint8_t)(crc >> 8);
            }
            continue;
        }
        if (memcmp(b + 0x40, from, 7) != 0) continue;
        for (i = 7; i < 32; i++) if (b[0x40 + i] != 0) break;
        if (i != 32) continue;   /* el nombre sigue despues de "melonAP": no es ese */
        memset(b + 0x40, 0, 32);
        memcpy(b + 0x40, to, 7);
        crc = (uint16_t)firmware_crc16(0, b, 0xFE);
        b[0xFE] = (uint8_t)crc;
        b[0xFF] = (uint8_t)(crc >> 8);
    }
}

/* ---- DNS de WFC preconfigurado, uno por conexion ----
 * system/nds_wfc_dns3.bin (24 bytes exactos) lo crea la app (Multijugador > Conexion WFC > Servidor DNS):
 * 3 bloques de 8 bytes, uno por conexion Wi-Fi del firmware: DNS primario[4] + DNS secundario[4].
 * Un bloque con DNS primario 0.0.0.0 significa "esa conexion no se toca" (el usuario la pone en el juego).
 * Para cada conexion con DNS elegido: IP en +0xC0, puerta +0xC4, DNS1 +0xC8, DNS2 +0xCC, CRC16 en +0xFE
 * (conexiones en 0x3FA00/0x3FB00/0x3FC00). Si esa conexion esta sin configurar (estado 0xFF o sin SSID) se copia
 * antes de la primera configurada (mismo SSID "Drastic"). Sin el archivo no se toca nada. */
#define NAME_WFC_DNS "nds_wfc_dns3.bin"
/* system/nds_wfc_empty.bin (3 bytes, uno por conexion, 1 = dejar esa conexion vacia): la conexion queda solo con el
 * SSID "Drastic" y el resto en blanco (sin clave WEP, IP/puerta/DNS en 0 = automaticos). */
#define NAME_WFC_EMPTY "nds_wfc_empty.bin"

static int wfc_slot_configured(const uint8_t *b) {
    return b[0x40] != 0 && b[0xE7] != 0xFFu;
}

static void wfc_slot_crc(uint8_t *b) {
    uint16_t crc = (uint16_t)firmware_crc16(0, b, 0xFE);
    b[0xFE] = (uint8_t)crc;
    b[0xFF] = (uint8_t)(crc >> 8);
}

/* Deja el bloque de conexion solo con el SSID "Drastic": claves WEP (+0x80..0xBF), IP, puerta, DNS1, DNS2 y
 * prefijo de red (+0xC0..0xD3) en 0, modo WEP (+0xE6) en 0. Se mantiene el estado "configurada" (+0xE7). */
static void wfc_slot_blank(uint8_t *b) {
    memset(b + 0x80, 0, 0x54);
    b[0xE6] = 0;
    memset(b + 0x40, 0, 32);
    memcpy(b + 0x40, "Drastic", 7);
    wfc_slot_crc(b);
}

static void write_system_file(const nds_t *m, const char *name, const void *data, size_t size);

/* Borrado de DNS dentro del juego: la app escribe system/nds_wfc_wipe.bin (8 bytes: valor nuevo en cada pulsacion[4],
 * mascara de conexiones[1] (bit0 = conexion 1, bit1 = 2, bit2 = 3) y 3 bytes de relleno).
 * Si el valor difiere de system/nds_wfc_wipe.done, se ponen en 0.0.0.0 el DNS1 y DNS2 de las conexiones de la mascara,
 * se guarda la imagen ya limpia y se anota el valor como hecho (solo se borra una vez por pulsacion). */
static void wfc_dns_wipe(const nds_t *m, uint8_t *image) {
    uint8_t w[8];
    uint32_t want, done = 0;
    int slot;
    if (files_read_exact_size((unsigned char *)m, "nds_wfc_wipe.bin", w, 8) != 0) return;
    memcpy(&want, w, 4);
    if (files_read_exact_size((unsigned char *)m, "nds_wfc_wipe.done", &done, 4) == 0 && done == want) return;
    for (slot = 0; slot < 3; slot++) {
        uint8_t *b = image + 0x3FA00u + (uint32_t)slot * 0x100u;
        if (!(w[4] & (1u << slot))) continue;
        if (!wfc_slot_configured(b)) continue;
        memset(b + 0xC8, 0, 8);
        wfc_slot_crc(b);
    }
    write_system_file(m, m->config.boot_from_firmware != 0 ? "nds_firmware_boot.bin" : "nds_firmware_modified.bin",
                      image, FIRMWARE_IMAGE_SIZE);
    write_system_file(m, "nds_wfc_wipe.done", &want, 4);
}

static unsigned wfc_dns_slots;

void firmware_wfc_dns_apply(const nds_t *m, uint8_t *image) {
    uint8_t d[24];
    uint8_t em[3] = { 0, 0, 0 };
    uint8_t first[0x100];
    int slot, src = -1;
    wfc_dns_slots = 0;
    wfc_dns_wipe(m, image);
    if (files_read_exact_size((unsigned char *)m, NAME_WFC_DNS, d, 24) != 0) memset(d, 0, sizeof d);
    if (files_read_exact_size((unsigned char *)m, NAME_WFC_EMPTY, em, 3) != 0) memset(em, 0, sizeof em);
    if ((em[0] | em[1] | em[2]) == 0 && (d[0] | d[1] | d[2] | d[3] | d[8] | d[9] | d[10] | d[11] | d[16] | d[17] | d[18] | d[19]) == 0)
        return;
    for (slot = 0; slot < 3 && src < 0; slot++)
        if (wfc_slot_configured(image + 0x3FA00u + (uint32_t)slot * 0x100u)) src = slot;
    if (src >= 0) {
        memcpy(first, image + 0x3FA00u + (uint32_t)src * 0x100u, 0x100);
    } else {
        /* Firmware sin ninguna conexion creada: se arma una basica ("Drastic", IP automatica) para no perder el DNS. */
        memset(first, 0, sizeof first);
        memcpy(first + 0x40, "Drastic", 7);
        /* +0xE7 = 0: conexion normal configurada */
        wfc_slot_crc(first);
    }
    for (slot = 0; slot < 3; slot++) {
        uint8_t *b = image + 0x3FA00u + (uint32_t)slot * 0x100u;
        const uint8_t *e = d + slot * 8;
        if (em[slot] != 0) {
            /* Conexion "Vacio": se crea si no existia y se deja solo con el SSID "Drastic". */
            if (!wfc_slot_configured(b)) memcpy(b, first, 0x100);
            wfc_slot_blank(b);
            continue;
        }
        if ((e[0] | e[1] | e[2] | e[3]) == 0) continue;
        if (!wfc_slot_configured(b)) {
            uint8_t id[14];
            int k, has_id = 0;
            memcpy(id, b + 0xF0, sizeof id);      /* ID de WFC que ya tuviera esa conexion */
            for (k = 0; k < 14; k++) if (id[k] != 0 && id[k] != 0xFFu) has_id = 1;
            memcpy(b, first, 0x100);
            if (src < 0 && has_id) memcpy(b + 0xF0, id, sizeof id);
            /* Mismo SSID que la conexion de origen ("Drastic"): el AP virtual solo se llama asi, y con "Drastic2"
             * o "Drastic3" el juego no lo encuentra (error 51099). */
            if (b[0xE8] != 0) b[0xE8] = 8;
        }
        memcpy(b + 0xC8, e, 4);
        memcpy(b + 0xCC, e + 4, 4);
        wfc_slot_crc(b);
        wfc_dns_slots |= 1u << slot;
    }
}

/* La primera vez que un juego ve un firmware recien creado borra sus conexiones Wi-Fi (estado 0xFF) y se quedaba sin
 * DNS hasta reiniciar. Cuando termina de escribir se vuelve a poner, una sola vez por proceso (asi "Borrar
 * configuracion" dentro del juego no queda anulado cada vez). Se llama una vez por cuadro. */
static unsigned wfc_dns_slots;   /* conexiones con DNS que puso la app (bit0 = conexion 1) */

void firmware_wfc_dns_restore(const nds_t *m, uint8_t *image) {
    static int done;
    int slot;
    if (done || wfc_dns_slots == 0 || m->spi.firmware.save_countdown != 0) return;
    for (slot = 0; slot < 3; slot++) {
        if (!(wfc_dns_slots & (1u << slot))) continue;
        if (image[0x3FA00u + (uint32_t)slot * 0x100u + 0xE7] != 0xFFu) continue;
        done = 1;
        firmware_wfc_dns_apply(m, image);
        return;
    }
}

/* "<dir>/system/<name>" (same layout files_read_exact_size and firmware_build_path use) */
static void firmware_system_path(char *dest, const char *dir, const char *name) {
    size_t i = 0, k = 0;
    while (dir[i] != 0 && i < 1000) { dest[i] = dir[i]; i++; }
    dest[i++] = '/';
    memcpy(dest + i, "system", 6); i += 6;
    dest[i++] = '/';
    while (name[k] != 0 && i < 1100) dest[i++] = name[k++];
    dest[i] = 0;
}

void firmware_mount(spi_t *spi, nds_t *machine) {

    spi->machine = machine;

    char path[0x830];
    if (machine->config.boot_from_firmware != 0) {
        /* real DS menu: its own file, so what the user changes in the firmware stays saved */
        firmware_system_path(path, (const char *)machine->save_dir, DATA_FIRMWARE_BOOT);
    } else {
        firmware_build_path(path, (long)machine, 0, 0, (uint8_t *)((nds_t *)machine)->save_dir, '/', '/');
    }

    /* Primer arranque: si el archivo aun no existe (o esta incompleto), spi_memory_mount llena la imagen de 0xFF y
     * se pierden la cabecera, la MAC y el DNS ya preparados en memoria. Se guarda antes la imagen para que se lea
     * completa. En arranque por firmware no se guarda una imagen en blanco. */
    if (machine->config.boot_from_firmware == 0 || firmware_boot_image_state != 0) {
        static uint8_t probe[FIRMWARE_IMAGE_SIZE];
        const char *name = machine->config.boot_from_firmware != 0 ? DATA_FIRMWARE_BOOT : DATA_FIRMWARE_MODIFIED;
        if (files_read_exact_size((unsigned char *)machine, name, probe, FIRMWARE_IMAGE_SIZE) != 0)
            write_system_file(machine, name, machine->bus.firmware_image, FIRMWARE_IMAGE_SIZE);
    }

    spi_memory_mount(&spi->firmware, 1, machine->bus.firmware_image, FIRMWARE_IMAGE_SIZE, 0, 1, 0);
    spi_memory_set_path(&spi->firmware, path);
}

static int (*core_vsnprintf)(char *, size_t, const char *, va_list);

int firmware_build_path(char *dest, long a, long b, long c, ...) {
    (void)a; (void)b; (void)c;
    if (!core_vsnprintf)
        core_vsnprintf = (int (*)(char *, size_t, const char *, va_list))
                         sym_libc_vsnprintf;

    const char *format = "%s%csystem%cnds_firmware_modified.bin";
    va_list ap;
    va_start(ap, c);
    int r = core_vsnprintf(dest, 2080, format, ap);
    va_end(ap);
    return r;
}

/* ---- firmware boot: DraStic's nickname / birthday / language / color go into the DS firmware ---- */

static uint32_t user_fields_hash(const nds_config_t *c) {
    uint32_t h = 2166136261u;
    uint32_t v[4];
    int i;
    for (i = 0; i < NDS_FIRMWARE_NICKNAME_UNITS && c->nickname[i] != 0; i++) {
        h = (h ^ (c->nickname[i] & 0xffffu)) * 16777619u;
    }
    h = (h ^ 0xffffu) * 16777619u;
    v[0] = c->language; v[1] = c->favorite_color; v[2] = c->birthday_month; v[3] = c->birthday_day;
    for (i = 0; i < 4; i++) h = (h ^ v[i]) * 16777619u;
    h = (h ^ 2u) * 16777619u;   /* formato 2: el mes ya no lleva +1; obliga a reescribir las copias anteriores */
    return h;
}

static void write_system_file(const nds_t *m, const char *name, const void *data, size_t size) {
    char path[0x830];
    void *(*open_fn)(const char *, const char *) = platform_file_open;
    size_t (*wr)(const void *, size_t, size_t, void *) = (size_t (*)(const void *, size_t, size_t, void *))sym_libc_fwrite;
    int (*cl)(void *) = (int (*)(void *))sym_libc_fclose;
    firmware_system_path(path, (const char *)m->save_dir, name);
    void *f = open_fn(path, "wb");
    if (f == 0) return;
    wr(data, size, 1, f);
    cl(f);
}

/* ---- MAC de la consola: la del firmware, o una propia y estable si el firmware trae la de relleno ----
 * WFC (via firmware+0x36), la sala Wi-Fi local y las 2 instancias del telefono se identifican por esta MAC.
 * - firmware real: se conserva su MAC;
 * - MAC de relleno 00:01:02:03:04:05 (firmware inventado), nula o multicast: se usa una generada (prefijo de
 *   Nintendo 00:09:BF, como una DS real) y guardada en system/nds_mac.bin, para que no cambie entre ejecuciones;
 * - MAC del usuario (system/nds_mac_user.bin, boton "MAC aleatoria" de Firmware y BIOS): manda sobre las dos
 *   anteriores, aunque el firmware traiga una MAC real;
 * - segunda instancia (la que la app silencia): el ultimo bit de la MAC se invierte, para que las dos instancias
 *   del mismo telefono nunca compartan MAC aunque usen el mismo firmware y la misma carpeta system. */
#define NAME_STABLE_MAC "nds_mac.bin"
#define NAME_USER_MAC2  "nds_mac_user2.bin"  /* MAC generada propia de la segunda instancia */
#define NAME_FW_MAC2    "nds_mac_fw2.bin"    /* marca: la segunda instancia usa la MAC del firmware */
#define NAME_USER_MAC   "nds_mac_user.bin"   /* la que el usuario genera con el boton "MAC aleatoria" (6 bytes) */
extern int audio_force_mute;   /* la app lo pone en la segunda instancia */

static int mac_is_placeholder(const uint8_t *m) {
    static const uint8_t fake[6] = { 0x00, 0x01, 0x02, 0x03, 0x04, 0x05 };
    static const uint8_t zero[6] = { 0, 0, 0, 0, 0, 0 };
    static const uint8_t ones[6] = { 0xff, 0xff, 0xff, 0xff, 0xff, 0xff };
    return memcmp(m, fake, 6) == 0 || memcmp(m, zero, 6) == 0 || memcmp(m, ones, 6) == 0 || (m[0] & 1u) != 0;
}

/* MAC elegida por el usuario: 6 bytes validos (no nula, no multicast, no de relleno). */
static int load_user_mac(const nds_t *m, uint8_t mac[6]) {
    uint8_t buf[6];
    if (files_read_exact_size((unsigned char *)m, NAME_USER_MAC, buf, 6) != 0) return 0;
    if (mac_is_placeholder(buf)) return 0;
    memcpy(mac, buf, 6);
    return 1;
}

/* Bytes aleatorios del sistema (/dev/urandom). Nada que ver con el dispositivo: no se lee ninguna MAC ni ID.
 * Devuelve 1 si se llenaron los 'n' bytes. */
static int system_random_bytes(uint8_t *out, size_t n) {
    void *(*op)(const char *, const char *) = (void *(*)(const char *, const char *))sym_libc_fopen;
    size_t (*rd)(void *, size_t, size_t, void *) = (size_t (*)(void *, size_t, size_t, void *))sym_libc_fread;
    int (*cl)(void *) = (int (*)(void *))sym_libc_fclose;
    void *f = op("/dev/urandom", "rb");
    size_t got = 0;
    if (f == 0) return 0;
    got = rd(out, 1, n, f);
    cl(f);
    return got == n;
}

static void load_or_make_stable_mac(const nds_t *m, uint8_t mac[6]) {
    uint8_t buf[6];
    uint8_t rnd[3];

    if (files_read_exact_size((unsigned char *)m, NAME_STABLE_MAC, buf, 6) == 0
        && buf[0] == 0x00 && buf[1] == 0x09 && buf[2] == 0xBF) {
        memcpy(mac, buf, 6);
        return;
    }
    if (!system_random_bytes(rnd, 3)) {
        /* respaldo si /dev/urandom no se pudo leer: se mezcla la hora, direcciones (ASLR) y el reloj */
        uint32_t h = 2166136261u;
        uint32_t seed[4];
        int i;
        seed[0] = (uint32_t)recon_clock_time(0);
        seed[1] = (uint32_t)(uintptr_t)&seed;
        seed[2] = (uint32_t)((uintptr_t)m >> 4);
        seed[3] = (uint32_t)((uint64_t)(uintptr_t)&load_or_make_stable_mac >> 3);
        for (i = 0; i < 16; i++) { h ^= ((const uint8_t *)seed)[i]; h *= 16777619u; h ^= h >> 13; }
        rnd[0] = (uint8_t)(h >> 16); rnd[1] = (uint8_t)(h >> 8); rnd[2] = (uint8_t)h;
    }
    mac[0] = 0x00; mac[1] = 0x09; mac[2] = 0xBF;
    mac[3] = rnd[0]; mac[4] = rnd[1]; mac[5] = rnd[2];
    write_system_file(m, NAME_STABLE_MAC, mac, 6);
}

/* Se llama con la imagen ya cargada y antes de wifi_core_prepare_firmware (que recalcula el CRC del bloque Wi-Fi
 * si el Wi-Fi esta activo; aqui se recalcula siempre que la MAC cambie). */
void firmware_stable_mac_apply(const nds_t *m, uint8_t *image) {
    uint8_t mac[6];
    uint8_t before[6];
    uint32_t length, crc16;

    memcpy(before, image + 0x36, 6);
    memcpy(mac, before, 6);
    if (audio_force_mute) {
        /* segunda instancia: tres opciones elegidas en la app (Configurar opciones > MAC):
         *  - nds_mac_user2.bin (6 bytes): MAC generada propia, tal cual;
         *  - nds_mac_fw2.bin (6 bytes, marca): la MAC del firmware (o la estable), sin la MAC del usuario;
         *  - ninguno: la misma que la instancia 1 con el ultimo bit invertido.
         * En todos los casos nunca coincide con la de la instancia 1. */
        uint8_t first[6];
        uint8_t own[6];
        uint8_t flag[6];
        memcpy(first, before, 6);
        if (!load_user_mac(m, first) && mac_is_placeholder(first)) load_or_make_stable_mac(m, first);
        if (files_read_exact_size((unsigned char *)m, NAME_USER_MAC2, own, 6) == 0 && !mac_is_placeholder(own)) {
            memcpy(mac, own, 6);
        } else if (files_read_exact_size((unsigned char *)m, NAME_FW_MAC2, flag, 6) == 0) {
            memcpy(mac, before, 6);
            if (mac_is_placeholder(mac)) load_or_make_stable_mac(m, mac);
        } else {
            memcpy(mac, first, 6);
        }
        if (memcmp(mac, first, 6) == 0) mac[5] ^= 0x01u;
    } else {
        if (!load_user_mac(m, mac) && mac_is_placeholder(mac)) load_or_make_stable_mac(m, mac);
    }
    if (memcmp(mac, before, 6) == 0) return;

    memcpy(image + 0x36, mac, 6);
    if (memcmp(image + 8, "MACP", 4) == 0) {
        length = image[0x2C] | ((uint32_t)image[0x2D] << 8);
        if (length > 0x1D4) length = 0x138;
        crc16 = firmware_crc16(0, image + 0x2C, length) & 0xffffu;
        image[0x2A] = (uint8_t)crc16;
        image[0x2B] = (uint8_t)(crc16 >> 8);
    }
}

/* MAC que la consola tiene ahora (la que viaja en WFC y en la sala local). 0 si no hay consola. */
int firmware_console_mac(const nds_t *m, uint8_t mac[6]) {
    if (m == 0) return 0;
    memcpy(mac, m->bus.firmware_image + 0x36, 6);
    return (mac[0] & 1u) == 0 && !(mac[0] == 0 && mac[1] == 0 && mac[2] == 0 && mac[3] == 0 && mac[4] == 0 && mac[5] == 0);
}

/* Patches nickname, birthday, favorite color and language into both user-settings blocks of the image.
 * Everything else (touch calibration, message, alarm) is left as the firmware has it; the CRC is recomputed. */
static void patch_user_blocks(const nds_config_t *c, uint8_t *image) {
    static const uint32_t poly[8] = {
        0x606080u, 0x306040u, 0x186020u, 0xc6010u, 0x66008u, 0x36004u, 0x1e002u, 0xa001u
    };
    static const uint32_t offs[2] = { FIRMWARE_USER_SETTINGS_1, FIRMWARE_USER_SETTINGS_2 };
    int n = 0, bi, i, k;
    for (i = 0; i < NDS_FIRMWARE_NICKNAME_UNITS && c->nickname[i] != 0; i++) n++;
    for (bi = 0; bi < 2; bi++) {
        firmware_user_settings_t *b = (firmware_user_settings_t *)(image + offs[bi]);
        if (b->version == 0 || b->version == 0xffffu) b->version = 5;
        b->favorite_color = (uint8_t)(c->favorite_color & 0x0f);
        b->birthday_month = (uint8_t)c->birthday_month;   /* la app guarda el mes de 1 a 12, igual que en 32 bits */
        b->birthday_day = (uint8_t)c->birthday_day;
        memset(b->nickname, 0, sizeof b->nickname);
        for (i = 0; i < n; i++) b->nickname[i] = (uint16_t)c->nickname[i];
        b->nickname_length = (uint16_t)n;
        b->language_flags = (uint16_t)((b->language_flags & ~7u) | (c->language & 7u));
        {
            const uint8_t *bytes = (const uint8_t *)b;
            uint32_t crc = 0xffffu;
            for (i = 0; i < 0x70; i++) {
                crc ^= bytes[i];
                for (k = 0; k < 8; k++) {
                    uint32_t d = crc >> 1;
                    crc = (crc & 1u) ? (d ^ poly[k]) : d;
                }
            }
            b->crc16 = (uint16_t)crc;
        }
    }
}

/* 1 when a cartridge can really be booted through the DS firmware: both REAL BIOS files and one firmware image
 * (same lookup order as mirror_memory_subsystem_create) are readable through the reader the core uses at boot.
 * With the HLE replacement BIOS or a blank firmware image the cartridge jumps to an invalid address and the
 * app closes, which is what happened when the data folder was changed by hand and the files did not follow. */
int firmware_boot_files_ok(nds_t *m) {
    static uint8_t scratch[FIRMWARE_IMAGE_SIZE];
    unsigned char *obj = (unsigned char *)m;
    if (files_read_exact_size(obj, DATA_BIOS7_REAL, scratch, 0x4000u) != 0) return 0;
    if (files_read_exact_size(obj, DATA_BIOS9_REAL, scratch, 0x1000u) != 0) return 0;
    if (files_read_exact_size(obj, DATA_FIRMWARE_BOOT, scratch, FIRMWARE_IMAGE_SIZE) == 0) return 1;
    if (files_read_exact_size(obj, "nds_firmware.bin", scratch, FIRMWARE_IMAGE_SIZE) == 0) return 1;
    return files_read_exact_size(obj, DATA_FIRMWARE_MODIFIED, scratch, FIRMWARE_IMAGE_SIZE) == 0;
}

/* Called on every reset of a firmware boot, when DraStic's settings are already in machine->config.
 * - first time (no saved boot copy), or DraStic's values changed: they are written into the firmware;
 * - otherwise the firmware is left alone, so what the user set inside the DS menu is kept. */
void firmware_boot_sync(nds_t *m) {
    uint32_t want, stored = 0;
    int same;
    if (m->config.boot_from_firmware == 0 || firmware_boot_image_state == 0) return;
    want = user_fields_hash(&m->config);
    same = files_read_exact_size((unsigned char *)m, DATA_FIRMWARE_BOOT_SYNC, &stored, 4) == 0 && stored == want;
    if (firmware_boot_image_state == 2 && same) return;

    patch_user_blocks(&m->config, m->bus.firmware_image);
    write_system_file(m, DATA_FIRMWARE_BOOT, m->bus.firmware_image, FIRMWARE_IMAGE_SIZE);
    write_system_file(m, DATA_FIRMWARE_BOOT_SYNC, &want, 4);
    m->spi.firmware.save_countdown = 0;
    firmware_boot_image_state = 2;
}

/* On exit: anything the DS menu changed in the last second is written out. */
void firmware_boot_flush(nds_t *m) {
    if (m->config.boot_from_firmware != 0 && m->spi.firmware.save_countdown != 0) {
        spi_memory_save_file(&m->spi.firmware);
        m->spi.firmware.save_countdown = 0;
    }
}
