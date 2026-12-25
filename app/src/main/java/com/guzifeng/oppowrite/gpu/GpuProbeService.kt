package com.guzifeng.oppowrite.gpu

import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread

/**
 * 独立进程（:gpuprobe）内运行的驱动自检服务。
 * 所有第三方 .so 的 dlopen 与 Vulkan 实例创建都只发生在这个一次性子进程里；
 * 自检完成后主动退出子进程，确保第三方驱动代码不驻留在阅读器内存空间。
 */
class GpuProbeService : Service() {

    companion object {
        const val EXTRA_SO_PATH = "extra_so_path"
        const val EXTRA_RESULT_PATH = "extra_result_path"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val soPath = intent?.getStringExtra(EXTRA_SO_PATH)
        val resultPath = intent?.getStringExtra(EXTRA_RESULT_PATH)
        if (soPath.isNullOrBlank() || resultPath.isNullOrBlank()) {
            stopSelf(startId)
            android.os.Process.killProcess(android.os.Process.myPid())
            return START_NOT_STICKY
        }

        thread(name = "gpu-probe-worker", isDaemon = false) {
            val jsonOut: String = try {
                val raw = GpuNativeProbe.probeIcdSafe(soPath, applicationInfo.nativeLibraryDir ?: "")
                if (raw.startsWith("{")) raw.dropLast(1) + ",\"pid\":${android.os.Process.myPid()},\"process\":\":gpuprobe\"}" else raw
            } catch (t: Throwable) {
                "{\"ok\":false,\"stage\":\"exception\",\"error\":\"自检子进程捕获异常：${(t.message ?: "unknown").replace("\"", "'")}\"}"
            }

            try {
                val rf = File(resultPath)
                rf.parentFile?.mkdirs()
                val tmp = File(rf.parentFile, ".${rf.name}.writing")
                FileOutputStream(tmp).use { fos ->
                    fos.write(jsonOut.toByteArray(StandardCharsets.UTF_8))
                    fos.fd.sync()
                }
                tmp.renameTo(rf)
            } catch (_: Throwable) {
            }
            try { Thread.sleep(120L) } catch (_: Throwable) {}
            stopSelf(startId)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        return START_NOT_STICKY
    }
}
