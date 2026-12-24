/* libdrastic_cpu.so (arm64-v8a): DraSticJNI.getCpuType() -> CPU_TYPE_ARMv8a (3),
 * which makes DraSticJNI load "drastic_arm64". */
#include <jni.h>

JNIEXPORT jint JNICALL
Java_com_dsemu_drastic_DraSticJNI_getCpuType(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    return 3;
}
