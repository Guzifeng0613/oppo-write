/* Android JNI 薄桥接：仅运行在隔离进程 :gpuprobe 中调用 gpuprobe_core。 */
#include <jni.h>
#include <stdlib.h>
#include "gpuprobe_core.h"

JNIEXPORT jstring JNICALL
Java_com_guzifeng_oppowrite_gpu_GpuNativeProbe_nativeProbeSystemVulkan(JNIEnv *env, jclass cls) {
    (void)cls;
    char *buf = (char *)calloc(1, 8192);
    gpuprobe_system_vulkan(buf, 8192);
    jstring s = (*env)->NewStringUTF(env, buf);
    free(buf);
    return s;
}

JNIEXPORT jstring JNICALL
Java_com_guzifeng_oppowrite_gpu_GpuNativeProbe_nativeProbeIcd(JNIEnv *env, jclass cls, jstring soPathJ, jstring nativeLibDirJ) {
    (void)cls;
    const char *soPath = (*env)->GetStringUTFChars(env, soPathJ, NULL);
    const char *nativeLibDir = nativeLibDirJ ? (*env)->GetStringUTFChars(env, nativeLibDirJ, NULL) : NULL;
    char *out = (char *)calloc(1, 8192);
    gpuprobe_custom_driver(soPath, nativeLibDir, out, 8192);
    (*env)->ReleaseStringUTFChars(env, soPathJ, soPath);
    if (nativeLibDir) (*env)->ReleaseStringUTFChars(env, nativeLibDirJ, nativeLibDir);
    jstring s = (*env)->NewStringUTF(env, out);
    free(out);
    return s;
}
