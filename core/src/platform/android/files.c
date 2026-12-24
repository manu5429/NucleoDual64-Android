#include <stdlib.h>
#include <stdint.h>
#include <dlfcn.h>
#include "hires_runtime.h"
#include "blob_symbols.h"
#include <stddef.h>
#include <string.h>
#include "frontend/frontend.h"
#include <jni.h>
#include "mem_access.h"
#include <sys/stat.h>

static void (*core_free)(void *);

static void free_core(void *p) {
    if (!core_free) core_free = (void (*)(void *))sym_libc_free;
    core_free(p);
}

void files_descriptor_free(void **obj) {
    free_core(obj[0]);
    free_core(obj[2]);
    free_core(obj);
}

static void *(*core_malloc)(size_t);
static char *(*core_strdup)(const char *);

static void *slot(void *env, int n) {
    void **table = *(void ***)env;
    return table[n];
}

extern int __android_log_print(int, const char *, const char *, ...);

/* rate-limited note in the Android log (the file layer is called many times per second while a game runs) */
static void files_note(const char *fmt, const char *a, const char *b) {
    static int left = 40;
    if (left <= 0) return;
    left--;
    __android_log_print(5, "cartfw", fmt, a != 0 ? a : "(null)", b != 0 ? b : "(null)");
}

/* ---- carpeta fija de BIOS y firmware ----------------------------------------------------------------
 * Los BIOS y el firmware viven en Android/data/<app>/files/firmware/ (la app la indica con nativeSetFirmwareDir),
 * fuera de la carpeta de datos de DraStic: si el usuario mueve esa carpeta, la app base copia su contenido a la
 * nueva y estos archivos quedaban a medias o desfasados. Aqui se redirigen solo estos nombres; todo lo demas sigue
 * pasando por la capa de archivos de la app. */
static char g_fw_dir[400];

void files_set_firmware_dir(const char *dir) {
    size_t n = dir != 0 ? strlen(dir) : 0;
    if (n == 0 || n >= sizeof g_fw_dir) { g_fw_dir[0] = 0; return; }
    memcpy(g_fw_dir, dir, n + 1);
    while (n > 1 && g_fw_dir[n - 1] == '/') g_fw_dir[--n] = 0;
}

static int fw_is_managed(const char *name) {
    static const char *const names[] = {
        "nds_bios_arm7.bin", "nds_bios_arm9.bin", "nds_firmware.bin",
        "nds_firmware_boot.bin", "nds_firmware_boot.sync"
    };
    for (size_t i = 0; i < sizeof names / sizeof names[0]; i++)
        if (strcmp(names[i], name) == 0) return 1;
    return 0;
}

/* returns a ready result (path, fd=-1) when the file is one of the managed ones and has to come from / go to the
 * fixed folder; 0 to let the normal layer handle it */
static void *fw_redirect(const char *arg0, const char *arg1) {
    if (g_fw_dir[0] == 0 || arg0 == 0 || arg1 == 0) return 0;
    const char *base = strrchr(arg0, '/');
    base = base != 0 ? base + 1 : arg0;
    if (!fw_is_managed(base)) return 0;

    char path[480];
    size_t dl = strlen(g_fw_dir), bl = strlen(base);
    if (dl + 1 + bl + 1 > sizeof path) return 0;
    memcpy(path, g_fw_dir, dl);
    path[dl] = '/';
    memcpy(path + dl + 1, base, bl + 1);

    int write = strchr(arg1, 'w') != 0 || strchr(arg1, 'a') != 0 || strchr(arg1, '+') != 0;
    if (!write) {
        struct stat st;
        static int (*fw_stat)(const char *, void *);
        if (!fw_stat) fw_stat = (int (*)(const char *, void *))sym_libc_stat;
        /* reading: only when it is really there; otherwise the old location still works (installs from before) */
        if (fw_stat(path, &st) != 0) return 0;
    }
    static int noted;
    if (noted < 12) {
        noted++;
        __android_log_print(4, "cartfw", "carpeta fija: %s %s -> %s", write ? "escritura" : "lectura", base, path);
    }
    unsigned char *r = (unsigned char *)core_malloc(24);
    if (r == 0) return 0;
    *(void **)(r + 0) = core_strdup(path);
    *(uint32_t *)(r + 8) = (uint32_t)-1;
    *(void **)(r + 16) = 0;
    return r;
}

void *files_jni_call_static_method_build_result(const char *arg0, const char *arg1) {
    if (!core_malloc) {
        core_malloc = (void *(*)(size_t))sym_libc_malloc;
        core_strdup = (char *(*)(const char *))sym_libc_strdup;
    }
    {
        void *fixed = fw_redirect(arg0, arg1);
        if (fixed != 0) return fixed;
    }
    void **slot_vm = &FRONTEND->jni.vm;
    void **fields    = &FRONTEND->jni.core_method_a;
    void **class_ref  = &FRONTEND->jni.files_class;

    void *vm = *slot_vm;
    void *env = 0;
    int lo_hook = 0;

    {
        int (*get)(void *, void **, int) =
            (int (*)(void *, void **, int))slot(vm, 6);
        int rc = get(vm, &env, 0x10006);

        if (rc == -2) {
            void *vm2 = *slot_vm;
            int (*hook)(void *, void **, void *) =
                (int (*)(void *, void **, void *))slot(vm2, 4);
            hook(vm2, &env, 0);
            lo_hook = 1;
        }
    }

    void *(*new_str)(void *, const char *) = (void *(*)(void *, const char *))slot(env, 167);
    void *s0 = new_str(env, arg0);
    void *s1 = new_str(env, arg1);

    void *(*call)(void *, void *, void *, void *, void *) =
        (void *(*)(void *, void *, void *, void *, void *))slot(env, 114);
    void *obj = call(env, class_ref[0], class_ref[1], s0, s1);

    /* The Java file layer can throw (folder moved, permission lost, document gone). A pending Java exception makes
     * the next JNI call abort the process (SIGABRT), so it is always cleared here and the open is reported as failed. */
    {
        JNIEnv *je = (JNIEnv *)env;
        if ((*je)->ExceptionCheck(je)) {
            (*je)->ExceptionClear(je);
            files_note("la capa de archivos de Java lanzo una excepcion: path=%s modo=%s", arg0, arg1);
            obj = 0;
        }
    }

    void *res = 0;
    if (obj != 0) {
        void *(*field_obj)(void *, void *, void *) =
            (void *(*)(void *, void *, void *))slot(env, 95);
        void *(*open_str)(void *, void *, void *) =
            (void *(*)(void *, void *, void *))slot(env, 169);
        int  (*field_int)(void *, void *, void *) =
            (int (*)(void *, void *, void *))slot(env, 100);
        void (*close_str)(void *, void *, void *) =
            (void (*)(void *, void *, void *))slot(env, 170);

        void *j0 = field_obj(env, obj, fields[0]);
        void *c0 = j0 != 0 ? open_str(env, j0, 0) : 0;
        int   n1 = field_int(env, obj, fields[1]);
        void *j2 = field_obj(env, obj, fields[2]);
        void *c2 = j2 != 0 ? open_str(env, j2, 0) : 0;

        /* neither a usable path nor a descriptor: nothing to open (strdup(NULL) / fopen(NULL) would crash) */
        if (c0 != 0 || n1 >= 0) {
            unsigned char *r = (unsigned char *)core_malloc(24);
            *(void **)(r + 0)  = c0 != 0 ? core_strdup((const char *)c0) : 0;
            *(uint32_t *)(r + 8) = (uint32_t)n1;
            *(void **)(r + 16) = c2 != 0 ? core_strdup((const char *)c2) : 0;
            res = r;
        } else {
            files_note("la capa de archivos de Java no dio ruta ni descriptor: path=%s modo=%s", arg0, arg1);
        }

        if (c2 != 0) close_str(env, j2, c2);
        if (c0 != 0) close_str(env, j0, c0);

        void (*release)(void *, void *) = (void (*)(void *, void *))slot(env, 23);
        release(env, obj);

        {
            JNIEnv *je = (JNIEnv *)env;
            if ((*je)->ExceptionCheck(je)) {
                (*je)->ExceptionClear(je);
                files_note("excepcion de Java al leer el resultado de archivo: path=%s modo=%s", arg0, arg1);
            }
        }
    }

    void (*release)(void *, void *) = (void (*)(void *, void *))slot(env, 23);
    release(env, s1);
    release(env, s0);

    if (lo_hook) {
        void *vm2 = *slot_vm;
        void (*unhook)(void *) = (void (*)(void *))slot(vm2, 5);
        unhook(vm2);
    }
    return res;
}


uint32_t files_jni_env_invoke_and_release(const char *arg0, const char *arg1)
{

    JNIEnv *local = 0;
    JavaVM *root = FRONTEND->jni.vm;
    int32_t state = (*root)->GetEnv(root, (void **)&local, 0x10006u);
    JNIEnv *ctx = state == -2 ? 0 : local;
    uint32_t tmp = ctx == 0;

    if (tmp) {
        root = FRONTEND->jni.vm;
        (*root)->AttachCurrentThread(root, &local, 0);
        ctx = local;
    }

    jstring first = (*ctx)->NewStringUTF(ctx, arg0);
    jstring second = (*ctx)->NewStringUTF(ctx, arg1);
    jclass value1 = FRONTEND->jni.files_class;
    jmethodID value2 = FRONTEND->jni.files_method_b;
    jboolean result = (*ctx)->CallStaticBooleanMethod(
        ctx, value1, value2, first, second);
    if ((*ctx)->ExceptionCheck(ctx)) {
        (*ctx)->ExceptionClear(ctx); /* a pending exception would abort the process on the next JNI call */
        result = 0;
        files_note("excepcion de Java en la capa de archivos: path=%s modo=%s", arg0, arg1);
    }

    (*ctx)->DeleteLocalRef(ctx, first);
    (*ctx)->DeleteLocalRef(ctx, second);

    if (tmp) {
        root = FRONTEND->jni.vm;
        (*root)->DetachCurrentThread(root);
    }

    return result == 0;
}



uint32_t files_jni_env_invoke_alternate(void *arg)
{

    JavaVM *manager = FRONTEND->jni.vm;
    JNIEnv *obj = 0;

    int32_t state = (*manager)->GetEnv(manager, (void **)&obj, 0x10006u);

    if (state == -2)
        obj = 0;

    uint32_t alternate = (obj == 0);
    if (alternate) {

        manager = FRONTEND->jni.vm;
        (*manager)->AttachCurrentThread(manager, &obj, 0);
    }

    jstring resource = (*obj)->NewStringUTF(obj, arg);

    jboolean result = (*obj)->CallStaticBooleanMethod(obj, FRONTEND->jni.files_class,
                                                      FRONTEND->jni.files_method_b, resource);
    if ((*obj)->ExceptionCheck(obj)) {
        (*obj)->ExceptionClear(obj);
        result = 0;
        files_note("excepcion de Java en la capa de archivos: path=%s modo=%s", (const char *)arg, "");
    }

    (*obj)->DeleteLocalRef(obj, resource);

    if (alternate) {

        manager = FRONTEND->jni.vm;
        (*manager)->DetachCurrentThread(manager);
    }

    return result == 0;
}

