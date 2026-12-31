#include <stdint.h>
#include <stddef.h>
#include <setjmp.h>
#include "hires_runtime.h"
#include "blob_symbols.h"
#include "cpu/jit-arm64/jit_hooks.h"
#include "core/data_paths.h"
#include "rtc.h"
#include "core/nds_state.h"
#include "core/nds_start.h"
#include "frontend/script/script_state.h"
#include "wifi/wifi_core.h"

void audio_out_unmute_and_resume(spu_t *spu);
void *nds_clear_state_blocks(unsigned char *obj);
nds_t nds_machine __attribute__((aligned(0x4000)));

/* set from Java (Multiplayer.nativeFirmwareBoot): boot through the DS firmware even though a cartridge is inserted */
int seedless_boot_firmware_with_cart;
/* set when "boot through firmware" was asked for but the files were not readable, so the game started normally */
int seedless_boot_firmware_fellback;
extern int __android_log_print(int, const char *, const char *, ...);
#define CPU(p) ((arm_t *)(p))
#include <string.h>
#include <stdarg.h>
#include "platform/android/audio.h"
#include "frontend/archive/progress.h"
#include "core_internals.h"
#include "mem_access.h"
static int (*core_mprotect)(void *, size_t, int);
static int (*core_setjmp)(void *);

int nds_start_game(nds_start_params_t *params) {
    if (!core_mprotect) {
        core_mprotect = (int (*)(void *, size_t, int))sym_libc_mprotect;
        core_setjmp   = (int (*)(void *))sym_libc__setjmp;
    }
    unsigned char *G = (unsigned char *)&nds_machine;
    platform_audio_t *ctl = PLATFORM_AUDIO;

    if (ctl->machine == 0) {
        ctl->machine = (struct nds *)G;
        if (core_mprotect(G, sizeof nds_machine, 7) != 0)
            return -1;
    }

    const char *fmt = "%s";
    int (*arm)(char *, long, const char *, ...) = str_vsprintf_limit_1024;

    *params->machine_slot = (struct nds *)G;

    arm(((nds_t *)G)->cache_dir, 0, fmt, params->cache_dir);
    arm(((nds_t *)G)->save_dir, 0, fmt, params->save_dir);

    if (params->rom_path != NULL && seedless_boot_firmware_with_cart != 0
        && !firmware_boot_files_ok((nds_t *)G)) {
        /* never boot a cartridge through a missing/blank firmware: it crashes the app. Start normally instead. */
        __android_log_print(5, "cartfw", "firmware boot requested but BIOS/firmware not readable in the data folder: normal boot");
        seedless_boot_firmware_with_cart = 0;
        seedless_boot_firmware_fellback = 1;
    }

    ((nds_t *)G)->bus.address_window = (uint8_t *)(uintptr_t)(uint64_t)-1;
    ((nds_t *)G)->config.boot_from_firmware = params->rom_path == NULL || seedless_boot_firmware_with_cart != 0;
    nds_machine_init(G);

    uint32_t mode = params->texture_format;
    ((nds_t *)G)->runtime.texture_format = (unsigned char)mode;

    uint32_t n = params->benchmark_frames;
    if (n != 0) {
        benchmark_init((unsigned char *)&((nds_t *)G)->benchmark, (nds_t *)G, n, 127, params->benchmark_slot, 1);
        ((nds_t *)G)->config.fast_forward = 1;
        mode = ((nds_t *)G)->runtime.texture_format;
    }
    video_out_gl_set_texture_format(mode);

    if (params->rom_path != NULL) {
        if (cart_open_rom(&nds_machine.cart, (char *)params->rom_path) != 0)
            return -1;
    } else {
        memcpy(nds_machine.rom_name, "firmware", sizeof "firmware");
        memset(&nds_machine.cart.backup, 0, sizeof nds_machine.cart.backup);
        nds_machine.cart.game_code = 0;
    }

    const unsigned char *src = params->config;
    nds_config_t *dst = &((nds_t *)G)->config;
    for (int i = 0; i < 4; i++)
        dst->nickname[i] = ((const uint16_t *)(src + 16))[i];
    for (int i = 0; i < 4; i++)
        dst->nickname[4 + i] = ((const uint16_t *)(src + 24))[i];
    dst->nickname[8] = *(const uint16_t *)(src + 32);
    dst->nickname[9] = *(const uint16_t *)(src + 34);
    for (int i = 0; i < 16; i++) ((unsigned char *)&dst->language)[i] = src[i];

    video_out_gl_init_hook_noop();
    nds_machine_reset(G);
    /* DNS de WFC: se vuelve a aplicar con todo el arranque ya terminado (igual que hace "Reiniciar juego"); en el
     * primer arranque no quedaba puesto. Es idempotente. */
    firmware_wfc_dns_apply((const nds_t *)G, ((nds_t *)G)->bus.firmware_image);

    core_setjmp(((nds_t *)G)->fatal_jump);

    if (ctl->restart_pending == 1) { ctl->restart_pending = 0; return 0; }

    if (params->benchmark_frames != 0) ctl->restart_pending = 1;
    if (((nds_t *)G)->runtime.jit_enabled != 0)
        jit_hook_register_dual_slot(G, ((nds_t *)G)->bus.address_window);
    else
        sched_dispatch_next(G);
    return 0;
}

void nds_machine_init(unsigned char *obj) {

    script_lua_init(obj);
    script_io_init();
    config_unpack_word((unsigned char *)&((nds_t *)obj)->config);

    unsigned char *a = (unsigned char *)&((nds_t *)obj)->arm9;
    unsigned char *b = (unsigned char *)&((nds_t *)obj)->arm7;
    arm_init(a, obj, 1, b);
    arm_init(b, obj, 0, a);

    jit_arena_protect_rwx((unsigned char *)&((nds_t *)obj)->jit_arena);
    input_record_reset_state((unsigned char *)&((nds_t *)obj)->input_record, obj);

    unsigned char *map = (unsigned char *)&((nds_t *)obj)->bus;
    if (mirror_memory_subsystem_create(map, obj) < 0) {
        mirror_fatal_reset_longjmp(obj);
        return;
    }

    gpu2d_worker_init((unsigned char *)&((nds_t *)obj)->gpu, map);
    spu_init_channels_and_noise(&((nds_t *)obj)->spu, obj);
    cart_backup_init_paths(&((nds_t *)obj)->cart, obj);
    firmware_mount(&((nds_t *)obj)->spi, (nds_t *)obj);
    rtc_attach((void **)&((nds_t *)obj)->rtc.machine, obj);
    sched_init(&((nds_t *)obj)->sched, obj);

    ((nds_t *)obj)->runtime.jit_enabled = 1;
    ((nds_t *)obj)->runtime.texture_format = 32;
    ((nds_t *)obj)->benchmark.pass_mask = 0;
    ((nds_t *)obj)->rom_file_name[0] = 0;
    ((nds_t *)obj)->rom_name[0] = 0;
    ((nds_t *)obj)->benchmark.enabled = 0;
    #undef LL
}

void nds_machine_reset(unsigned char *machine) {
    wifi_core_release();

    int (*format)(char *, long, const char *, ...) = str_vsprintf_limit_1024;
    int (*note)(void *, const char *, uint32_t) = mirror_query_unsupported;
    void (*descriptors)(unsigned char *) = arm_reset;
    void *(*reserve)(void *, uint32_t) = jit_cache_lookup_or_compile;

    nds_runtime_t *a = &((nds_t *)machine)->runtime;
    arm_t *arm9 = &((nds_t *)machine)->arm9;
    arm_t *arm7 = &((nds_t *)machine)->arm7;
    nds_config_t *cfg = &((nds_t *)machine)->config;

    char path[0x410];
    format(path, 0, DATA_CONFIG_PER_GAME_FMT,
             ((nds_t *)machine)->rom_name);
    note(machine, DATA_CONFIG_GLOBAL, 0);
    note(machine, path, 1);

    unsigned char *m1 = (unsigned char *)&((nds_t *)machine)->arm9;
    descriptors(m1);
    unsigned char *m2 = (unsigned char *)&((nds_t *)machine)->arm7;
    descriptors(m2);

    nds_clear_state_blocks(m1);
    jit_arena_regions_init((unsigned char *)&((nds_t *)machine)->jit_arena);
    mem_console_reset((uint8_t *)&((nds_t *)machine)->bus);
    bus_map_reset((unsigned char *)&((nds_t *)machine)->gpu);

    cart_t *e = &((nds_t *)machine)->cart;
    cart_backup_reset_zone_defaults(e);
    spi_reset(&((nds_t *)machine)->spi);

    spu_t *f = &((nds_t *)machine)->spu;
    spu_reset_slots_and_load_config(f);
    input_record_load((unsigned char *)&((nds_t *)machine)->input_record);

    {   uint32_t p1 = cfg->run_limit_enabled;
        uint64_t p2;
        __builtin_memcpy(&p2, &cfg->run_limit_ms, 8);
        rtc_reset(&((nds_t *)machine)->rtc, (int)p1, (long)p2);
    }

    sched_deadlines_clear(&((nds_t *)machine)->sched);

    ((nds_t *)machine)->sched.frame = 0;
    ((nds_t *)machine)->sched.cycles = 0;
    ((nds_t *)machine)->sched.scanline = SCHED_SCANLINE_RESET;
    ((nds_t *)machine)->sched.vcount_pending = 0;
    ((nds_t *)machine)->sched.slice_cycles = 0;

    platform_doublebuffer_flip_signal();

    sched_event_insert(machine, NULL);
    sched_scanline_event(machine, NULL);
    if (wifi_core_reset((nds_t *)machine) != 0) {
        mirror_fatal_reset_longjmp(machine);
        return;
    }
    audio_out_unmute_and_resume(f);
    if (e->rom != NULL) {
        cart_boot_from_header(e);
        gamedb_apply_fixes(machine);
    } else {
        e->chip_id = 0xffffffffu;
        e->transfer_mode = 0;
        e->data_word = 0xffffffffu;
        e->write_words_remaining = 0;
        e->backup_write_mode = 0;
        e->backup_write_enabled = 0;
        e->secure_area_pending = 0;
        arm9->pc = 0xffff0000u;
        arm7->pc = 0;
    }

    uint8_t *rest;
    if (a->jit_enabled != 0) {
        uint32_t base = arm9->cp15->exception_vector_base;
        arm9->run_entry = (uint64_t (*)(void *))jit_block_end_switch_processor;
        arm7->run_entry = (uint64_t (*)(void *))jit_block_end_run_scheduler;

        arm9->jit_swi_entry = reserve(m1, base + 8);
        arm9->jit_irq_entry = reserve(m1, base + 0x18);
        arm7->jit_swi_entry = reserve(m2, 8);
        arm7->jit_irq_entry = reserve(m2, 0x18);
        arm9->jit_block = (uint8_t *)reserve(m1, arm9->pc) + 8;
        rest = (uint8_t *)reserve(m2, arm7->pc) + 8;
    } else {
        arm9->jit_block = 0;
        arm9->run_entry = (uint64_t (*)(void *))sched_dispatch_arm7;
        arm7->run_entry = (uint64_t (*)(void *))sched_dispatch_next;
        rest = NULL;
    }
    arm7->jit_block = rest;

    pacer_init(machine);
}

long nds_subsystem_notify_shutdown_pair(unsigned char *obj) {
    void *a = PLATFORM_AUDIO->record_itf;
    if (a == 0)
        return (long)(intptr_t)obj;

    obj[0x40023] = 0;
    obj[0x40025] = 0;

    void **vt_a = *(void ***)a;
    long (*m0)(void *, long) = (long (*)(void *, long))vt_a[0];
    m0(a, 1);

    void *b = PLATFORM_AUDIO->recorder_queue;
    void **vt_b = *(void ***)b;
    long (*m1)(void *) = (long (*)(void *))vt_b[1];
    long r = m1(b);

    PLATFORM_AUDIO->mic_started = 0;
    return r;
}

void nds_subsystem_hook_noop(void) {
}

int nds_frame_limiter_measure_returns_zero(void) {
    return 0;
}





static void *vt_slot(void *vt, unsigned n) {
    return rd_ptr((const uint8_t *)vt + (size_t)n * 8);
}
typedef void  (*fn_this)(void *this_);
typedef void  (*fn_this_i)(void *this_, uint32_t a1);
typedef void *(*fn_memset)(void *, int, size_t);

void nds_subsystem_shutdown_release_objects(void)
{

    if (PLATFORM_AUDIO->active == 0)
        return;

    void *obj_b = PLATFORM_AUDIO->play_itf;
    PLATFORM_AUDIO->active = 0;
    void *vt_b  = rd_ptr(obj_b);
    ((fn_this_i)vt_slot(vt_b, 0))(obj_b, 1);

    void *obj_a = PLATFORM_AUDIO->player_queue;
    void *vt_a  = rd_ptr(obj_a);
    ((fn_this)vt_slot(vt_a, 1))(obj_a);

    ((fn_memset)sym_libc_memset)(PLATFORM_AUDIO->buffers, 0,
                                       sizeof PLATFORM_AUDIO->buffers);

    void *obj_e = PLATFORM_AUDIO->player;
    if (obj_e != NULL) {
        void *vt_e = rd_ptr(obj_e);
        ((fn_this)vt_slot(vt_e, 6))(obj_e);
        PLATFORM_AUDIO->volume_itf = 0;
        PLATFORM_AUDIO->play_itf = 0;
        PLATFORM_AUDIO->player_queue = 0;
        PLATFORM_AUDIO->player = 0;
    }

    void *obj_f = PLATFORM_AUDIO->recorder;
    if (obj_f != NULL) {
        void *obj_g = PLATFORM_AUDIO->record_itf;
        if (obj_g != NULL) {

            void *vt_g = rd_ptr(obj_g);
            ((fn_this_i)vt_slot(vt_g, 0))(obj_g, 1);

            void *obj_h = PLATFORM_AUDIO->recorder_queue;
            void *vt_h  = rd_ptr(obj_h);
            ((fn_this)vt_slot(vt_h, 1))(obj_h);
        }

        void *obj_f2 = PLATFORM_AUDIO->recorder;
        void *vt_f   = rd_ptr(obj_f2);
        ((fn_this)vt_slot(vt_f, 6))(obj_f2);

        PLATFORM_AUDIO->recorder = 0;
        PLATFORM_AUDIO->record_itf = 0;
        PLATFORM_AUDIO->recorder_queue = 0;
    }

    void *obj_i = PLATFORM_AUDIO->output_mix;
    if (obj_i != NULL) {
        void *vt_i = rd_ptr(obj_i);
        ((fn_this)vt_slot(vt_i, 6))(obj_i);
        PLATFORM_AUDIO->output_mix = 0;
    }

    void *obj_j = PLATFORM_AUDIO->engine;
    if (obj_j == NULL)
        return;

    void *vt_j = rd_ptr(obj_j);
    ((fn_this)vt_slot(vt_j, 6))(obj_j);
    PLATFORM_AUDIO->engine = 0;
    PLATFORM_AUDIO->engine_itf = 0;
}

uint64_t nds_subsystem_hook_noop_1(uint64_t x0)
{
    return x0;
}

uint64_t nds_subsystem_hook_noop_2(uint64_t x0)
{
    return x0;
}

uint64_t nds_subsystem_hook_noop_3(uint64_t x0)
{
    return x0;
}

uint64_t nds_subsystem_hook_noop_4(uint64_t x0)
{
    return x0;
}

void audio_out_unmute_and_resume(spu_t *spu) {
    spu->mixer.muted = 0;
    audio_out_restart_playback();
}

static void *slot0(void *obj) {
    void **table = *(void ***)obj;
    return table[0];
}

void audio_out_restart_playback(void) {
    platform_audio_t *G = PLATFORM_AUDIO;

    if (G->active == 0)
        return;


    G->buffer_index = 0;
    G->accumulated = 0;
    G->queued = 0;
    G->mic_total = 0;
    G->mic_slot = 0;
    {
        void *obj = G->play_itf;
        long (*m)(void *, long) = (long (*)(void *, long))slot0(obj);
        m(obj, 3);
    }

    if (G->buffer_count != 0) {
        unsigned char *elem = G->buffers;
        for (uint64_t i = 0;; i++) {
            G->buffer_fill[i] = 0;
            void *obj = G->player_queue;
            uint32_t count = G->buffer_samples;
            long (*m)(void *, void *, uint32_t) =
                (long (*)(void *, void *, uint32_t))slot0(obj);
            m(obj, elem, count << 1);

            uint32_t n = G->buffer_count;
            elem += PLATFORM_AUDIO_BUFFER_BYTES;
            if (i + 1 >= (uint64_t)n) break;
        }
    }

    if (G->mic_started != 0 && G->record_itf != 0) {
        void *dst = G->recorder_queue;
        long (*m)(void *, void *, uint32_t) =
            (long (*)(void *, void *, uint32_t))slot0(dst);
        m(dst, G->mic_buffers[0], PLATFORM_AUDIO_MIC_BUFFER_BYTES);

        dst = G->recorder_queue;
        m = (long (*)(void *, void *, uint32_t))slot0(dst);
        m(dst, G->mic_buffers[1], PLATFORM_AUDIO_MIC_BUFFER_BYTES);

        G->mic_total = 2;
        void *obj = G->record_itf;
        long (*m2)(void *, long) = (long (*)(void *, long))slot0(obj);
        m2(obj, 3);
    }

    {
        void *obj = G->volume_itf;
        uint32_t v = G->volume_millibel;
        long (*m)(void *, uint32_t) = (long (*)(void *, uint32_t))slot0(obj);
        m(obj, v);
    }
    G->closed = 0;
}
static void *(*core_memset)(void *, int, size_t);
static int   (*core_mprotect_13)(void *, size_t, int);

void *nds_clear_state_blocks(unsigned char *obj) {
    if (!core_memset) {
        core_memset   = (void *(*)(void *, int, size_t))sym_libc_memset;
        core_mprotect_13 = (int (*)(void *, size_t, int))sym_libc_mprotect;
    }

    jit_arena_t *A = CPU(obj)->jit_arena;
    unsigned char *B = (unsigned char *)CPU(obj)->bus;
    unsigned char *C = (unsigned char *)((arm_t *)obj)->partner;
    unsigned char *b22 = B + 0xEF1B0;
    unsigned char *b23 = B + 0xAF170;

    core_memset(A->main_ram_blocks, 0, JIT_TABLES_RESET_BYTES);
    core_memset(A->other_blocks, 0, JIT_OTHER_TABLES_RESET_BYTES);

    core_memset(CPU(obj)->itcm_arm_blocks, 0, ARM_ITCM_ARM_BLOCKS * sizeof(uint32_t));
    core_memset(A->itcm_arm_hits, 0, sizeof A->itcm_arm_hits);

    core_memset(CPU(obj)->itcm_thumb_blocks, 0, ARM_ITCM_THUMB_BLOCKS * sizeof(uint32_t));

    core_memset(obj + 0x80, 0, 0x2000);
    core_memset(C   + 0x80, 0, 0x2000);

    core_memset(B + 0xAF070, 0, 256);

    *(uint64_t *)(b23 + 8)  = 0;
    *(uint32_t *)(b23 + 16) = 0;
    core_memset(B + 0xAF184, 0, 44);

    core_memset(B + 0xAF1B0, 0, 0x40000);

    if (*(void **)b22 != 0) {
        core_memset(*(void **)b23, 0, 0x800);
        core_memset(*(void **)b22, 0, 0x200000);
    }

    core_memset(B + 0xEF1B8, 0, 0x800);
    core_memset(B + 0xEF9B8, 0, 0x800);
    core_memset(B + 0xF01B8, 0, 0x1000);
    core_memset(B + 0xF11B8, 0, 0xa400);

    core_mprotect_13(A->code_main_ram, JIT_CODE_MAIN_RAM_SIZE, 7);
    core_mprotect_13(A->code_itcm,     JIT_CODE_ITCM_SIZE, 7);
    core_mprotect_13(A->code_other,    JIT_CODE_OTHER_SIZE, 7);

    core_memset(A->itcm_arm_hits, 0, sizeof A->itcm_arm_hits);
    A->itcm_variant_count = 0;
    return core_memset(A->main_ram_written_words, 0, sizeof A->main_ram_written_words);
}
static int    (*core_fseek)(void *, long, int);
static size_t (*core_fwrite)(const void *, size_t, size_t, void *);
static int    (*core_fflush)(void *);
static int    (*core_fclose)(void *);
static void   (*core_free)(void *);
static int    (*core_close)(int);

int nds_close_files(cart_t *cart) {
    if (!core_fseek) {
        core_fseek  = (int (*)(void *, long, int))            sym_libc_fseek;
        core_fwrite = (size_t (*)(const void *, size_t, size_t, void *)) sym_libc_fwrite;
        core_fflush = (int (*)(void *))                        sym_libc_fflush;
        core_fclose = (int (*)(void *))                        sym_libc_fclose;
        core_free   = (void (*)(void *))                       sym_libc_free;
        core_close  = (int (*)(int))                           sym_libc_close;
    }

    if (cart->backup.save_countdown != 0) {
        spi_memory_save_file(&cart->backup);
    }
    firmware_boot_flush(&nds_machine);

    if (cart->slot2.save_countdown != 0) {
        if (cart->slot2.loaded != 0) {
            if (cart->slot2.save != 0) {
                void *stream = cart->slot2.file;
                if (stream != 0) {
                    core_fseek(stream, 0, 0);
                    core_fwrite(cart->slot2.save, (size_t)cart->slot2.save_size, 1, stream);
                    core_fflush(stream);
                }
            }
        }
    }

    if (cart->backup_data != 0) {
        core_free(cart->backup_data);
        cart->backup_data = 0;
    }

    spi_memory_close_file(&cart->backup);

    if (cart->slot2.file != 0) {
        core_fclose(cart->slot2.file);
        cart->slot2.file = 0;
    }

    archive_rom_reader_destroy((uint8_t *)(cart->rom));
    cart->rom = 0;

    int32_t fd = cart->argv_fd;
    if (fd >= 0) {
        return core_close(fd);
    }
    return fd;
}


void arm_debug_set_mode(unsigned char *obj, uint32_t v) {
    ((arm_debug_t *)obj)->mode_shadow = (unsigned char)v;
    ((arm_debug_t *)obj)->mode = (unsigned char)v;
}

void arm_debug_init(arm_debug_t *debug, arm_t *owner) {
    debug->owner = owner;
    *(uint32_t *)&debug->version = ARM_DEBUG_VERSION;
}

void arm_debug_reset(arm_debug_t *debug) {
    debug->count_b = 0;
    debug->instruction_count = 0;
    debug->count_a = 0;
}

uint64_t nds_hook_noop_identity(uint64_t x0)
{
    return x0;
}
int nds_sprintf_limited(char *dest, size_t size, const char *format, ...) {
    va_list ap;
    va_start(ap, format);
    int r = fortify_vsprintf(dest, size, format, ap);
    va_end(ap);
    return r;
}
unsigned long nds_loading_percent(void) {
    uint64_t den = ((volatile archive_progress_t *)ARCHIVE_PROGRESS)->total;
    if (den == 0) return 0;
    return (unsigned long)((((volatile archive_progress_t *)ARCHIVE_PROGRESS)->done * 100ULL) / den);
}
#define TARGET_OFF 0x974e0u

void nds_vtable_slot_init_single(unsigned char *param_1) {

    uint64_t v = (uint64_t)archive_7z_window_sink_write;
    memcpy(param_1, &v, 8);
}
#undef TARGET_OFF
#undef TARGET_OFF

#define RA_OFF_MACHPTR  0x3f1e0b0UL
#define RA_OFF_ARENA    0xFD4E0UL

void *recon_main_ram(void)
{
    void *machine; memcpy(&machine, &script_state.bus, sizeof machine);
    if (!machine || machine == (void *)-1) return 0;
    void *arena; memcpy(&arena, (uint8_t *)machine + RA_OFF_ARENA, sizeof arena);
    if (!arena || arena == (void *)-1 || (uintptr_t)arena < 0x10000) return 0;
    return arena;
}
#undef RA_OFF_MACHPTR
#undef RA_OFF_ARENA


/* diagnostic (Poke Transfer / Download Play): log writes to the slot-1 registers from both CPUs.
 * Budgets are per 3-second window so a busy boot cannot use up the log before the interesting part. */
extern int __android_log_print(int prio, const char *tag, const char *fmt, ...);
int snprintf(char *, size_t, const char *, ...);
#include <time.h>
int seedless_log_allow(int cat, int per_window)
{
    static long win[16]; static int used[16];
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    long w = (long)(ts.tv_sec / 3);
    if (cat < 0 || cat > 15) return 0;
    if (win[cat] != w) { win[cat] = w; used[cat] = 0; }
    if (used[cat] >= per_window) return 0;
    used[cat]++;
    return 1;
}

void seedless_cartdiag(int cpu, uint32_t reg, uint32_t val, int width)
{
    nds_t *m = &nds_machine;
    if (m->config.boot_from_firmware == 0) return;
    if (cpu == 0 && (reg == 0x204u || reg == 0x205u || reg == 0x180u || reg == 0x181u)) {
        /* who gives the card slot to the ARM7 (EXMEMCNT bit 11) and when, and the IPCSYNC handshake */
        if (!seedless_log_allow(reg >= 0x200u ? 8 : 9, 300)) return;
        __android_log_print(4, "cartfw", "a9 write reg=%03x w%d val=%08x | a9 pc=%08x lr=%08x a7 pc=%08x exmem=%04x",
            (unsigned)reg, width, (unsigned)val, (unsigned)m->arm9.pc, (unsigned)m->arm9.r[14], (unsigned)m->arm7.pc,
            (unsigned)((io_mirror_t *)m->arm9.io_mirror)->exmemcnt);
        return;
    }
    if (reg < 0x1a0u || reg > 0x1a7u) return;
    if (reg == 0x1a2u || reg == 0x1a3u) { if (width != 8) return; }     /* the 16-bit write is split in two 8-bit ones */
    int cat = (reg == 0x1a2u || reg == 0x1a3u) ? 1 : (reg >= 0x1a4u) ? 2 : 3;
    if (!seedless_log_allow(cat, 60)) return;
    __android_log_print(4, "cartfw",
        "cartdiag %s w%d reg=%03x val=%08x | a9 pc=%08x a7 pc=%08x exmem=%04x aux=%04x romctrl=%08x",
        cpu ? "a7" : "a9", width, (unsigned)reg, (unsigned)val,
        (unsigned)m->arm9.pc, (unsigned)m->arm7.pc,
        (unsigned)((io_mirror_t *)m->arm9.io_mirror)->exmemcnt,
        (unsigned)((io_mirror_t *)m->arm9.io_mirror)->cart.auxspicnt,
        (unsigned)((io_mirror_t *)m->arm9.io_mirror)->cart.romctrl);
}


/* diagnostic: validate the Gen IV (DP/Pt/HGSS) save blocks of the save image the core is serving.
 * Each block ends with a 20-byte footer: [counter u32][size u32][magic 0x20060623 u32][type u16][crc16 u16],
 * preceded by 4 more footer bytes; the CRC16-CCITT covers everything from the block start up to the footer. */
static uint16_t seedless_crc16(const uint8_t *d, uint32_t n)
{
    uint16_t crc = 0xffff;
    for (uint32_t i = 0; i < n; i++) {
        crc ^= (uint16_t)(d[i] << 8);
        for (int k = 0; k < 8; k++) crc = (crc & 0x8000) ? (uint16_t)((crc << 1) ^ 0x1021) : (uint16_t)(crc << 1);
    }
    return crc;
}

void seedless_check_gen4_save(const uint8_t *data, uint32_t size, const char *path)
{
    if (data == NULL || size < 0x1000) return;
    __android_log_print(4, "cartfw", "savecheck: path=%s size=%u", path ? path : "?", (unsigned)size);
    int found = 0;
    for (uint32_t h = 8; h + 8 <= size; h += 4) {
        uint32_t magic, bsize;
        memcpy(&magic, data + h, 4);
        if (magic != 0x20060623u) continue;
        memcpy(&bsize, data + h - 4, 4);
        if (bsize < 0x1000 || bsize > 0x40000 || h + 8 < bsize) continue;
        uint32_t start = h + 8 - bsize, counter;
        memcpy(&counter, data + h - 8, 4);
        if (counter > 0xfffffu) continue;          /* the magic also shows up inside ordinary data */
        uint16_t stored; memcpy(&stored, data + h + 6, 2);
        uint16_t calc = seedless_crc16(data + start, bsize - 0x14);
        found++;
        __android_log_print(4, "cartfw", "savecheck: block start=%06x size=%05x counter=%u crc stored=%04x calc=%04x %s",
                            (unsigned)start, (unsigned)bsize, (unsigned)counter, (unsigned)stored, (unsigned)calc,
                            stored == calc ? "OK" : "BAD");
    }
    if (!found) __android_log_print(4, "cartfw", "savecheck: no Gen IV block footer found (not a Gen IV save or it is empty)");
}

/* what the save chip answered to bytes written to 0x1a2.
 * One summary line per SPI transaction (chip select held until the hold bit drops) instead of one line per byte:
 * command, address, how many data bytes moved, the first 48 data bytes and a running checksum of all of them. */
static struct { uint32_t total, reads, status, other, max_end, last_addr, last_len, last_cmd, last_cpu, last_sum;
                uint32_t first_addr, writes; } g_spi;

void seedless_cartdiag_spi(int cpu, uint32_t out, uint32_t res)
{
    nds_t *m = &nds_machine;
    if (m->config.boot_from_firmware == 0) return;
    static struct { int active; int cpu; uint32_t cmd, n, addr, data, sum; uint8_t first[48]; uint8_t resp[4]; } t;
    uint16_t aux = ((io_mirror_t *)m->arm9.io_mirror)->cart.auxspicnt;
    int hold = (aux & 0x40) != 0;
    uint32_t o = out & 0xff, r = res & 0xff;
    if (!t.active) {
        memset(&t, 0, sizeof t);
        t.active = 1; t.cpu = cpu; t.cmd = o;
    } else {
        t.n++;
        int addr_len = (t.cmd == 0x03 || t.cmd == 0x0b) ? 3 : 0;
        if (addr_len && t.n <= (uint32_t)addr_len) {
            t.addr = (t.addr << 8) | o;
        } else {
            if (t.data < sizeof t.first) t.first[t.data] = (uint8_t)r;
            if (t.data < sizeof t.resp) t.resp[t.data] = (uint8_t)r;
            t.sum = t.sum * 31u + r;
            t.data++;
        }
    }
    if (hold) return;
    t.active = 0;
    if (t.cmd == 0x03 && t.addr == 0 && t.data >= 256) {
        static long last_check;
        struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
        if (ts.tv_sec - last_check >= 20) {
            last_check = ts.tv_sec;
            seedless_check_gen4_save(m->cart.backup.data, m->cart.backup.mask + 1u, m->cart.backup.path);
        }
    }
    g_spi.total++;
    g_spi.last_cmd = t.cmd; g_spi.last_addr = t.addr; g_spi.last_len = t.data; g_spi.last_cpu = (uint32_t)t.cpu; g_spi.last_sum = t.sum;
    if (t.cmd == 0x03) {
        if (g_spi.reads == 0) g_spi.first_addr = t.addr;
        g_spi.reads++;
        if (t.addr + t.data > g_spi.max_end) g_spi.max_end = t.addr + t.data;
    } else if (t.cmd == 0x05) g_spi.status++;
    else if (t.cmd == 0x02 || t.cmd == 0x0a || t.cmd == 0x06 || t.cmd == 0x42 || t.cmd == 0xdb) g_spi.writes++;
    else g_spi.other++;
    if (!seedless_log_allow(4, 40)) {
        /* every transaction after the detailed ones: one short line, status reads (05) only when they are not 0c */
        if (t.cmd == 0x05 && t.data == 1 && t.first[0] == 0x0c) return;
        if (seedless_log_allow(10, 4000))
            __android_log_print(4, "cartfw", "spi %s cmd=%02x addr=%06x len=%u sum=%08x n=%u",
                                t.cpu ? "a7" : "a9", (unsigned)t.cmd, (unsigned)t.addr, (unsigned)t.data,
                                (unsigned)t.sum, (unsigned)g_spi.total);
        return;
    }
    char hex[48 * 2 + 1];
    uint32_t k = t.data < sizeof t.first ? t.data : (uint32_t)sizeof t.first;
    for (uint32_t i = 0; i < k; i++) snprintf(hex + i * 2, 3, "%02x", t.first[i]);
    hex[k * 2] = 0;
    __android_log_print(4, "cartfw", "cartspi txn %s cmd=%02x addr=%06x data_bytes=%u sum=%08x first=%s",
                        t.cpu ? "a7" : "a9", (unsigned)t.cmd, (unsigned)t.addr, (unsigned)t.data,
                        (unsigned)t.sum, hex);
}


/* diagnostic: IPC FIFO words exchanged between the two CPUs (the low 5 bits are the PXI tag; the card/backup layer of
 * the SDK reports its result code to the ARM9 this way). PXI tags: 0 EX, 1 USER0, 2 USER1, 3 SYSTEM, 4 NVRAM, 5 RTC,
 * 6 TOUCH, 7 SOUND, 8 PM, 9 MIC, 10 WM (Wi-Fi), 11 FS, 12 OS, 13 CTRDG, 14 CARD, 15 WVR. RTC, touch, sound, mic and
 * Wi-Fi are skipped as periodic noise; FS, PM, CARD and the rest are kept. */
void seedless_ipc_diag(void *fifo, uint32_t value)
{
    nds_t *m = &nds_machine;
    extern void seedless_wm_ipc_trace(int from7, uint32_t word);
    seedless_wm_ipc_trace(fifo != (void *)&m->bus.ipc_fifo[1], value);
    if (m->config.boot_from_firmware == 0) return;
    uint32_t tag = value & 0x1fu;
    if (tag == 5u || tag == 6u || tag == 7u || tag == 9u || tag == 10u) return;
    /* tag 11 (FS: the SDK's backup/card layer) is what matters and must not be cut off; PM (8) is periodic noise */
    if (tag == 11u ? !seedless_log_allow(5, 3000) : (tag == 8u ? !seedless_log_allow(1, 4) : !seedless_log_allow(2, 120))) return;
    __android_log_print(4, "cartfw", "ipc %s tag=%u val=%08x | a9 pc=%08x a7 pc=%08x",
                        fifo == (void *)&m->bus.ipc_fifo[1] ? "a9>a7" : "a7>a9", (unsigned)tag, (unsigned)value,
                        (unsigned)m->arm9.pc, (unsigned)m->arm7.pc);
}

/* diagnostic (firmware boot): CPU / cart / DMA state, called from the JNI log thread */
int snprintf(char *, size_t, const char *, ...);
void seedless_dbg_state(char *buf, size_t n)
{
    nds_t *m = &nds_machine;
    io_mirror_t *r7 = (io_mirror_t *)m->arm7.io_mirror;
    io_mirror_t *r9 = (io_mirror_t *)m->arm9.io_mirror;
    dma_t *d7 = &m->bus.dma[1];
    snprintf(buf, n,
        "cartfw cpu: a7 pc=%08x cpsr=%08x halt=%u r0=%08x r1=%08x r2=%08x | a9 pc=%08x halt=%u | "
        "romctrl=%08x aux=%04x exmem9=%04x words=%u mode=%u | a7 ie=%08x if=%08x ime=%u | "
        "dma7 cnt=%08x/%08x/%08x/%08x mode=%u/%u/%u/%u",
        (unsigned)m->arm7.pc, (unsigned)m->arm7.cpsr, (unsigned)m->arm7.halt_flags,
        (unsigned)m->arm7.r[0], (unsigned)m->arm7.r[1], (unsigned)m->arm7.r[2],
        (unsigned)m->arm9.pc, (unsigned)m->arm9.halt_flags,
        (unsigned)r9->cart.romctrl, (unsigned)r9->cart.auxspicnt, (unsigned)r9->exmemcnt,
        (unsigned)m->cart.words_remaining, (unsigned)m->cart.transfer_mode,
        (unsigned)r7->irq.ie, (unsigned)r7->irq.if_pending, (unsigned)r7->irq.ime,
        (unsigned)d7->channels[0].cnt, (unsigned)d7->channels[1].cnt,
        (unsigned)d7->channels[2].cnt, (unsigned)d7->channels[3].cnt,
        (unsigned)d7->channels[0].start_mode, (unsigned)d7->channels[1].start_mode,
        (unsigned)d7->channels[2].start_mode, (unsigned)d7->channels[3].start_mode);
    /* header copy / chip id that the firmware leaves in main RAM (4 MB, mirrored) */
    const uint8_t *ram = m->bus.main_ram;
    size_t len = strlen(buf);
    if (ram != NULL && len + 300 < n) {
        const uint32_t *h = (const uint32_t *)(ram + 0x3ffe00u);
        const uint32_t *c8 = (const uint32_t *)(ram + 0x3ff800u);
        const uint32_t *ha = (const uint32_t *)(ram + 0x3ffa80u);
        const uint32_t *cc = (const uint32_t *)(ram + 0x3ffc00u);
        snprintf(buf + len, n - len,
            " | ram hdr@27ffe00 title=%08x code@0c=%08x romsz@80=%08x | chip@27ff800=%08x chip@27ffc00=%08x code@27ffc0c=%08x | @27ffa80 title=%08x code=%08x romsz=%08x",
            (unsigned)h[0], (unsigned)h[3], (unsigned)h[0x20], (unsigned)c8[0], (unsigned)cc[0], (unsigned)cc[3],
            (unsigned)ha[0], (unsigned)ha[3], (unsigned)ha[0x20]);
    }
}


/* diagnostic: second state line (the first one is limited to 700 bytes): ARM9 registers where it is parked, interrupt
 * state of both CPUs, FIFO/sync state, every SPI statistic and the RAM areas the SDK compares to detect a pulled-out card. */
void seedless_dbg_state2(char *buf, size_t n)
{
    nds_t *m = &nds_machine;
    io_mirror_t *r7 = (io_mirror_t *)m->arm7.io_mirror;
    io_mirror_t *r9 = (io_mirror_t *)m->arm9.io_mirror;
    int len = snprintf(buf, n,
        "cartfw state2: a9 cpsr=%08x r0=%08x r1=%08x r2=%08x r3=%08x sp=%08x lr=%08x | a9 ie=%08x if=%08x ime=%u irqpend=%u | "
        "a7 sp=%08x lr=%08x | ipcsync a9=%04x a7=%04x fifocnt a9=%04x a7=%04x | "
        "spi total=%u reads=%u status=%u writes=%u other=%u first_addr=%06x max_end=%06x last=a%u/%02x/%06x/%u/%08x",
        (unsigned)m->arm9.cpsr, (unsigned)m->arm9.r[0], (unsigned)m->arm9.r[1], (unsigned)m->arm9.r[2], (unsigned)m->arm9.r[3],
        (unsigned)m->arm9.r[13], (unsigned)m->arm9.r[14],
        (unsigned)r9->irq.ie, (unsigned)r9->irq.if_pending, (unsigned)r9->irq.ime, (unsigned)m->arm9.irq_pending,
        (unsigned)m->arm7.r[13], (unsigned)m->arm7.r[14],
        (unsigned)r9->ipc.ipcsync, (unsigned)r7->ipc.ipcsync, (unsigned)r9->ipc.ipcfifocnt, (unsigned)r7->ipc.ipcfifocnt,
        g_spi.total, g_spi.reads, g_spi.status, g_spi.writes, g_spi.other, (unsigned)g_spi.first_addr, (unsigned)g_spi.max_end,
        g_spi.last_cpu ? 7u : 9u, (unsigned)g_spi.last_cmd, (unsigned)g_spi.last_addr, (unsigned)g_spi.last_len, (unsigned)g_spi.last_sum);
    const uint8_t *ram = m->bus.main_ram;
    if (ram == NULL || len < 0 || (size_t)len + 900 >= n) return;
    static const struct { uint32_t off, bytes; const char *name; } areas[] = {
        { 0x3ff800u, 32, "27ff800" }, { 0x3ffc00u, 32, "27ffc00" }, { 0x3ffa80u, 48, "27ffa80" },
        { 0x3ffe00u, 48, "27ffe00" }, { 0x3fff80u, 16, "27fff80" }, { 0x3ffff0u, 16, "27ffff0" },
    };
    for (unsigned a = 0; a < sizeof areas / sizeof areas[0]; a++) {
        len += snprintf(buf + len, n - (size_t)len, " | ram@%s=", areas[a].name);
        for (uint32_t i = 0; i < areas[a].bytes && (size_t)len + 4 < n; i++)
            len += snprintf(buf + len, n - (size_t)len, "%02x", ram[areas[a].off + i]);
    }
}


/* diagnostic: once the save has been read and the ARM9 is parked in the program (main RAM), dump the code around its pc and lr,
 * the stack and r4-r12 so the routine that decides to show the error can be disassembled offline. Once. */
static void seedless_hexdump_line(const char *tag, uint32_t addr, const uint8_t *ram, uint32_t bytes)
{
    char line[1100];
    int len = snprintf(line, sizeof line, "dump %s @%08x=", tag, (unsigned)addr);
    for (uint32_t i = 0; i < bytes && len + 4 < (int)sizeof line; i++)
        len += snprintf(line + len, sizeof line - (size_t)len, "%02x", ram[(addr + i) & 0x3fffffu]);
    __android_log_print(4, "cartfw", "%s", line);
}

/* diagnostic: write the whole ARM9-visible memory to a file (main RAM 4 MB, DTCM, ITCM, shared WRAM, ARM7 WRAM) the
 * the ARM9 is parked in the program after the save read, so the error routine and the flags it tests can be analysed offline.
 * Layout: 'DUMP' u32, dtcm_start u32, then main_ram(0x400000) dtcm(0x4000) itcm(0x8000) shared_wram(0x8000) arm7_wram(0x10000). */
#include <errno.h>
#include <stdio.h>
static void seedless_write_ramdump(nds_t *m)
{
    (void)m; return; /* drastic_ramdump_*.bin desactivado */
    /* same folder as drastic_log*.txt: /storage/emulated/0/Android/data/<package>/files (process name without ":suffix") */
    char pkg[200] = {0}, file[700] = {0};
    int second = 0;
    FILE *cl = fopen("/proc/self/cmdline", "rb");
    if (cl) { size_t r = fread(pkg, 1, sizeof pkg - 1, cl); pkg[r] = 0; fclose(cl); }
    char *colon = strchr(pkg, ':');
    if (colon) { *colon = 0; second = 1; }
    FILE *fp = NULL;
    if (pkg[0]) {
        snprintf(file, sizeof file, "/storage/emulated/0/Android/data/%s/files/drastic_ramdump_%d.bin", pkg, second ? 2 : 1);
        fp = fopen(file, "wb");
        if (!fp) __android_log_print(4, "cartfw", "ramdump: cannot open %s errno=%d", file, errno);
    }
    if (!fp) {   /* fall back to the User folder next to the save */
        char path[512];
        snprintf(path, sizeof path, "%s", m->cart.backup.path ? m->cart.backup.path : "");
        char *slash = strrchr(path, '/');
        if (slash) { *slash = 0; slash = strrchr(path, '/'); if (slash) *slash = 0; else path[0] = 0; }
        snprintf(file, sizeof file, "%s%sdrastic_ramdump_%d.bin", path, path[0] ? "/" : "", second ? 2 : 1);
        fp = fopen(file, "wb");
    }
    if (!fp) { __android_log_print(4, "cartfw", "ramdump: cannot open %s errno=%d", file, errno); return; }
    uint32_t hdr[2] = { 0x504d5544u, m->bus.dtcm_start };
    size_t w = fwrite(hdr, 1, sizeof hdr, fp);
    w += fwrite(m->bus.main_ram, 1, 0x400000, fp);
    w += fwrite(m->bus.dtcm, 1, 0x4000, fp);
    w += fwrite(m->bus.itcm, 1, 0x8000, fp);
    w += fwrite(m->bus.shared_wram, 1, 0x8000, fp);
    w += fwrite(m->bus.arm7_wram, 1, 0x10000, fp);
    fclose(fp);
    __android_log_print(4, "cartfw", "ramdump: wrote %zu bytes to %s (dtcm_start=%08x)", w, file, (unsigned)m->bus.dtcm_start);
}

void seedless_dbg_code_dump(void)
{
    nds_t *m = &nds_machine;
    static int done, ticks_after_save;
    const uint8_t *ram = m->bus.main_ram;
    uint32_t pc = m->arm9.pc;
    /* only after the whole save has been read (1024 pages), then a few more ticks so the error is already on screen */
    if (done || ram == NULL || g_spi.reads < 1024u || ++ticks_after_save < 4) return;
    if (!m->arm9.halt_flags || pc < 0x02000000u || pc >= 0x02400000u) return;
    done = 1;
    seedless_write_ramdump(m);
    __android_log_print(4, "cartfw", "dump regs a9: pc=%08x cpsr=%08x r4=%08x r5=%08x r6=%08x r7=%08x r8=%08x r9=%08x r10=%08x r11=%08x r12=%08x sp=%08x lr=%08x",
        (unsigned)pc, (unsigned)m->arm9.cpsr, (unsigned)m->arm9.r[4], (unsigned)m->arm9.r[5], (unsigned)m->arm9.r[6],
        (unsigned)m->arm9.r[7], (unsigned)m->arm9.r[8], (unsigned)m->arm9.r[9], (unsigned)m->arm9.r[10],
        (unsigned)m->arm9.r[11], (unsigned)m->arm9.r[12], (unsigned)m->arm9.r[13], (unsigned)m->arm9.r[14]);
    /* code around pc (about 0x400 bytes, 0x1f0 before so the whole routine is there), then around lr and the stack */
    uint32_t a = (pc - 0x1f0u) & ~3u;
    for (uint32_t k = 0; k < 0x400u; k += 0x200u) seedless_hexdump_line("code_pc", a + k, ram, 0x200u);
    uint32_t lr = m->arm9.r[14] & ~1u;
    if (lr >= 0x02000000u && lr < 0x02400000u) {
        uint32_t b = (lr - 0x100u) & ~3u;
        seedless_hexdump_line("code_lr", b, ram, 0x200u);
    }
    uint32_t sp = m->arm9.r[13];
    if (sp >= 0x02000000u && sp < 0x02400000u) seedless_hexdump_line("stack", sp, ram, 0x100u);
    /* the first words of the 0x20 bytes after pc as literal pool / data used by the routine */
    seedless_hexdump_line("after_pc", pc, ram, 0x100u);
    /* the ROM ID / header the SDK compares: main RAM and, if the program keeps its own copy, 2 KB at 0x02000000 */
    seedless_hexdump_line("ram_02000000", 0x02000000u, ram, 0x100u);
}
