#include "hires_runtime.h"

#ifndef RECON_FORCE_12_BANDS
#define RECON_FORCE_12_BANDS 0
#endif

#ifndef RECON_BANDS_DEFAULT
#define RECON_BANDS_DEFAULT 24u
#endif

static unsigned recon_app_n;
static int recon_app_nat, recon_app_present;

int recon_app_scale(unsigned *n, int *native)
{
    *n = recon_app_n;
    *native = recon_app_nat;
    return recon_app_present;
}

/* PRUEBA 2 (parpadeo de manchas/lineas en 3D de alta resolucion): con escala 2 el motor reparte hilos segun el tiempo
   de cada cuadro (workers.c: presupuesto, prioridad de bandas), asi que el camino cambia de un cuadro a otro.
   RECON_TEST_NO_DYNAMIC=1 lo desactiva para que el camino sea siempre el mismo. Poner =0 para el comportamiento original. */
#ifndef RECON_TEST_NO_DYNAMIC
#define RECON_TEST_NO_DYNAMIC 1
#endif
extern int recon_ov_dynamic;
__attribute__((weak)) int recon_dynamic_share(void)
{
    if (recon_ov_dynamic >= 0) return recon_ov_dynamic ? recon_scale_3d > 1u : 0;
    return RECON_TEST_NO_DYNAMIC ? 0 : recon_scale_3d > 1u;
}

__attribute__((weak)) void recon_bands_set(void)
{
    unsigned height = 192u * recon_scale_3d;
    /* PRUEBA (manchas en niveles de agua con 3D de alta resolucion): siempre 12 bandas, igual que el camino de 1 hilo
       (workers.c ya lo usa con escala > 2). Poner -DRECON_FORCE_12_BANDS=0 para volver al reparto original. */
    unsigned b = (!RECON_FORCE_12_BANDS && recon_scale_3d > 2u) ? (unsigned)RECON_BANDS_DEFAULT : 12u;
    if (b == 24u) {
        for (unsigned bands = 32u; bands <= RECON_BAND_CAPACITY; bands += 16u) {
            unsigned rows = height / bands;
            unsigned tag_bytes = rows * RECON_3D_WIDTH;
            if (tag_bytes < 0x4000u) tag_bytes = 0x4000u;
            if (height % bands == 0u && rows % 8u == 0u
                && tag_bytes % RECON_3D_WIDTH == 0u
                && tag_bytes + rows / 8u <= RECON_PLANE2_SIZE)
                b = bands;
        }
    }
    recon_bands_3d = b;
    recon_band_rows = height / b;
}

extern int __android_log_print(int, const char *, const char *, ...);

void recon_set_scale(unsigned n, int native)
{
    __android_log_print(4, "reconDS3D", "recon_set_scale(n=%u, native=%d) desde la app; test_no_dynamic=%d force12=%d",
                        n, native, (int)RECON_TEST_NO_DYNAMIC, (int)RECON_FORCE_12_BANDS);
    recon_app_n = n; recon_app_nat = native ? 1 : 0; recon_app_present = 1;
}

__attribute__((weak)) void recon_scale_3d_apply(void)
{
    if (recon_scale_3d_loaded) return;
    if (!recon_app_present) return;
    if (recon_app_n >= 2u && recon_app_n <= 8u) recon_scale_3d = recon_app_n;
    recon_scale_ceiling_set(recon_scale_3d);
    recon_bands_set();
    recon_scale_3d_loaded = 1;
    __android_log_print(4, "reconDS3D", "escala aplicada: scale=%u bands=%u rows=%u", recon_scale_3d, recon_bands_3d, recon_band_rows);
}

__attribute__((weak)) void recon_native_apply(void)
{
    if (recon_native_loaded) return;
    recon_native_loaded = 1;
    recon_native = (recon_app_present && recon_app_nat) ? 1u : 0u;
}
