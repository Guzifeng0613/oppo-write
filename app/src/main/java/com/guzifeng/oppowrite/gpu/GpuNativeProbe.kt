package com.guzifeng.oppowrite.gpu

/** JNI 原生探针入口（底层库 libgpuprobe.so 随 APK 打包，支持 arm64-v8a 与 x86_64）。 */
object GpuNativeProbe {
    private val loadError: String? = try {
        System.loadLibrary("gpuprobe")
        null
    } catch (t: Throwable) {
        t.message ?: t.javaClass.simpleName
    }

    fun isNativeAvailable(): Boolean = loadError == null

    fun nativeErrorMessage(): String = loadError ?: ""

    /** 探测系统原厂 Vulkan（libvulkan.so），返回 JSON 字符串。 */
    fun probeSystemVulkanSafe(): String {
        if (loadError != null) return "{\"ok\":false,\"error\":\"native 库未加载：$loadError\"}"
        return try {
            nativeProbeSystemVulkan()
        } catch (t: Throwable) {
            "{\"ok\":false,\"error\":\"探针异常：${t.message?.replace("\"", "'") ?: "unknown"}\"}"
        }
    }

    /** 直接 dlopen 自定义 Turnip ICD 并通过 vk_icdGetInstanceProcAddr 枚举 GPU，返回 JSON 字符串。 */
    fun probeIcdSafe(soPath: String, nativeLibDir: String): String {
        if (loadError != null) return "{\"ok\":false,\"error\":\"native 库未加载：$loadError\"}"
        return try {
            nativeProbeIcd(soPath, nativeLibDir)
        } catch (t: Throwable) {
            "{\"ok\":false,\"error\":\"驱动加载自检抛出异常：${(t.message ?: t.javaClass.simpleName).replace("\"", "'")}\"}"
        }
    }

    @JvmStatic external fun nativeProbeSystemVulkan(): String
    @JvmStatic external fun nativeProbeIcd(soPath: String, nativeLibDir: String): String
}
