package com.guzifeng.oppowrite.gpu

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/** 设备 SoC / GPU 渲染器 / 页大小 / 原厂 Vulkan 实时探针。 */
object GpuDeviceProbe {

    @Volatile
    private var cachedProfileRef = AtomicReference<GpuDeviceProfile?>(null)

    /** 规则内存缓存（在线清单拉取成功后更新，下次重新探测时立即按最新规则推荐）。 */
    @Volatile
    var latestDeviceRules: DriverCatalogLogic.DeviceRules = DriverCatalogLogic.DeviceRules()

    fun hostPageSize(): Long {
        return try {
            val v = Os.sysconf(OsConstants._SC_PAGESIZE)
            if (v >= 4096L) v else 4096L
        } catch (_: Throwable) {
            4096L
        }
    }

    /** 实时探测本机 GPU（EGL 离屏 pbuffer，用完即释放）。 */
    fun probe(context: Context, forceRefresh: Boolean = false): GpuDeviceProfile {
        if (!forceRefresh) cachedProfileRef.get()?.let { return it }

        val (glRenderer, glVendor, glVersion) = probeEglRenderer()
        val abis = Build.SUPPORTED_ABIS?.toList() ?: listOf(Build.CPU_ABI)
        val isArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) } && !isRunningTranslatedX86(abis)
        val socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.orEmpty() else ""
        val socMfr = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.orEmpty() else ""
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        val isOneUi = detectOneUi()

        val (recVariant, reason) = DriverCatalogLogic.recommendVariant(
            latestDeviceRules, isArm64, glRenderer, socModel, manufacturer, brand, isOneUi
        )
        val supportedTurnip = isArm64 && recVariant.isNotEmpty() &&
            (glRenderer.contains("adreno", ignoreCase = true) || socModel.isNotEmpty())

        val sysVkJson = GpuNativeProbe.probeSystemVulkanSafe()
        val sysVkObj = runCatching { JSONObject(sysVkJson) }.getOrNull()
        val sysVkOk = sysVkObj?.optBoolean("ok", false) ?: false
        val sysVkDev = sysVkObj?.optString("deviceName", "") ?: ""
        val sysVkApi = sysVkObj?.optString("apiVersion", "") ?: ""

        val profile = GpuDeviceProfile(
            deviceModel = Build.MODEL.orEmpty(),
            deviceBrand = "$brand / $manufacturer",
            socModel = socModel.ifEmpty { Build.HARDWARE.orEmpty() },
            gpuRenderer = glRenderer.ifEmpty { "未获取到（可能为无界面环境）" },
            gpuVendor = glVendor,
            gpuVersion = glVersion,
            abis = abis,
            isArm64 = isArm64,
            pageSizeBytes = hostPageSize(),
            recommendedVariant = recVariant,
            recommendReason = reason + (if (socMfr.isNotBlank() && !reason.contains(socMfr)) "" else ""),
            supportedTurnip = supportedTurnip,
            sysVulkanOk = sysVkOk,
            sysVulkanDeviceName = sysVkDev,
            sysVulkanApiVersion = sysVkApi
        )
        cachedProfileRef.set(profile)
        return profile
    }

    private fun isRunningTranslatedX86(abis: List<String>): Boolean {
        // 如果进程主 ABI 是 x86_64（例如模拟器上 APP 按 x86_64 运行），则不能当 arm64 原生加载器使用
        val primary = abis.firstOrNull() ?: ""
        return primary.startsWith("x86")
    }

    private fun probeEglRenderer(): Triple<String, String, String> {
        var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var surf: EGLSurface = EGL14.EGL_NO_SURFACE
        var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
        var r = ""
        var v = ""
        var ver = ""
        try {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val verArr = IntArray(2)
            if (dpy != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(dpy, verArr, 0, verArr, 1)) {
                val cfgAttr = intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_NONE
                )
                val cfgs = arrayOfNulls<EGLConfig>(1)
                val n = IntArray(1)
                if (EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfgs, 0, 1, n, 0) && n[0] > 0) {
                    ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
                    surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
                    if (ctx != EGL14.EGL_NO_CONTEXT && surf != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) {
                        r = GLES20.glGetString(GLES20.GL_RENDERER)?.trim().orEmpty()
                        v = GLES20.glGetString(GLES20.GL_VENDOR)?.trim().orEmpty()
                        ver = GLES20.glGetString(GLES20.GL_VERSION)?.trim().orEmpty()
                        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching {
                if (dpy != EGL14.EGL_NO_DISPLAY) {
                    if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                    if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                    EGL14.eglTerminate(dpy)
                }
            }
        }
        return Triple(r, v, ver)
    }

    private fun detectOneUi(): Boolean {
        return try {
            val cls = Class.forName("android.os.SystemProperties")
            val m = cls.getMethod("get", String::class.java, String::class.java)
            val v = m.invoke(null, "ro.build.version.oneui", "") as String
            v.toIntOrNull() ?: 0 > 0
        } catch (_: Throwable) {
            false
        }
    }
}
