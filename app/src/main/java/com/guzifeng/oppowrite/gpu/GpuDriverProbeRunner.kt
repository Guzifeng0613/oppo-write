package com.guzifeng.oppowrite.gpu

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class DriverProbeOutcome(
    val verified: Boolean,           // Vulkan 实例成功创建且枚举到 GPU 物理设备
    val blockedByBreaker: Boolean,   // 是否触发了崩溃熔断保护
    val title: String,
    val detail: String
)

/** 主进程侧的驱动自检协调器：通过一次性独立子进程 :gpuprobe 执行 native 加载，永不危及阅读器主进程。 */
object GpuDriverProbeRunner {

    suspend fun probeIsolated(
        context: Context,
        item: InstalledDriver,
        timeoutMs: Long = 20000L
    ): DriverProbeOutcome = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val soFile = File(item.soPath)

        // 若该驱动的 .so SHA 已在熔断名单，拒绝再次加载（防止崩溃循环）
        if (GpuDriverStore.isBlockedSha(app, item.realSha256)) {
            return@withContext DriverProbeOutcome(
                verified = false,
                blockedByBreaker = true,
                title = "已被安全熔断保护拦截",
                detail = "这份驱动上次在本机加载时触发了崩溃或超时，已被自动隔离保护。你可以点击「重置保护」重试，或换用其他驱动版本（推荐切回 A8xx 或原厂驱动）。"
            )
        }

        // 非 arm64 原生运行环境（如 x86_64 模拟器）下跳过直接 dlopen arm64 库，直接给出明确判定，避免无谓启动子进程
        val primaryAbi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty()
        if (!primaryAbi.equals("arm64-v8a", ignoreCase = true)) {
            val msg = "当前运行环境主 ABI 为 $primaryAbi（非 arm64-v8a）。Turnip 驱动为 ARM64 架构，已保存到本地私有目录；请在 OPPO Pad 5 Pro 真机上点击「自检」进行 Vulkan 硬件加载验证。"
            GpuDriverStore.updateProbeResult(app, item.key, false, "", "", msg)
            return@withContext DriverProbeOutcome(false, false, "已安装存档（需在真机做硬件自检）", msg)
        }

        val resultFile = File(app.cacheDir, "gpu_probe_result_${item.key}.json")
        resultFile.delete()

        // 同步落盘 pending 标记（即使子进程 native crash，pending 标记也留证）
        GpuDriverStore.setPendingProbeSha(app, item.realSha256)

        val intent = Intent(app, GpuProbeService::class.java).apply {
            putExtra(GpuProbeService.EXTRA_SO_PATH, soFile.absolutePath)
            putExtra(GpuProbeService.EXTRA_RESULT_PATH, resultFile.absolutePath)
        }
        try {
            app.startService(intent)
        } catch (e: Exception) {
            GpuDriverStore.clearPendingProbeSha(app)
            return@withContext DriverProbeOutcome(false, false, "无法启动自检子进程", e.message ?: "startService 失败")
        }

        val start = SystemClock.elapsedRealtime()
        var jsonText: String? = null
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            if (resultFile.isFile && resultFile.length() > 0L) {
                delay(120L)
                jsonText = runCatching { resultFile.readText(Charsets.UTF_8) }.getOrNull()
                if (!jsonText.isNullOrBlank()) break
            }
            delay(150L)
        }

        if (jsonText.isNullOrBlank()) {
            // 超时未返回：子进程大概率在驱动内部 native 崩溃或死循环 -> 杀子进程 + 触发熔断
            killProbeProcess(app)
            GpuDriverStore.clearPendingProbeSha(app)
            GpuDriverStore.markBlockedSha(app, item.realSha256)
            val msg = "自检子进程在 ${timeoutMs / 1000} 秒内未返回结果（可能驱动内部崩溃或被系统终止），已自动终止子进程并将该驱动加入熔断隔离名单。阅读器主进程未受影响。"
            GpuDriverStore.updateProbeResult(app, item.key, false, "", "", msg)
            return@withContext DriverProbeOutcome(false, true, "自检超时，已自动熔断保护", msg)
        }

        resultFile.delete()
        GpuDriverStore.clearPendingProbeSha(app)
        val obj = runCatching { JSONObject(jsonText) }.getOrNull()
        if (obj != null && obj.optBoolean("ok", false)) {
            val devName = obj.optString("deviceName", "未知 GPU")
            val apiVer = obj.optString("apiVersion", "")
            val drvVer = obj.optString("driverVersion", "")
            val extCnt = obj.optInt("extensionCount", 0)
            val extFlags = buildList {
                if (obj.optBoolean("extAhb")) add("AHB")
                if (obj.optBoolean("extDmabuf")) add("dmabuf")
                if (obj.optBoolean("extMemFd")) add("memfd")
            }.joinToString(" / ").ifEmpty { "基础扩展集" }
            val entryType = obj.optString("entryType", "icd_gipa")
            val entryLabel = if (entryType == "hwvulkan_hmi") "HMI HAL 模块加载" else "ICD GIPA 直接加载"
            val devCreated = obj.optBoolean("deviceCreated", false)
            val devCreateInfo = if (devCreated) "逻辑设备 VkDevice 创建成功 ✓" else "VkDevice 创建返回 ${obj.optInt("deviceCreateResult", -999)}（仅枚举通过）"
            GpuDriverStore.resetBreakerForSha(app, item.realSha256)
            val summary = "真机自检通过（$entryLabel）：$devName · Vulkan $apiVer · $drvVer · $devCreateInfo · 扩展 $extCnt 项（$extFlags）"
            GpuDriverStore.updateProbeResult(app, item.key, devCreated, devName, apiVer, summary)
            DriverProbeOutcome(devCreated, false, if (devCreated) "✓ 真机驱动加载与设备初始化成功：$devName" else "驱动已识别 GPU，但逻辑设备初始化未通过", summary)
        } else {
            val err = obj?.optString("error", "未知自检错误") ?: "自检返回结果无法解析"
            val stage = obj?.optString("stage", "")
            val detail = "子进程安全返回（未发生崩溃）：[$stage] $err。常见原因：该变体与当前设备内核 KGSL 接口版本不匹配。建议换用同页面其他变体，或切回系统原厂驱动。"
            GpuDriverStore.updateProbeResult(app, item.key, false, "", "", "自检未通过：$err")
            DriverProbeOutcome(false, false, "驱动加载自检未通过（主进程安全）", detail)
        }
    }

    private fun killProbeProcess(context: Context) {
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val targetProc = context.packageName + ":gpuprobe"
            for (p in am.runningAppProcesses ?: emptyList()) {
                if (p.processName == targetProc) Process.killProcess(p.pid)
            }
        } catch (_: Throwable) {
        }
    }
}
