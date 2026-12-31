#include <stdlib.h>
#include <stdint.h>
#include "hires_runtime.h"
#include "blob_symbols.h"
#include <string.h>
#include <stdio.h>
#include <unistd.h>
#include <fcntl.h>
#include "present_hook.h"
#include <stddef.h>
#include "../../gpu.h"
#include "raster.h"
#include "seedlessds/platform.h"
#include "core_internals.h"
#include "mem_access.h"
extern int recon_ov_edge;

/* Log de diagnostico del 3D (reconDS3D). Apagar con -DRECON_RENDER_LOG=0 */
#ifndef RECON_RENDER_LOG
#define RECON_RENDER_LOG 0
#endif
#ifndef RECON_TEST_NO_DYNAMIC_FLAG
#ifdef RECON_TEST_NO_DYNAMIC
#define RECON_TEST_NO_DYNAMIC_FLAG RECON_TEST_NO_DYNAMIC
#else
#define RECON_TEST_NO_DYNAMIC_FLAG 1
#endif
#endif
#ifndef RECON_FORCE_12_BANDS_FLAG
#ifdef RECON_FORCE_12_BANDS
#define RECON_FORCE_12_BANDS_FLAG RECON_FORCE_12_BANDS
#else
#define RECON_FORCE_12_BANDS_FLAG 0
#endif
#endif
extern int __android_log_print(int, const char *, const char *, ...);

unsigned char raster_downsample_line[RASTER_DOWNSAMPLE_LINE_BYTES];
uint32_t raster_reciprocal_30[RASTER_RECIPROCAL_TABLE_WORDS];
uint32_t raster_reciprocal_31[RASTER_RECIPROCAL_TABLE_WORDS];
uint64_t raster_frame_thread[2];

/* Relleno de huecos en resolucion normal (256x192, sin alta resolucion). Aqui un punto negro puede ser parte de una
 * textura, asi que el negro solo se rellena si los dos vecinos tienen un color parecido entre si. */
extern int recon_ov_crack;
static void recon_crack_fill_native(uint32_t *buf)
{
    enum { W = 256, H = 192 };
    uint32_t prev[W];
    if (!recon_ov_crack || !buf) return;
#define NK_FULL(v) ((((v) >> 24) & 0x1fu) != 0u)
#define NK_BLACK(v) (((v) & 0x00ffffffu) == 0u)
#define NK_DIFF(a, b, s) (abs((int)(((a) >> (s)) & 0xffu) - (int)(((b) >> (s)) & 0xffu)))
/* Solo huecos vacios: un pixel negro pintado puede ser parte del dibujo (p. ej. ojos cerrados). */
#define NK_OK(v, a, b) (!NK_FULL(v) && NK_FULL(a) && NK_FULL(b))
    for (int y = 0; y < H; y++) {
        uint32_t *row = buf + y * W, left = 0;
        for (int x = 0; x < W; x++) {
            const uint32_t orig = row[x];
            if (x > 0 && x < W - 1 && NK_OK(orig, left, row[x + 1])) row[x] = left;
            else if (y > 0 && y < H - 1 && NK_OK(orig, prev[x], row[x + W])) row[x] = prev[x];
            prev[x] = orig;
            left = orig;
        }
    }
#undef NK_FULL
#undef NK_BLACK
#undef NK_DIFF
#undef NK_OK
}

void gpu3d_raster_frame_dispatch(gpu_t *gpu, uint32_t mode) {

    int (*mtx_lock)(void *)   = nds_platform_default()->threads.mutex_lock;
    int (*mtx_unlock)(void *) = nds_platform_default()->threads.mutex_unlock;
    int (*cnd_signal)(void *) = nds_platform_default()->threads.cond_signal;
    int (*cnd_wait)(void *, void *) = nds_platform_default()->threads.cond_wait;

    unsigned char *machine = (unsigned char *)gpu;
    gpu3d_t *g3 = GPU3D_OF(gpu);
    gpu3d_raster_t *state = &gpu->raster;
    { void recon_scale_3d_read(void); recon_scale_3d_read(); }
    unsigned char *buf = recon_buf3d_front(machine);

    uint32_t mark = (state->disp3dcnt >> 8) & 0xff;
    gpu3d_texture_cache_t *ctx = g3->texture_cache;

    uint32_t has = 0;
    if (mark & 0x40)
        has = ((uint16_t)(ctx->dirty_pending[0] >> 16) != 0);

    uint32_t pend = gpu3d_raster_texture_cache_purge_dirty(ctx);

    unsigned char *g = (unsigned char *)gpu->vram.config;
    unsigned char *dest;

    if (*(uint32_t *)(g + 1128) != 0) {
        if (state->frame_back == buf) {
            dest = recon_buf3d_back(machine);
            state->frame_front = dest;
        } else {
            state->frame_front = buf;
            dest = buf;
        }
    } else {
        uint32_t v = g3->disp3dcnt;
        if (!recon_ov_edge) v &= ~0x20u;   /* prueba: sin marcado de bordes */
        state->disp3dcnt = v;
        state->alpha_test_ref = (v & 4) ? g3->alpha_test_ref : 0;
        dest = state->frame_front;
    }

    if (mode == 0 && ((pend | has) != 0 || g3->render_dirty != 0)) {

        state->frame_last = dest;
        recon_scale_render_tag = recon_scale_3d;

        uint64_t which = (uint64_t)g3->bank ^ 1u;
        g3->render_dirty = 0;

        uint32_t sel = state->disp3dcnt & 0xff;
        gpu3d_polygon_list_t *a = &g3->opaque[which];
        gpu3d_polygon_list_t *b = &g3->translucent[which];

        unsigned char *C0 = recon_ctx3d_base(machine);
        const unsigned long BLK = recon_block_stride;
        gpu3d_band_header_t *boss_hdr = GPU3D_BAND_HEADER(C0);
        gpu3d_bank_vertex_t *com = g3->vertex_bank[which].vertex;

        if (sel & 0x80)
            gpu3d_raster_block_summarize_and_delta(g3, buf);

        gpu3d_raster_band_bucket_classify_by_depth(
            g3, gpu->bucket[0], a, com, 0);
        gpu3d_raster_band_bucket_classify(
            g3, gpu->bucket[1], b, com, 1);

        g = (unsigned char *)gpu->vram.config;
        uint32_t batch = *(uint32_t *)(g + 1180);
        boss_hdr->pass = (uint8_t)batch;
        uint32_t threads = recon_threads_3d(*(uint32_t *)(g + 1168));

        unsigned char *boss = C0;

        if (threads > 1) {
            gpu3d_band_header_t *w = GPU3D_BAND_HEADER(C0 + BLK);
            uint64_t left = (uint64_t)threads - 2;
            for (;;) {
                w->pass = (uint8_t)batch;
                w->threads = (uint8_t)threads;
                mtx_lock(w->mutex);
                w->start = 1;
                cnd_signal(w->cond);
                mtx_unlock(w->mutex);
                if (left == 0) break;
                g = (unsigned char *)gpu->vram.config;
                w = (gpu3d_band_header_t *)((unsigned char *)w + BLK);
                left--;
                batch = *(uint32_t *)(g + 1180);
            }
            boss_hdr->threads = (uint8_t)threads;
            gpu3d_raster_band_draw_dispatch(boss);

            if (threads >= 2) {
                for (uint64_t i = 1; i != threads; i++) {
                    gpu3d_band_header_t *p = GPU3D_BAND_HEADER(C0 + i * BLK);
                    mtx_lock(p->mutex_done);
                    if (p->done == 0) {
                        do { cnd_wait(p->cond_done, p->mutex_done); } while (p->done == 0);
                    }
                    p->done = 0;
                    mtx_unlock(p->mutex_done);
                }
            }
        } else {
            boss_hdr->threads = (uint8_t)threads;
            gpu3d_raster_band_draw_dispatch(boss);
        }

        uint32_t end = state->disp3dcnt;
        if ((end & 0x20) && *(uint32_t *)((unsigned char *)gpu->vram.config + 1180) == 0) {
            uint32_t k = (end >> 6) & 3;
            if (k < 2)       gpu3d_raster_band_flush_plain(gpu);
            else if (k == 2) gpu3d_raster_band_flush_fogged(gpu);
            else             gpu3d_raster_band_compose_set_alpha(gpu);
        }
        recon_crack_fill_native((uint32_t *)dest);
        return;
    }

    if (*(uint32_t *)(g + 1128) == 0) return;
    void *prev = state->frame_last;
    if ((void *)dest == prev) return;
    ((void *(*)(void *, const void *, unsigned long))sym_libc_memcpy)(
               dest, prev, 0x30000);
}

unsigned char *gpu3d_raster_scanline_lookup_half(const gpu_t *ctx, uint32_t idx) {
    const unsigned char *sub = (const unsigned char *)ctx->vram.config;
    uint32_t flag;
    memcpy(&flag, sub + 1128, 4);
    unsigned char *table = (flag == 0) ? ctx->raster.frame_front : ctx->raster.frame_back;
    uint32_t row = idx << 8;
    return table + (uint64_t)row * 4;
}

void gpu3d_raster_scanline_scatter(const unsigned char *base,
                        unsigned char *dst_a,
                        unsigned char *dst_b,
                        uint32_t rows,
                        uint32_t value,
                        const unsigned char *src_a,
                        const unsigned char *src_b,
                        const unsigned char *act)
{

    if (rows == 0) return;

    uint32_t f = 0;
    const unsigned char *p_cnt = base + 0x630;
    const unsigned char *p_hue = base + 0x580;
    uint32_t mask = value << 24;

    uint16_t n16, hue16;
    memcpy(&n16,   p_cnt, 2); p_cnt += 4;
    memcpy(&hue16, p_hue, 2); p_hue += 4;

    uint64_t n   = n16;
    uint64_t hue = hue16;

    for (;;) {
        if (n != 0) {
            uint64_t shift = hue << 2;
            uint64_t off  = 0;
            uint64_t lim  = n << 2;

            unsigned char *wb = dst_b + shift;
            unsigned char *wa = dst_a + shift;
            const unsigned char *p = act;

            do {
                unsigned char c = *p++;
                if (c != 0) {
                    uint32_t vb, va;
                    memcpy(&vb, src_b + off, 4);
                    memcpy(&va, src_a + off, 4);
                    vb |= mask;
                    memcpy(wb + off, &vb, 4);
                    memcpy(wa + off, &va, 4);
                }
                off += 4;
            } while (lim != off);

            act   += n;
            src_a += off;
            src_b += off;
        }

        f += 1;
        dst_a += 0x800;
        dst_b += 0x800;
        if (f == rows) return;

        memcpy(&n16,   p_cnt, 2); p_cnt += 4;
        memcpy(&hue16, p_hue, 2); p_hue += 4;
        n   = n16;
        hue = hue16;
    }
}


#if RECON_RENDER_LOG
/* ===== Grabadora de vuelo del 3D (diagnostico) =====
 * Por cada cuadro dibujado guarda: hash y cantidad de pixeles negros de cada banda de la imagen 3D ya terminada,
 * entradas de poligonos por banda, hilos, escala, DISP3DCNT y tiempo desde el cuadro anterior.
 * - FLICKER: una banda cambia y vuelve (A-B-A) mientras el resto no cambia -> es el parpadeo que ves. Se escribe al momento.
 * - recon_diag_dump_recent(): vuelca los ultimos cuadros; se llama al pausar (cuando abres el menu al ver el fallo). */
#define DG_RING 240u
typedef struct {
    unsigned long n; uint64_t us; unsigned scale, threads, disp, opq, trn, defer, hires_cfg; int hashed;
    uint32_t cnt[GPU3D_BANDS], black[GPU3D_BANDS]; uint64_t h[GPU3D_BANDS];
} dg_rec_t;
static dg_rec_t dg_ring[DG_RING];
static dg_rec_t dg_cur;
static int dg_cur_valid;
static unsigned long dg_done, dg_events, dg_dumps;
static uint64_t dg_last_us;
/* Copia de los ultimos 3 cuadros 3D terminados (512x384) para guardarlos como imagen al pausar. */
static uint32_t dg_img[3][512u * 384u];
static unsigned long dg_img_n[3], dg_img_cnt;
const uint32_t *recon_diag_get_image(unsigned back, unsigned long *n)
{
    if (back >= 3u || dg_img_cnt <= back) return 0;
    unsigned slot = (unsigned)((dg_img_cnt - 1u - back) % 3u);
    if (n) *n = dg_img_n[slot];
    return dg_img[slot];
}


/* ===== Detector automatico del fallo (se ejecuta en cada cuadro 3D, sin que pauses) =====
 * Mira la imagen 3D ya terminada (512x384) y los 2 cuadros anteriores. Busca 3 senales que no dependen de que la escena este quieta:
 *   TILE   : un bloque de 32x32 cambia en un cuadro y vuelve a lo de antes (A-B-A) = parpadeo localizado.
 *   LINEA_H/LINEA_V : una fila o columna de 1 pixel distinta de sus dos vecinas, que a su vez son iguales entre si = linea.
 *   PUNTOS : de golpe aparecen muchos pixeles sueltos distintos de sus 4 vecinos = manchas/ruido.
 * Al detectar: escribe la linea DETECTADO y deja 4 imagenes de evidencia (la marcada con un recuadro rojo) para que el JNI las guarde. */
#define DG_W 512u
#define DG_H 384u
static uint32_t dg_ev_img[4][DG_W * DG_H];       /* 0 ultimo, 1 anterior, 2 antepenultimo, 3 ultimo con recuadro rojo */
static unsigned long dg_ev_n;
static char dg_ev_desc[200];
static int dg_ev_state;                           /* 0 libre, 1 listo para guardar, 2 el JNI lo esta guardando */
static unsigned long dg_det_kind[4], dg_det_saved, dg_det_logged;   /* 0 TILE, 1 LINEA_H, 2 LINEA_V, 3 PUNTOS */
static uint64_t dg_ev_last_us, dg_key_us[DG_H + DG_W];
static unsigned dg_spot_prev;
static uint32_t dg_fog_color, dg_fog_off, dg_fog_disp;
static double dg_spot_ema;
int recon_diag_detect_on = 1;

static inline int dg_absi(int v) { return v < 0 ? -v : v; }
static inline int dg_ne(uint32_t a, uint32_t b)
{
    if (a == b) return 0;
    if ((a >> 24) < 8u && (b >> 24) < 8u) return 0;   /* ambos casi transparentes (alfa 0-31): el fondo animado del agua no cuenta */
    int d = dg_absi((int)(a & 255u) - (int)(b & 255u)) + dg_absi((int)((a >> 8) & 255u) - (int)((b >> 8) & 255u))
          + dg_absi((int)((a >> 16) & 255u) - (int)((b >> 16) & 255u)) + dg_absi((int)(a >> 24) - (int)(b >> 24));
    return d > 48;
}
static int dg_row_glitch(const uint32_t *im, unsigned y)
{
    const uint32_t *r = im + (size_t)y * DG_W, *u = r - DG_W, *d = r + DG_W;
    unsigned na = 0, nb = 0, nc = 0;
    for (unsigned x = 0; x < DG_W; x += 2u) { na += (unsigned)dg_ne(r[x], u[x]); nb += (unsigned)dg_ne(r[x], d[x]); nc += (unsigned)dg_ne(u[x], d[x]); }
    return na >= 150u && nb >= 150u && nc <= 40u;
}
static int dg_col_glitch(const uint32_t *im, unsigned x)
{
    unsigned na = 0, nb = 0, nc = 0;
    for (unsigned y = 0; y < DG_H; y += 2u) {
        const uint32_t *r = im + (size_t)y * DG_W + x;
        na += (unsigned)dg_ne(r[0], r[-1]); nb += (unsigned)dg_ne(r[0], r[1]); nc += (unsigned)dg_ne(r[-1], r[1]);
    }
    return na >= 110u && nb >= 110u && nc <= 25u;
}

static void dg_det_event(unsigned kind, unsigned long n, uint64_t us, unsigned threads, unsigned scale,
                         unsigned x0, unsigned y0, unsigned x1, unsigned y1, const char *what,
                         const uint32_t *c, const uint32_t *p1, const uint32_t *p2)
{
    static const char *const names[4] = { "TILE", "LINEA_H", "LINEA_V", "PUNTOS" };
    dg_det_kind[kind]++;
    if (dg_det_logged < 400ul) {
        dg_det_logged++;
        __android_log_print(4, "reconDS3D", "DETECTADO #%lu tipo=%s cuadro=%lu t=%u.%03u zona x=%u-%u y=%u-%u (banda %u-%u) %s hilos=%u escala=%u fog_color=%08x fog_off=%u disp3dcnt=%x",
            dg_det_kind[0] + dg_det_kind[1] + dg_det_kind[2] + dg_det_kind[3], names[kind], n,
            (unsigned)(us / 1000000u % 1000u), (unsigned)(us / 1000u % 1000u), x0, x1, y0, y1,
            y0 / (DG_H / GPU3D_BANDS), y1 / (DG_H / GPU3D_BANDS), what, threads, scale,
            (unsigned)dg_fog_color, (unsigned)dg_fog_off, (unsigned)dg_fog_disp);
    }
    if (__atomic_load_n(&dg_ev_state, __ATOMIC_ACQUIRE) != 0 || dg_det_saved >= 24ul || (dg_ev_last_us && us - dg_ev_last_us < 1500000u)) return;
    dg_ev_last_us = us; dg_det_saved++;
    memcpy(dg_ev_img[0], c, sizeof dg_ev_img[0]);
    memcpy(dg_ev_img[1], p1, sizeof dg_ev_img[1]);
    memcpy(dg_ev_img[2], p2, sizeof dg_ev_img[2]);
    memcpy(dg_ev_img[3], c, sizeof dg_ev_img[3]);
    {   unsigned ax0 = x0 > 3u ? x0 - 3u : 0u, ay0 = y0 > 3u ? y0 - 3u : 0u;
        unsigned ax1 = x1 + 3u < DG_W ? x1 + 3u : DG_W - 1u, ay1 = y1 + 3u < DG_H ? y1 + 3u : DG_H - 1u;
        for (unsigned x = ax0; x <= ax1; ++x) for (unsigned k = 0; k < 2u; ++k) {
            dg_ev_img[3][(size_t)(ay0 + k) * DG_W + x] = 0xff0000ffu; dg_ev_img[3][(size_t)(ay1 - k) * DG_W + x] = 0xff0000ffu; }
        for (unsigned y = ay0; y <= ay1; ++y) for (unsigned k = 0; k < 2u; ++k) {
            dg_ev_img[3][(size_t)y * DG_W + ax0 + k] = 0xff0000ffu; dg_ev_img[3][(size_t)y * DG_W + ax1 - k] = 0xff0000ffu; }
    }
    dg_ev_n = n;
    snprintf(dg_ev_desc, sizeof dg_ev_desc, "%s_x%u-%u_y%u-%u", names[kind], x0, x1, y0, y1);
    __atomic_store_n(&dg_ev_state, 1, __ATOMIC_RELEASE);
}

static void dg_detect(unsigned long n, uint64_t us, unsigned threads, unsigned scale)
{
    const uint32_t *c = dg_img[(dg_img_cnt - 1u) % 3u], *p1 = dg_img[(dg_img_cnt - 2u) % 3u], *p2 = dg_img[(dg_img_cnt - 3u) % 3u];
    /* 1) bloques 32x32 que cambian y vuelven */
    {   unsigned tiles = 0, bx0 = 999u, by0 = 999u, bx1 = 0, by1 = 0;
        for (unsigned ty = 0; ty < DG_H / 32u; ++ty) for (unsigned tx = 0; tx < DG_W / 32u; ++tx) {
            unsigned d1 = 0, d2 = 0;
            for (unsigned y = ty * 32u; y < ty * 32u + 32u; y += 2u) for (unsigned x = tx * 32u; x < tx * 32u + 32u; x += 2u) {
                size_t i = (size_t)y * DG_W + x; d1 += (unsigned)dg_ne(c[i], p1[i]); d2 += (unsigned)dg_ne(c[i], p2[i]); }
            if (d1 >= 90u && d2 <= 15u) {
                tiles++;
                if (tx * 32u < bx0) bx0 = tx * 32u; if (ty * 32u < by0) by0 = ty * 32u;
                if (tx * 32u + 31u > bx1) bx1 = tx * 32u + 31u; if (ty * 32u + 31u > by1) by1 = ty * 32u + 31u;
            }
        }
        if (tiles >= 1u && tiles <= 30u) {
            char w[48]; snprintf(w, sizeof w, "bloques=%u", tiles);
            dg_det_event(0, n, us, threads, scale, bx0, by0, bx1, by1, w, c, p1, p2);
        }
    }
    /* 2) lineas de 1 pixel: filas y columnas. Si la linea ya estaba igual en los 2 cuadros anteriores es parte de la escena,
     *    salvo que caiga justo en el borde de una banda (filas multiplo de 32 o la anterior), que no tiene relacion con el juego. */
    for (unsigned y = 1; y + 1u < DG_H; ++y) {
        if (!dg_row_glitch(c, y)) continue;
        int persistent = dg_row_glitch(p1, y) && dg_row_glitch(p2, y);
        int seam = (y % 32u) == 0u || (y % 32u) == 31u;
        if (persistent && !seam) continue;
        if (us - dg_key_us[y] < 3000000u && dg_key_us[y]) continue;
        dg_key_us[y] = us;
        dg_det_event(1, n, us, threads, scale, 0, y, DG_W - 1u, y, persistent ? "fila_fija_en_borde_de_banda" : (seam ? "fila_en_borde_de_banda" : "fila_nueva"), c, p1, p2);
    }
    for (unsigned x = 1; x + 1u < DG_W; ++x) {
        if (!dg_col_glitch(c, x)) continue;
        if (dg_col_glitch(p1, x) && dg_col_glitch(p2, x)) continue;
        if (us - dg_key_us[DG_H + x] < 3000000u && dg_key_us[DG_H + x]) continue;
        dg_key_us[DG_H + x] = us;
        dg_det_event(2, n, us, threads, scale, x, 0, x, DG_H - 1u, "columna_nueva", c, p1, p2);
    }
    /* 3) pixeles sueltos: distintos de sus 4 vecinos, que entre si son iguales */
    {   unsigned s = 0, sx0 = DG_W, sy0 = DG_H, sx1 = 0, sy1 = 0;
        for (unsigned y = 2; y + 2u < DG_H; y += 2u) for (unsigned x = 2; x + 2u < DG_W; x += 2u) {
            size_t i = (size_t)y * DG_W + x; uint32_t v = c[i], l = c[i - 1], r = c[i + 1], u = c[i - DG_W], d = c[i + DG_W];
            if (dg_ne(l, r) || dg_ne(u, d) || dg_ne(l, u)) continue;
            if (dg_ne(v, l) && dg_ne(v, u)) {
                s++; if (x < sx0) sx0 = x; if (x > sx1) sx1 = x; if (y < sy0) sy0 = y; if (y > sy1) sy1 = y; }
        }
        if (s >= 40u && (double)s > 6.0 * dg_spot_ema + 20.0 && s > 3u * dg_spot_prev) {
            char w[48]; snprintf(w, sizeof w, "puntos=%u (normal~%u)", s, (unsigned)dg_spot_ema);
            dg_det_event(3, n, us, threads, scale, sx0, sy0, sx1, sy1, w, c, p1, p2);
        }
        dg_spot_ema = dg_spot_ema * 0.93 + (double)s * 0.07; dg_spot_prev = s;
    }
}

int recon_diag_ev_take(unsigned long *n, char *desc, unsigned sz)
{
    if (__atomic_load_n(&dg_ev_state, __ATOMIC_ACQUIRE) != 1) return 0;
    __atomic_store_n(&dg_ev_state, 2, __ATOMIC_RELEASE);
    if (n) *n = dg_ev_n;
    if (desc && sz) { strncpy(desc, dg_ev_desc, sz - 1u); desc[sz - 1u] = 0; }
    return 1;
}
const uint32_t *recon_diag_ev_image(unsigned idx) { return idx < 4u ? dg_ev_img[idx] : 0; }
void recon_diag_ev_release(void) { __atomic_store_n(&dg_ev_state, 0, __ATOMIC_RELEASE); }
unsigned long recon_diag_det_total(void) { return dg_det_kind[0] + dg_det_kind[1] + dg_det_kind[2] + dg_det_kind[3]; }
unsigned long recon_diag_det_kind(unsigned k) { return k < 4u ? dg_det_kind[k] : 0ul; }

/* A escala 2 el motor guarda cada fila de 512 pixeles "separada": la primera mitad lleva las columnas pares y la segunda las impares
 * (comprobado con las imagenes de prueba: al intercalarlas sale la escena correcta de 512x384). Aqui se deja la imagen en orden normal. */
static void dg_linearize(uint32_t *dst, const uint32_t *src)
{
    if (recon_scale_3d == 2u) {
        for (unsigned y = 0; y < 384u; ++y) {
            const uint32_t *row = src + (size_t)y * 512u; uint32_t *o = dst + (size_t)y * 512u;
            for (unsigned k = 0; k < 256u; ++k) { o[2u * k] = row[k]; o[2u * k + 1u] = row[256u + k]; }
        }
    } else memcpy(dst, src, 512u * 384u * 4u);
}

static void dg_frame_end(gpu3d_raster_t *state)
{
    if (!dg_cur_valid) return;
    dg_cur_valid = 0;
    recon_native_read();
    const uint32_t *px = (const uint32_t *)state->frame_front;
    dg_rec_t *r = &dg_cur;
    if (px && !recon_native) {
        const unsigned rows = 384u / GPU3D_BANDS;
        for (unsigned b = 0; b < GPU3D_BANDS; ++b) {
            uint64_t h = 1469598103934665603ull; uint32_t blk = 0;
            for (unsigned y = b * rows; y < (b + 1u) * rows; ++y) {
                const uint32_t *row = px + (size_t)y * 512u;
                for (unsigned x = 0; x < 512u; x += 2u) {
                    uint32_t v = row[x];
                    h = (h ^ v) * 1099511628211ull;
                    if ((v & 0x00ffffffu) == 0u) blk++;
                }
            }
            r->h[b] = h; r->black[b] = blk;
        }
        r->hashed = 1;
        { unsigned slot = (unsigned)(dg_img_cnt % 3u);
          dg_linearize(dg_img[slot], px); dg_img_n[slot] = r->n; dg_img_cnt++; }
    }
    dg_ring[dg_done % DG_RING] = *r;
    dg_done++;
    if (r->hashed && recon_diag_detect_on && dg_img_cnt >= 12u) dg_detect(r->n, r->us, r->threads, r->scale);
    if (dg_done >= 3u && r->hashed) {
        const dg_rec_t *p1 = &dg_ring[(dg_done - 2u) % DG_RING], *p2 = &dg_ring[(dg_done - 3u) % DG_RING];
        if (p1->hashed && p2->hashed) {
            unsigned flipped = 0, kcount = 0, others_stable = 1;
            for (unsigned b = 0; b < GPU3D_BANDS; ++b) {
                int abA = (r->h[b] == p2->h[b]) && (r->h[b] != p1->h[b]);
                if (abA) { flipped |= 1u << b; kcount++; }
                else if (!(r->h[b] == p1->h[b] && p1->h[b] == p2->h[b])) others_stable = 0;
            }
            if (kcount >= 1u && kcount <= 3u && others_stable && dg_events < 200ul) {
                dg_events++;
                for (unsigned b = 0; b < GPU3D_BANDS; ++b) if (flipped & (1u << b))
                    __android_log_print(4, "reconDS3D",
                        "FLICKER cuadro=%lu banda=%u (filas %u-%u) negros antes/medio/ahora=%u/%u/%u poligonos_banda antes/medio/ahora=%u/%u/%u "
                        "hilos=%u/%u/%u escala=%u disp3dcnt=%02x dt_ms_medio=%u evento_n=%lu",
                        p1->n, b, b * (384u / GPU3D_BANDS), (b + 1u) * (384u / GPU3D_BANDS) - 1u,
                        p2->black[b], p1->black[b], r->black[b], p2->cnt[b], p1->cnt[b], r->cnt[b],
                        p2->threads, p1->threads, r->threads, p1->scale, p1->disp & 0xffu,
                        (unsigned)(p1->us / 1000u > 0 ? (p1->us - p2->us) / 1000u : 0u), dg_events);
            }
        }
    }
}

unsigned long recon_diag_frames_total(void) { return dg_done; }
unsigned long recon_diag_events_total(void) { return dg_events; }

void recon_diag_dump_recent(void)
{
    if (dg_done == 0 || dg_dumps >= 30ul) return;
    dg_dumps++;
    unsigned n = dg_done < 40u ? (unsigned)dg_done : 40u;
    __android_log_print(4, "reconDS3D", "VOLCADO al pausar: cuadros_registrados=%lu eventos_FLICKER=%lu (se muestran los ultimos %u)", dg_done, dg_events, n);
    for (unsigned i = n; i >= 1u; --i) {
        const dg_rec_t *r = &dg_ring[(dg_done - i) % DG_RING];
        char hb[GPU3D_BANDS * 7 + 1], bb[GPU3D_BANDS * 5 + 1], cb[GPU3D_BANDS * 4 + 1];
        size_t ho = 0, bo = 0, co = 0;
        for (unsigned b = 0; b < GPU3D_BANDS; ++b) {
            ho += (size_t)snprintf(hb + ho, sizeof hb - ho, "%05x ", (unsigned)(r->h[b] & 0xfffffu));
            bo += (size_t)snprintf(bb + bo, sizeof bb - bo, "%u ", (unsigned)(r->black[b] / 64u));
            co += (size_t)snprintf(cb + co, sizeof cb - co, "%u ", (unsigned)r->cnt[b]);
        }
        __android_log_print(4, "reconDS3D", "  n=%lu t=%u.%03u scale=%u hilos=%u disp=%02x opq=%u trn=%u hires=%u hash:[%s] negros/64:[%s] poligonos:[%s]",
            r->n, (unsigned)(r->us / 1000000u % 1000u), (unsigned)(r->us / 1000u % 1000u), r->scale, r->threads,
            r->disp & 0xffu, r->opq, r->trn, r->hires_cfg, hb, bb, cb);
    }
}
#else
unsigned long recon_diag_frames_total(void) { return 0; }
unsigned long recon_diag_events_total(void) { return 0; }
void recon_diag_dump_recent(void) {}
const uint32_t *recon_diag_get_image(unsigned back, unsigned long *n) { (void)back; (void)n; return 0; }
int recon_diag_detect_on = 0;
int recon_diag_ev_take(unsigned long *n, char *d, unsigned sz) { (void)n; (void)d; (void)sz; return 0; }
const uint32_t *recon_diag_ev_image(unsigned i) { (void)i; return 0; }
void recon_diag_ev_release(void) {}
unsigned long recon_diag_det_total(void) { return 0; }
unsigned long recon_diag_det_kind(unsigned k) { (void)k; return 0; }
#endif


/* ===== Ajustes de prueba en caliente (sin recompilar) =====
 * Los fija jni/drastic_jni.c leyendo DraStic/logs/diag_config.txt. Valores por defecto = comportamiento normal. */
int recon_ov_threads = 0;    /* 0 = normal; 1..4 = forzar esa cantidad de hilos de dibujado 3D */
int recon_ov_defer = 1;      /* 1 = normal; 0 = no diferir el final del cuadro 3D */
int recon_ov_dynamic = -1;   /* -1 = valor compilado; 0 = reparto fijo; 1 = reparto dinamico original */
int recon_ov_fog = 0;        /* 2 = niebla selectiva (por defecto: no toca pixeles translucidos, evita los parches rojos); 1 = niebla original; 0 = sin niebla */
int recon_ov_edge = 1;       /* 1 = marcado de bordes normal; 0 = apagado (prueba para las lineas negras) */
void recon_diag_set_edge(int on)
{
    on = on != 0;
    if (on != recon_ov_edge)
        __android_log_print(4, "reconDS3D", "AJUSTES: marcado de bordes=%d", on);
    recon_ov_edge = on;
}
void recon_diag_set_fog(int on)
{
    if (on < 0) on = 0;
    if (on > 2) on = 2;
    if (on != recon_ov_fog)
        __android_log_print(4, "reconDS3D", "AJUSTES: niebla=%d (0=sin niebla, 1=original, 2=selectiva)", on);
    recon_ov_fog = on;
}
/* Ajustes 3D por juego, segun el codigo de la cabecera (3 primeras letras, cualquier region).
 * HeartGold (IPK) y SoulSilver (IPG): sin marcado de bordes salen rayas claras en el suelo (Encinar).
 * Resto de juegos: con marcado de bordes salen rayas negras (Centro Pokemon de Platino). */
void recon_set_game(uint32_t code)
{
    const uint32_t id = code & 0x00ffffffu;
    const int hgss = id == 0x004b5049u /* "IPK" */ || id == 0x00475049u /* "IPG" */;
    recon_diag_set_edge(hgss);
    recon_diag_set_fog(hgss ? 2 : 0);
}
void recon_diag_set(int threads, int defer, int dynamic)
{
    if (threads < 0) threads = 0;
    if (threads > 4) threads = 4;
    if (threads != recon_ov_threads || (defer != 0) != (recon_ov_defer != 0) || dynamic != recon_ov_dynamic)
        __android_log_print(4, "reconDS3D", "AJUSTES DE PRUEBA: hilos=%d (0=normal) diferir=%d dinamico=%d (-1=compilado)", threads, defer != 0, dynamic);
    recon_ov_threads = threads; recon_ov_defer = defer != 0; recon_ov_dynamic = dynamic;
}

static void recon_reduce_hires(unsigned char *machine, gpu3d_raster_t *state)
{

                const unsigned nm = recon_scale_3d / 2u;
                const unsigned sw = RECON_3D_WIDTH;
                const unsigned dw = 512u, dh = 384u;
                const uint32_t *src = (const uint32_t *)state->frame_front;
                const unsigned char *fr = recon_buf3d_front(machine);
                uint32_t *dst = (uint32_t *)((const unsigned char *)src == fr ? ((gpu_t *)machine)->frame[0] : ((gpu_t *)machine)->frame[1]);
                if (src && (const uint32_t *)dst != src) {

                    const unsigned sp = sw;
                    const unsigned np = nm * nm;
                    for (unsigned y = 0; y < dh; y++)
                        for (unsigned x = 0; x < dw; x++) {
                            unsigned c0 = 0, c1 = 0, c2 = 0, c3 = 0;
                            const uint32_t *row =
                                src + (size_t)(y * nm) * sp + (size_t)(x * nm);
                            for (unsigned j = 0; j < nm; j++) {
                                for (unsigned i = 0; i < nm; i++) {
                                    uint32_t v = row[(size_t)j * sp + i];
                                    c0 +=  v        & 0xffu;
                                    c1 += (v >>  8) & 0xffu;
                                    c2 += (v >> 16) & 0xffu;
                                    c3 += (v >> 24) & 0xffu;
                                }
                            }
                            dst[(size_t)y * dw + x] = (c0/np) | ((c1/np) << 8)
                                              | ((c2/np) << 16) | ((c3/np) << 24);
                        }

                    memcpy((void *)src, dst, (size_t)dw * dh * 4u);
                    memcpy((uint32_t *)(void *)src + (size_t)dw * dh,
                           ((gpu_t *)machine)->frame[1], (size_t)dw * dh * 4u);
                }

}


/* ===== Relleno de huecos entre poligonos (crack=1) =====
 * Un pixel 3D vacio (alfa 0) con vecinos pintados a ambos lados (o arriba y abajo) es un hueco de 1 pixel entre
 * poligonos vecinos: en la DS real no existe. Se rellena con el color del vecino. Se aplica al terminar el cuadro 3D.
 * Con escala 2 el buffer guarda las columnas pares en la primera mitad de la fila y las impares en la segunda. */
int recon_ov_crack = 1;
void recon_diag_set_crack(int on)
{
    on = on != 0;
    if (on != recon_ov_crack)
        __android_log_print(4, "reconDS3D", "AJUSTES: relleno de huecos=%d", on);
    recon_ov_crack = on;
}
static void recon_crack_fill(gpu3d_raster_t *state)
{
    enum { W = 512, H = 384 };
    static uint32_t prev[W];
    uint32_t *buf = (uint32_t *)state->frame_front;
    if (!recon_ov_crack || !buf || recon_native || recon_scale_3d < 2u) return;
    const int split = (recon_scale_3d == 2u);
#define CK_IDX(y, x) ((size_t)(y) * W + (split ? (((x) & 1) ? (256 + ((x) >> 1)) : ((x) >> 1)) : (x)))
#define CK_FULL(v) ((((v) >> 24) & 0x1fu) != 0u)
#define CK_BLACK(v) (((v) & 0x00ffffffu) == 0u)
/* Un pixel es hueco si esta vacio (alfa 0) o si es negro puro aislado: un punto negro de 1 pixel en alta resolucion
 * no puede venir de una textura (los texels miden 2x2), asi que es una grieta entre poligonos. */
#define CK_GAP(v) (!CK_FULL(v))   /* el negro pintado se respeta */
/* vecino valido para rellenar: pintado y, si el hueco es un punto negro, tambien no negro */
#define CK_NB(v, black) (CK_FULL(v) && (!(black) || !CK_BLACK(v)))
    for (int y = 0; y < H; y++) {
        uint32_t left = 0;
        for (int x = 0; x < W; x++) {
            uint32_t v = buf[CK_IDX(y, x)];
            uint32_t orig = v;
            if (CK_GAP(v) && x > 0 && x < W - 1) {
                const int blk = CK_FULL(v);       /* punto negro (pintado) frente a hueco vacio */
                uint32_t r = buf[CK_IDX(y, x + 1)];
                if (CK_NB(left, blk) && CK_NB(r, blk)) {
                    v = left;
                } else if (y > 0 && y < H - 1) {
                    uint32_t u = prev[x], d = buf[CK_IDX(y + 1, x)];
                    if (CK_NB(u, blk) && CK_NB(d, blk)) v = u;
                }
            }
            if (v != orig) buf[CK_IDX(y, x)] = v;
            prev[x] = orig;      /* se guarda el valor original: el relleno de una fila no se propaga a la siguiente */
            left = orig;
        }
    }
    /* Segunda pasada: rayas de 1 a 3 filas de alto (negras o vacias). Solo se rellenan si arriba y abajo hay
     * pixeles pintados de color parecido, para no borrar contornos entre zonas distintas. */
#define CK_DARK(v) (!CK_FULL(v))   /* solo rayas vacias, no lineas oscuras del dibujo */
#define CK_DIFF(a, b, s) (abs((int)(((a) >> (s)) & 0xffu) - (int)(((b) >> (s)) & 0xffu)))
    /* Se recorre por filas (memoria contigua): por columnas cada lectura saltaba 2 KB y provocaba tirones.
     * run[i] = fila donde empezo la racha abierta en la posicion i (0 = ninguna). Cada posicion de memoria de la
     * fila es siempre la misma columna, asi que no hace falta reordenar por la escala 2. */
    static uint16_t run[W];
    memset(run, 0, sizeof run);
    for (int y = 0; y < H; y++) {
        const uint32_t *row = buf + (size_t)y * W;
        for (int i = 0; i < W; i++) {
            if (CK_DARK(row[i])) {
                if (!run[i] && y > 0) run[i] = (uint16_t)y;
                continue;
            }
            const int start = run[i];
            if (!start) continue;
            run[i] = 0;
            if (y - start > 3) continue;
            uint32_t u = buf[(size_t)(start - 1) * W + i], d = row[i];
            if (!CK_DARK(u) && CK_DIFF(u, d, 0) <= 10 && CK_DIFF(u, d, 8) <= 10 && CK_DIFF(u, d, 16) <= 10)
                for (int k = start; k < y; k++) buf[(size_t)k * W + i] = u;
        }
    }
    /* Tercera pasada: rayas casi transparentes (alfa < 31) de 1 a 4 filas entre pixeles opacos.
     * Visto en las imagenes de la evolucion de Pokemon: alfa 1 o 5 con el color correcto. Un translucido dibujado
     * sobre algo opaco queda con alfa 31, asi que esto solo toca huecos donde no hay nada opaco debajo. */
#define CK_A(v) (((v) >> 24) & 0x1fu)
    memset(run, 0, sizeof run);
    for (int y = 0; y < H; y++) {
        const uint32_t *row = buf + (size_t)y * W;
        for (int i = 0; i < W; i++) {
            if (CK_A(row[i]) != 31u) {
                if (!run[i] && y > 0) run[i] = (uint16_t)y;
                continue;
            }
            const int start = run[i];
            if (!start) continue;
            run[i] = 0;
            if (y - start > 4) continue;
            uint32_t u = buf[(size_t)(start - 1) * W + i], d = row[i];
            if (CK_A(u) != 31u) continue;
            /* sin exigir color parecido: los anillos en movimiento pueden pasar junto al hueco. Mitad de arriba
             * con el color de arriba y mitad de abajo con el de abajo. */
            for (int k = start; k < y; k++) buf[(size_t)k * W + i] = (2 * (k - start) < y - start) ? u : d;
        }
    }
#undef CK_A
#undef CK_DARK
#undef CK_DIFF
#undef CK_IDX
#undef CK_FULL
#undef CK_BLACK
#undef CK_GAP
#undef CK_NB
}

enum { GPU3D_BAND_COMPOSE_WORK = 2, GPU3D_BAND_HIRES_WORK = 3 };

static void compose_bands_parallel(unsigned char *base, unsigned threads)
{
    const nds_platform_threads_t *platform = &nds_platform_default()->threads;
    if (threads > 4u) threads = 4u;
    GPU3D_BAND_HEADER(base)->threads = (uint8_t)threads;
    for (unsigned i = 1; i < threads; ++i) {
        gpu3d_band_header_t *hdr = GPU3D_BAND_HEADER(base + i * recon_block_stride);
        platform->mutex_lock(hdr->mutex);
        hdr->threads = (uint8_t)threads;
        hdr->start = GPU3D_BAND_COMPOSE_WORK;
        platform->cond_signal(hdr->cond);
        platform->mutex_unlock(hdr->mutex);
    }
    gpu3d_raster_band_compose_worker(base);
    for (unsigned i = 1; i < threads; ++i) {
        gpu3d_band_header_t *hdr = GPU3D_BAND_HEADER(base + i * recon_block_stride);
        platform->mutex_lock(hdr->mutex_done);
        while (hdr->done == 0)
            platform->cond_wait(hdr->cond_done, hdr->mutex_done);
        hdr->done = 0;
        platform->mutex_unlock(hdr->mutex_done);
    }
}

static gpu_t *pending_raster_gpu;
static unsigned pending_raster_threads;
static unsigned pending_raster_scale;
static int pending_raster_edge_enabled;

/* Pantallas de solo sprites (resumen, cajas, combate): todos los poligonos son rectangulos 2D alineados.
 * Ahi no hay grietas que tapar, y el relleno de huecos pintaba las zonas transparentes de los sprites (lineas y
 * manchas negras solo en alta resolucion). */
static int recon_frame_sprites;

static int recon_only_rects(const gpu3d_polygon_list_t *list, const gpu3d_bank_vertex_t *ent)
{
    for (uint32_t i = 0; i < list->count; i++) {
        const gpu3d_polygon_t *o = &list->polygon[i];
        const uint32_t n = o->vertex_count & 0xfu;
        if (n < 2u) continue;
        if (n != 4u) return 0;
        const gpu3d_bank_vertex_t *v = &ent[o->first_vertex];
        for (unsigned k = 1; k < 4u; k++) {
            if (v[k].w != v[0].w) return 0;          /* con perspectiva: 3D de verdad */
        }
        for (unsigned k = 0; k < 4u; k++) {          /* cada lado, horizontal o vertical */
            const gpu3d_bank_vertex_t *a = &v[k], *b = &v[(k + 1u) & 3u];
            if (a->x != b->x && a->y != b->y) return 0;
        }
    }
    return 1;
}

static void finish_hires_raster(gpu_t *gpu, unsigned threads, int edge_enabled)
{
    const nds_platform_threads_t *platform = &nds_platform_default()->threads;
    int (*mtx_lock)(void *) = platform->mutex_lock;
    int (*mtx_unlock)(void *) = platform->mutex_unlock;
    int (*cnd_wait)(void *, void *) = platform->cond_wait;
    unsigned char *machine = (unsigned char *)gpu;
    gpu3d_raster_t *state = &gpu->raster;
    unsigned char *C0 = recon_ctx3d_base(machine);
    const unsigned long BLK = recon_block_stride;
    gpu3d_raster_band_pending_process(C0);
    if (threads >= 2) {
        for (uint64_t i = 1; i != threads; i++) {
            gpu3d_band_header_t *p = GPU3D_BAND_HEADER(C0 + i * BLK);
            mtx_lock(p->mutex_done);
            if (p->done == 0) {
                do { cnd_wait(p->cond_done, p->mutex_done); } while (p->done == 0);
            }
            p->done = 0;
            mtx_unlock(p->mutex_done);
        }
    }
    int boundaries_composed = gpu3d_raster_band_compose_end(gpu);
    if (boundaries_composed) {
        unsigned count = threads > 4u ? 4u : threads;
        for (unsigned i = 0; i < count; ++i)
            GPU3D_BAND_HEADER(C0 + i * BLK)->threads = (uint8_t)count;
    }
    uint32_t end = state->disp3dcnt;
    if ((end & 0x20) && (edge_enabled < 0 ? *(uint32_t *)((unsigned char *)gpu->vram.config + 1180) == 0 : edge_enabled)) {
        uint32_t k = (end >> 6) & 3;

        if (k < 2)       gpu3d_raster_band_flush_scaled(gpu);
        else if (k == 2) {
            if (!boundaries_composed) {
                if (threads > 1u && recon_scale_3d > 2u && state->frame_front
                    && recon_tables_base(machine) != gpu->frame[0])
                    compose_bands_parallel(C0, threads);
                else
                    gpu3d_raster_band_compose_block_pairs(gpu);
            }
        }
        else             gpu3d_raster_band_pair_compose(gpu);

        recon_pass++;

        recon_native_read();
        if (recon_scale_3d > 2u && !recon_native) recon_reduce_hires(machine, state);
    if (!recon_frame_sprites) recon_crack_fill(state);
#if RECON_RENDER_LOG
        dg_frame_end(state);
#endif
        return;
    }

    recon_native_read();
    if (recon_scale_3d > 2u && !recon_native) recon_reduce_hires(machine, state);
    if (!recon_frame_sprites) recon_crack_fill(state);
#if RECON_RENDER_LOG
    dg_frame_end(state);
#endif
    return;
}

static int dispatch_hires_raster(gpu_t *gpu, uint32_t mode, int defer) {
    nds_trace_3d_dispatch();

    int (*mtx_lock)(void *)   = nds_platform_default()->threads.mutex_lock;
    int (*mtx_unlock)(void *) = nds_platform_default()->threads.mutex_unlock;
    int (*cnd_signal)(void *) = nds_platform_default()->threads.cond_signal;

    unsigned char *machine = (unsigned char *)gpu;
    gpu3d_t *g3 = GPU3D_OF(gpu);
    gpu3d_raster_t *state = &gpu->raster;
    { void recon_scale_3d_read(void); recon_scale_3d_read(); }
    unsigned char *buf = recon_buf3d_front(machine);

    uint32_t mark = (state->disp3dcnt >> 8) & 0xff;
    gpu3d_texture_cache_t *ctx = g3->texture_cache;

    uint32_t has = 0;
    if (mark & 0x40)
        has = ((uint16_t)(ctx->dirty_pending[0] >> 16) != 0);

    uint32_t pend = gpu3d_raster_texture_cache_purge_dirty(ctx);

    unsigned char *g = (unsigned char *)gpu->vram.config;
    unsigned char *dest;

    if (*(uint32_t *)(g + 1128) != 0) {
        if (state->frame_back == buf) {
            dest = recon_buf3d_back(machine);
            state->frame_front = dest;
        } else {
            state->frame_front = buf;
            dest = buf;
        }
    } else {
        uint32_t v = g3->disp3dcnt;
        if (!recon_ov_edge) v &= ~0x20u;   /* prueba: sin marcado de bordes */
        state->disp3dcnt = v;
        state->alpha_test_ref = (v & 4) ? g3->alpha_test_ref : 0;
        dest = state->frame_front;

        if (dest == 0 && recon_scale_3d > 2u) {
            dest = recon_buf3d_front(machine);
            state->frame_front = dest;
        }
    }


    if (mode == 0 && ((pend | has) != 0 || g3->render_dirty != 0)) {

        state->frame_last = dest;
        recon_scale_render_tag = recon_scale_3d;

        uint64_t which = (uint64_t)g3->bank ^ 1u;
        recon_which_3d = (unsigned)which;
        g3->render_dirty = 0;

        uint32_t sel = state->disp3dcnt & 0xff;
        gpu3d_polygon_list_t *a = &g3->opaque[which];
        gpu3d_polygon_list_t *b = &g3->translucent[which];

        unsigned char *C0 = recon_ctx3d_base(machine);
        const unsigned long BLK = recon_block_stride;
        gpu3d_band_header_t *boss_hdr = GPU3D_BAND_HEADER(C0);
        gpu3d_bank_vertex_t *com = g3->vertex_bank[which].vertex;

        recon_bands_set();
        if (RECON_BANDS != 12u
            && recon_threads_3d(*(uint32_t *)((unsigned char *)gpu->vram.config + 1168)) < 2u) {
            recon_bands_3d = 12u; recon_band_rows = 192u * recon_scale_3d / 12u; }
        if (sel & 0x80)
            gpu3d_raster_block_summarize_and_delta(g3, buf);

        gpu3d_raster_band_bucket_classify_by_depth_hires(
            g3, recon_buckets(machine, 0), a, com, 0);
        gpu3d_raster_band_bucket_classify_hires(
            g3, recon_buckets(machine, 1), b, com, 1);
        recon_frame_sprites = recon_only_rects(a, com) && recon_only_rects(b, com);

        g = (unsigned char *)gpu->vram.config;
        uint32_t batch = *(uint32_t *)(g + 1180);
        boss_hdr->pass = (uint8_t)batch;
        unsigned requested = *(uint32_t *)(g + 1168);
        unsigned threads = recon_threads_3d(requested);
        if (recon_ov_threads > 0) threads = (unsigned)recon_ov_threads > recon_threads_created ? (unsigned)recon_threads_created : (unsigned)recon_ov_threads;
        static __thread unsigned parallel_draws;
        static __thread uint32_t previous_draw;
        static __thread int previous_draw_slow;
        uint64_t raster_start = 0;
        unsigned budget = 0;
        if (threads > 2u && recon_scale_3d == 2u && RECON_BANDS == 12u
            && recon_dynamic_share()) {
            if (requested > 4u) {
                uint64_t frame_budget = raster_frame_budget();
                uint32_t frame = (uint32_t)(frame_budget >> 32);
                budget = (uint32_t)frame_budget;
                if (frame - previous_draw == 2u) budget *= 2u;
                previous_draw = frame;
            }
            if (budget && !parallel_draws) {
                threads = 1u;
                raster_start = time_monotonic_microseconds();
            } else {
                if (parallel_draws) parallel_draws--;
                if (defer) {
                    unsigned occupied = 0;
                    for (unsigned band = 0; band < 12u && occupied < 4u; ++band)
                        occupied += (gpu->bucket[0][band].count | gpu->bucket[1][band].count) != 0;
                    if (occupied < 4u) threads = 2u;
                }
            }
        }

        int deferred = defer && recon_ov_defer && threads > 1u && recon_scale_3d >= 2u
            && (state->disp3dcnt & 0x4000u) == 0u;

#if RECON_RENDER_LOG
        {   /* DIAGNOSTICO 3D: una linea cada vez que cambia la configuracion de dibujado + resumen cada 600 cuadros */
            static unsigned long frames, changes, last_sig_set;
            static unsigned long last_sig, th1, thN, defd, fr_trn, max_trn, max_opq, fr_edge;
            static unsigned logged;
            unsigned long sig = ((unsigned long)recon_scale_3d) | ((unsigned long)recon_bands_3d << 4)
                | ((unsigned long)threads << 12) | ((unsigned long)requested << 18)
                | ((unsigned long)deferred << 24) | ((unsigned long)(recon_native ? 1u : 0u) << 25)
                | ((unsigned long)(recon_dynamic_share() ? 1u : 0u) << 26)
                | ((unsigned long)(budget ? 1u : 0u) << 27) | ((unsigned long)(sel & 0xffu) << 28)
                | ((unsigned long)(batch ? 1u : 0u) << 40);
            frames++;
            {   unsigned long to = 0, tt = 0;
                for (unsigned bb = 0; bb < GPU3D_BANDS; ++bb) { to += gpu->bucket[0][bb].count; tt += gpu->bucket[1][bb].count; }
                if (tt) fr_trn++;
                if (tt > max_trn) max_trn = tt;
                if (to > max_opq) max_opq = to;
                if (sel & 0x20u) fr_edge++;
            }
            {   dg_cur_valid = 1; memset(&dg_cur, 0, sizeof dg_cur);
                uint64_t now = time_monotonic_microseconds();
                dg_fog_color = g3->fog_color; dg_fog_off = g3->fog_offset; dg_fog_disp = (unsigned)state->disp3dcnt;
                dg_cur.n = frames; dg_cur.us = now; dg_last_us = now; dg_cur.scale = recon_scale_3d; dg_cur.threads = threads;
                dg_cur.disp = (unsigned)state->disp3dcnt; dg_cur.defer = (unsigned)defer;
                dg_cur.hires_cfg = *(uint32_t *)((unsigned char *)gpu->vram.config + 1184);
                for (unsigned bb = 0; bb < GPU3D_BANDS; ++bb) {
                    dg_cur.cnt[bb] = gpu->bucket[0][bb].count + gpu->bucket[1][bb].count;
                    dg_cur.opq += gpu->bucket[0][bb].count; dg_cur.trn += gpu->bucket[1][bb].count; }
            }
            if (threads > 1u) thN++; else th1++;
            if (deferred) defd++;
            if (!last_sig_set || sig != last_sig) {
                if (last_sig_set) changes++;
                last_sig = sig; last_sig_set = 1;
                if (logged < 400u) {
                    logged++;
                    __android_log_print(4, "reconDS3D",
                        "cfg frame=%lu scale=%u bands=%u/rows=%u threads=%u (pedidos=%u creados=%u) deferred=%d native=%d "
                        "hires_cfg=%u dynamic=%d budget=%u disp3dcnt=%02x alpha_ref=%u batch=%u defer=%d bucket_opq=%u bucket_trn=%u",
                        frames, recon_scale_3d, recon_bands_3d, recon_band_rows, threads, requested,
                        (unsigned)recon_threads_created, deferred, (int)recon_native, *(uint32_t *)((unsigned char *)gpu->vram.config + 1184), recon_dynamic_share(), budget,
                        (unsigned)(state->disp3dcnt & 0xffffu), (unsigned)state->alpha_test_ref, batch, defer,
                        (unsigned)(gpu->bucket[0][0].count + gpu->bucket[0][11].count),
                        (unsigned)(gpu->bucket[1][0].count + gpu->bucket[1][11].count));
                }
            }
            if (frames % 300ul == 0ul)
                __android_log_print(4, "reconDS3D",
                    "resumen frames=%lu cambios_de_config=%lu cuadros_1hilo=%lu cuadros_multihilo=%lu cuadros_deferred=%lu "
                    "cuadros_con_translucidos=%lu max_entradas_translucidas=%lu max_entradas_opacas=%lu cuadros_con_borde=%lu "
                    "scale=%u bands=%u test_no_dynamic=%d force12=%d",
                    frames, changes, th1, thN, defd, fr_trn, max_trn, max_opq, fr_edge, recon_scale_3d, recon_bands_3d,
                    (int)RECON_TEST_NO_DYNAMIC_FLAG, (int)RECON_FORCE_12_BANDS_FLAG);
        }
#endif
        gpu3d_raster_band_compose_begin(gpu, deferred && RECON_BANDS != 24u
            && RECON_BANDS > 1u && RECON_BANDS <= RECON_BAND_CAPACITY
            && (sel & 0xe0u) == 0xa0u && batch == 0u && state->frame_front
            && recon_tables_base(machine) != gpu->frame[0]);
        boss_hdr->threads = (uint8_t)threads;
        recon_band_reset();
        recon_band_prioritize(gpu, threads);
        if (threads > 1) {
            gpu3d_band_header_t *w = GPU3D_BAND_HEADER(C0 + BLK);
            uint64_t left = (uint64_t)threads - 2;
            for (;;) {
                w->pass = (uint8_t)batch;
                w->threads = (uint8_t)threads;
                mtx_lock(w->mutex);
                w->start = deferred ? GPU3D_BAND_HIRES_WORK : 1u;
                cnd_signal(w->cond);
                mtx_unlock(w->mutex);
                if (left == 0) break;
                g = (unsigned char *)gpu->vram.config;
                w = (gpu3d_band_header_t *)((unsigned char *)w + BLK);
                left--;
                batch = *(uint32_t *)(g + 1180);
            }
        }
        if (deferred) {
            pending_raster_gpu = gpu;
            pending_raster_threads = threads;
            pending_raster_scale = recon_scale_render_tag;
            pending_raster_edge_enabled = batch == 0u;
            return 1;
        }
        finish_hires_raster(gpu, threads, -1);
        if (raster_start) {
            uint64_t duration = time_monotonic_microseconds() - raster_start;
            if (duration > budget && (previous_draw_slow || duration > 2u * (uint64_t)budget)) {
                parallel_draws = 8u;
                previous_draw_slow = 0;
            } else {
                previous_draw_slow = duration > budget;
            }
        }
        return 0;
    }

    if (*(uint32_t *)(g + 1128) == 0) return 0;
    void *prev = state->frame_last;
    if ((void *)dest == prev) return 0;
    ((void *(*)(void *, const void *, unsigned long))sym_libc_memcpy)(
               dest, prev, recon_buf3d_bytes());

    return 0;
}

void gpu3d_raster_frame_dispatch_hires(gpu_t *gpu, uint32_t mode)
{
    (void)dispatch_hires_raster(gpu, mode, 0);
}

void gpu3d_raster_frame_finish_pending(void)
{
    gpu_t *gpu = pending_raster_gpu;
    if (!gpu) return;
    finish_hires_raster(gpu, pending_raster_threads, pending_raster_edge_enabled);
    recon_scale_commit_output(pending_raster_scale);
    pending_raster_gpu = 0;
}

void gpu3d_raster_frame_begin(gpu_t *gpu, uint32_t mode)
{
    gpu3d_raster_frame_finish_pending();
    uint32_t hires = *(uint32_t *)((unsigned char *)gpu->vram.config + 1184);
    if (hires) {
        if (dispatch_hires_raster(gpu, mode, 1)) return;
    } else {
        gpu3d_raster_frame_dispatch(gpu, mode);
    }
    recon_scale_commit_output(recon_scale_render_tag);
}


unsigned char *gpu3d_raster_scanline_lookup(const gpu_t *ctx, uint32_t idx) {
    const unsigned char *sub = (const unsigned char *)ctx->vram.config;

    uint32_t flag;
    memcpy(&flag, sub + 1128, sizeof(flag));

    unsigned char *table = (flag == 0) ? ctx->raster.frame_front : ctx->raster.frame_back;

    uint32_t row = idx << 9;
    return table + (uint64_t)row * 4;
}

void gpu3d_raster_frame_dispatch_select(gpu_t *gpu, uint32_t mode) {
    uint32_t flag = *(uint32_t *)((unsigned char *)gpu->vram.config + 1184);

    if (flag == 0)
        gpu3d_raster_frame_dispatch(gpu, mode);
    else
        gpu3d_raster_frame_dispatch_hires(gpu, mode);
}

extern void gpu3d_raster_frame_dispatch_6(gpu_t *machine, uint32_t mode) __asm__("gpu3d_raster_frame_dispatch");
extern void gpu3d_raster_frame_dispatch_hires_6(gpu_t *machine, uint32_t mode) __asm__("gpu3d_raster_frame_dispatch_hires");
typedef int  (*fn_mtx)(void *);
typedef int  (*fn_wait)(void *, void *);


void gpu3d_raster_frame_thread_run(void *ctx)
{
    gpu_t *c = (gpu_t *)ctx;
    gpu3d_raster_t *b = &c->raster;
    void *mA = b->mutex_work, *cA = b->cond_work;
    void *mB = b->mutex_done, *cB = b->cond_done;
    void *mP = b->mutex_idle, *cP = b->cond_idle;

    fn_mtx  lock   = nds_platform_default()->threads.mutex_lock;
    fn_mtx  unlock = nds_platform_default()->threads.mutex_unlock;
    fn_mtx  signal = nds_platform_default()->threads.cond_signal;
    fn_wait wait   = nds_platform_default()->threads.cond_wait;

    for (;;) {

        while (rd32((uint8_t *)c->vram.config + 1128) == 0) {
            lock(mP);
            b->frame_idle = 1;
            wait(cP, mP);
            unlock(mP);
        }

        for (;;) {
            b->frame_idle = 0;
            lock(mA);
            while (b->frame_request == 0)
                wait(cA, mA);
            b->frame_request = 0;
            b->frame_busy = 1;
            unlock(mA);

            uint32_t which = b->frame_mode;
            if (rd32((uint8_t *)c->vram.config + 1184) != 0)
                gpu3d_raster_frame_dispatch_hires(c, which);
            else
                gpu3d_raster_frame_dispatch(c, which);

            lock(mB);
            b->frame_busy = 0;
            signal(cB);
            unlock(mB);

            if (rd32((uint8_t *)c->vram.config + 1128) == 0) break;
        }
    }
}
typedef int (*fn_un_arg)(void *);

int gpu3d_raster_frame_thread_submit(void *ctx, uint32_t selector)
{

    gpu_t *c = (gpu_t *)ctx;
    gpu3d_raster_t *r = &c->raster;
    gpu3d_t *g3 = GPU3D_OF(c);
    fn_un_arg signal = nds_platform_default()->threads.cond_signal;
    fn_un_arg lock = nds_platform_default()->threads.mutex_lock;
    fn_un_arg unlock = nds_platform_default()->threads.mutex_unlock;
    uint32_t state;

    if (r->frame_idle != 0)
        signal(r->cond_idle);

    lock(r->mutex_work);

    r->frame_request = 1;
    r->frame_mode = (uint8_t)selector;

    state = g3->disp3dcnt;
    if (!recon_ov_edge) state &= ~0x20u;   /* prueba: sin marcado de bordes */
    r->disp3dcnt = state;
    if ((state & (1u << 2)) == 0)
        state = 0;
    else
        state = g3->alpha_test_ref;
    r->alpha_test_ref = state;

    signal(r->cond_work);

    return unlock(r->mutex_work);
}

typedef int (*fn_mtx_8)(void *);
typedef int (*fn_wait_8)(void *, void *);

int gpu3d_raster_frame_thread_publish(void *ctx)
{

    gpu_t *c = (gpu_t *)ctx;
    gpu3d_raster_t *fb = &c->raster;
    void *mtx = fb->mutex_done;
    void *cnd = fb->cond_done;

    fn_mtx_8  lock   = nds_platform_default()->threads.mutex_lock;
    fn_mtx_8  unlock = nds_platform_default()->threads.mutex_unlock;
    fn_wait_8 wait = nds_platform_default()->threads.cond_wait;

    lock(mtx);

    if (fb->frame_busy == 1) {
        do {
            wait(cnd, mtx);

        } while (fb->frame_busy == 1);
    }

    fb->frame_back = fb->frame_front;
    recon_scale_commit_output(recon_scale_render_tag);

    return unlock(mtx);
}

typedef int  (*fn_mtx_9)(void *);
typedef int  (*fn_wait_9)(void *, void *);
extern void gpu3d_raster_band_draw_dispatch(unsigned char *machine);


void gpu3d_raster_band_thread_run(void *ctx)
{
    uint8_t *c = (uint8_t *)ctx;
    gpu3d_band_header_t *s = GPU3D_BAND_HEADER(c);

    const uint8_t *count = (const uint8_t *)s->gpu->vram.config;

    void *mA = s->mutex, *mB = s->mutex_done;
    void *cA = s->cond, *cB = s->cond_done;

    fn_mtx_9  lock   = nds_platform_default()->threads.mutex_lock;
    fn_mtx_9  unlock = nds_platform_default()->threads.mutex_unlock;
    fn_mtx_9  signal = nds_platform_default()->threads.cond_signal;
    fn_wait_9 wait   = nds_platform_default()->threads.cond_wait;

    lock(mA);
    for (;;) {

        while (s->start == 0)
            wait(cA, mA);

        unsigned work_kind = s->start;
        s->start = 0;
        unlock(mA);

        if (work_kind == GPU3D_BAND_COMPOSE_WORK) gpu3d_raster_band_compose_worker(ctx);
        else if (work_kind == GPU3D_BAND_HIRES_WORK) gpu3d_raster_band_pending_process(ctx);
        else if (rd32(count + 1184) == 0) gpu3d_raster_band_draw_dispatch((unsigned char *)ctx);
        else                         gpu3d_raster_band_pending_process(ctx);

        lock(mB);
        s->done = 1;
        signal(cB);
        unlock(mB);

        lock(mA);

    }
}

static int (*core_create)(void *, void *, void *, void *);
static int (*core_minit)(void *, void *);
static int (*core_cinit)(void *, void *);

long gpu3d_raster_pipeline_init(gpu_t *obj) {
    if (!core_create) {
        core_create = (int (*)(void *, void *, void *, void *))platform_thread_create;
        core_minit  = (int (*)(void *, void *))platform_mutex_init;
        core_cinit  = (int (*)(void *, void *))platform_cond_init;
    }

    uint32_t *t1 = &raster_reciprocal_30[1];
    uint32_t *t2 = &raster_reciprocal_31[1];
    for (uint32_t k = 0; k < RASTER_RECIPROCAL_FILLED; k++) {
        t1[k] = (k + RASTER_RECIPROCAL_30) / (k + 1u);
        t2[k] = (k + RASTER_RECIPROCAL_31) / (k + 1u);
    }

    void *routine = gpu3d_raster_band_thread_run;
    gpu3d_t *common = GPU3D_OF(obj);

    recon_scale_ceiling_read();
    unsigned char *C0 = recon_ctx3d_base((unsigned char *)obj);
    gpu3d_band_header_t *D = GPU3D_BAND_HEADER(C0);
    const unsigned long BLK = recon_block_stride;

    D->index = 0;
    D->gpu = obj;
    D->gpu3d = common;
    {
        gpu3d_band_header_t *A = (gpu3d_band_header_t *)(obj->band_context[0] + GPU3D_BAND_HEADER_OFFSET);
        A->gpu = obj;
        A->gpu3d = common;
    }

    const int nw = (recon_scale_ceiling > 2u) ? (int)RECON_HIRES_THREADS - 1 : 3;
    for (int i = 0; i < nw; i++) {
        gpu3d_band_header_t *c = GPU3D_BAND_HEADER(C0 + (unsigned long)(i + 1) * BLK);
        unsigned char *a = C0 + (unsigned long)(i + 1) * BLK;
        c->gpu = obj;
        c->gpu3d = common;
        c->index = (unsigned char)(i + 1);

        core_minit(c->mutex, 0);
        core_minit(c->mutex_done, 0);
        core_cinit(c->cond, 0);
        core_cinit(c->cond_done, 0);

        c->start = 0;
        c->done = 0;

        core_create(&c->thread, 0, routine, a);
    }

    recon_threads_created = (unsigned)nw + 1u;

    core_minit(obj->raster.mutex_work, 0);
    core_minit(obj->raster.mutex_done, 0);
    core_minit(obj->raster.mutex_idle, 0);
    core_cinit(obj->raster.cond_work, 0);
    core_cinit(obj->raster.cond_done, 0);
    core_cinit(obj->raster.cond_idle, 0);

    obj->raster.frame_request = 0;
    obj->raster.frame_busy = 0;
    obj->raster.frame_idle = 0;

    return core_create(raster_frame_thread, 0, gpu3d_raster_frame_thread_run, obj);
}



void gpu3d_raster_plane_box_average(void *param_1, const void *param_2)
{

    uint8_t *dest = (uint8_t *)param_1;
    const uint8_t *origin = (const uint8_t *)param_2;
    uintptr_t d = (uintptr_t)dest;
    uintptr_t s = (uintptr_t)origin;
    const uint32_t mask = UINT32_C(0x1f3f3f3f);
    uint32_t i;

    if (s + UINT64_C(0x1000) <= d || d + UINT64_C(0x400) <= s) {
        for (i = 0; i != 0x400u; i += 0x20u) {
            uint32_t a0 = rd32(origin + i + 0u);
            uint32_t a1 = rd32(origin + i + 4u);
            uint32_t a2 = rd32(origin + i + 8u);
            uint32_t a3 = rd32(origin + i + 12u);
            uint32_t a4 = rd32(origin + i + 16u);
            uint32_t a5 = rd32(origin + i + 20u);
            uint32_t a6 = rd32(origin + i + 24u);
            uint32_t a7 = rd32(origin + i + 28u);
            uint32_t b0 = rd32(origin + i + 0x400u);
            uint32_t b1 = rd32(origin + i + 0x404u);
            uint32_t b2 = rd32(origin + i + 0x408u);
            uint32_t b3 = rd32(origin + i + 0x40cu);
            uint32_t b4 = rd32(origin + i + 0x410u);
            uint32_t b5 = rd32(origin + i + 0x414u);
            uint32_t b6 = rd32(origin + i + 0x418u);
            uint32_t b7 = rd32(origin + i + 0x41cu);
            uint32_t c0 = rd32(origin + i + 0x800u);
            uint32_t c1 = rd32(origin + i + 0x804u);
            uint32_t c2 = rd32(origin + i + 0x808u);
            uint32_t c3 = rd32(origin + i + 0x80cu);
            uint32_t c4 = rd32(origin + i + 0x810u);
            uint32_t c5 = rd32(origin + i + 0x814u);
            uint32_t c6 = rd32(origin + i + 0x818u);
            uint32_t c7 = rd32(origin + i + 0x81cu);
            uint32_t e0 = rd32(origin + i + 0xc00u);
            uint32_t e1 = rd32(origin + i + 0xc04u);
            uint32_t e2 = rd32(origin + i + 0xc08u);
            uint32_t e3 = rd32(origin + i + 0xc0cu);
            uint32_t e4 = rd32(origin + i + 0xc10u);
            uint32_t e5 = rd32(origin + i + 0xc14u);
            uint32_t e6 = rd32(origin + i + 0xc18u);
            uint32_t e7 = rd32(origin + i + 0xc1cu);

            a0 = ((a0 + b0 + c0 + e0) >> 2) & mask;
            a1 = ((a1 + b1 + c1 + e1) >> 2) & mask;
            a2 = ((a2 + b2 + c2 + e2) >> 2) & mask;
            a3 = ((a3 + b3 + c3 + e3) >> 2) & mask;
            a4 = ((a4 + b4 + c4 + e4) >> 2) & mask;
            a5 = ((a5 + b5 + c5 + e5) >> 2) & mask;
            a6 = ((a6 + b6 + c6 + e6) >> 2) & mask;
            a7 = ((a7 + b7 + c7 + e7) >> 2) & mask;

            wr32(dest + i + 0u, a0);
            wr32(dest + i + 4u, a1);
            wr32(dest + i + 8u, a2);
            wr32(dest + i + 12u, a3);
            wr32(dest + i + 16u, a4);
            wr32(dest + i + 20u, a5);
            wr32(dest + i + 24u, a6);
            wr32(dest + i + 28u, a7);
        }
    } else {
        for (i = 0; i != 0x400u; i += 4u) {
            uint32_t sum = rd32(origin + i);
            sum += rd32(origin + i + 0x400u);
            sum += rd32(origin + i + 0x800u);
            sum += rd32(origin + i + 0xc00u);
            wr32(dest + i, (sum >> 2) & mask);
        }
    }
}

#define OFF_FLAGA     0x4a0
#define OFF_FLAGB     0x468

void *gpu3d_raster_scanline_lookup_filtered(gpu_t *param_1, int param_2)
{

    gpu_t *p1 = param_1;
    unsigned char *c2 = (unsigned char *)p1->vram.config;

    uint32_t flagA, flagB;
    memcpy(&flagA, c2 + OFF_FLAGA, sizeof(flagA));
    memcpy(&flagB, c2 + OFF_FLAGB, sizeof(flagB));

    uint32_t p2 = (uint32_t)param_2;
    unsigned char *table = (flagB == 0) ? p1->raster.frame_front : p1->raster.frame_back;

    if (flagA == 0) {

        uint32_t idx = p2 << 8;
        uint64_t byteoff = (uint64_t)idx << 2;
        return table + byteoff;
    }

    recon_native_read();
    unsigned nn = 4u;
    if (recon_native && recon_scale_out > 2u)
        nn = recon_scale_out * recon_scale_out;
    uint32_t idx = p2 * (256u * nn);
    uint64_t byteoff = (uint64_t)idx << 2;
    unsigned char *puVar6 = table + byteoff;

    if (flagA & 1u) {

        return puVar6;
    }

    unsigned char *dst = raster_downsample_line;

    for (uint32_t i = 0; i < 0x400u; i += 4) {
        uint32_t acc[64];
        for (unsigned k = 0; k < nn; k++)
            memcpy(&acc[k], puVar6 + i + (unsigned long)k * 1024u, 4);
        unsigned n = nn;
        while (n > 1u) {
            for (unsigned k = 0; k + 3u < n; k += 4u) {
                uint32_t sum = acc[k + 1] + acc[k];
                sum = sum + acc[k + 2];
                sum = sum + acc[k + 3];
                acc[k / 4u] = (sum >> 2) & 0x1f3f3f3fu;
            }
            n /= 4u;
        }
        memcpy(dst + i, &acc[0], 4);
    }

    return dst;
}
#undef OFF_FLAGA
#undef OFF_FLAGB

static void *(*core_memset)(void *, int, size_t);

void gpu3d_raster_double_buffer_init(unsigned char *base) {
    if (!core_memset)
        core_memset = (void *(*)(void *, int, size_t))sym_libc_memset;

    unsigned char *arena = base;
    gpu3d_raster_t *desc = &((gpu_t *)arena)->raster;
    recon_scale_align_ceiling();
    unsigned long  size   = recon_buf3d_bytes();
    unsigned char *b0    = recon_buf3d_front(arena);
    unsigned char *b1    = recon_buf3d_back(arena);

    core_memset(b0, 0, size);
    core_memset(b1, 0, size);

    desc->frame_back = b1;
    desc->frame_last = b0;
    desc->frame_front = b0;
}
