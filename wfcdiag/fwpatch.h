/* 32 bits: cambia las 3 conexiones Wi-Fi del firmware que el motor ya tiene cargado en memoria.
 * img = archivo nds_firmware_modified.bin actualizado (256 KB). Devuelve cuantas copias se cambiaron. */
#define FW_SIZE 0x40000u
static u8 fwimg[FW_SIZE], fwbuf[0x10000 + 4];

static int fw_same(u32 at)
{
    static const u32 win[3][2] = { { 0, 0x36 }, { 0x3c, 0x200 }, { 0x3fe00, 0x3fe70 } };
    u8 t[0x200];
    for (int w = 0; w < 3; w++) {
        u32 o = win[w][0], n = win[w][1] - o;
        if (!peek(at + o, t, n)) return 0;
        for (u32 i = 0; i < n; i++) if (t[i] != fwimg[o + i]) return 0;
    }
    return 1;
}

static int fw_patch(void)
{
    u32 key = 0, k = 0, good = 0;
    for (u32 i = 0; i < 0x200; i++) if (fwimg[i] != 0 && fwimg[i] != 0xff) good++;
    for (u32 i = 0x3fe00; i < 0x3fe70; i++) if (fwimg[i] != 0 && fwimg[i] != 0xff) good++;
    for (u32 i = 0; i < 0x200 && !key; i += 4) {
        u32 v = *(const u32 *)(fwimg + i);
        if (v != 0 && v != 0xffffffffu) { key = v; k = i; }
    }
    if (good < 8 || !key) return -1;   /* cabecera sin datos: no se puede identificar con seguridad */
    char line[512];
    void *f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    int done = 0;
    while (done < 8 && fgets(line, sizeof line, f)) {
        char *e;
        u32 a = (u32)strtoul(line, &e, 16);
        if (*e != '-') continue;
        u32 z = (u32)strtoul(e + 1, &e, 16);
        if (e[0] != ' ' || e[1] != 'r' || e[2] != 'w') continue;
        if (strstr(e, "dalvik")) continue;   /* copias de Java: no son el motor */
        if (strstr(e, "/dev/") && !strstr(e, "/dev/ashmem") && !strstr(e, "/dev/zero")) continue;
        for (u32 at = a; at < z && done < 8; at += 0x10000u) {
            u32 n = z - at < 0x10000u ? z - at : 0x10000u;
            if (!peek(at, fwbuf, n)) continue;
            for (u32 i = 0; i + 4 <= n && done < 8; i += 4) {
                if (*(const u32 *)(fwbuf + i) != key || at + i < k) continue;
                u32 s = at + i - k;
                if (s < a || z - s < FW_SIZE || s == (u32)(size_t)fwimg || s - (u32)(size_t)fwbuf < sizeof fwbuf || !fw_same(s)) continue;
                volatile u8 *d = (volatile u8 *)(size_t)s;
                for (u32 j = 0x3fa00; j < 0x3fd00; j++) d[j] = fwimg[j];
                done++;
            }
        }
    }
    fclose(f);
    return done;
}

/* Multiplayer.nativeFwPatch32(byte[] firmware) */
__attribute__((visibility("default")))
int Java_com_dsemu_drastic_Multiplayer_nativeFwPatch32(void **env, void *cls, void *array)
{
    (void)cls;
    typedef void (*region_t)(void *, void *, int, int, void *);
    ((region_t)((void **)*env)[200])(env, array, 0, FW_SIZE, fwimg); /* GetByteArrayRegion */
    return fw_patch();
}
