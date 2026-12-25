package com.guzifeng.oppowrite.util

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 真机异常黑匣子：捕获未处理崩溃堆栈写入本地日志文件，便于用户在 OPPO Pad 真机上一键查看/反馈精确堆栈。
 * 不拦截系统原有崩溃处理流程（写完后照常交给系统默认 handler）。
 */
object CrashLogger {
    private const val TAG = "InkIndexCrash"
    private const val DIR_NAME = "crash_logs"
    private const val MAX_LOG_FILES = 12

    @Volatile
    private var installed = false

    @Volatile
    var lastCaughtThrowableText: String? = null
        private set

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val appCtx = context.applicationContext
            val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    record(appCtx, thread, throwable)
                } catch (_: Throwable) {}
                try {
                    defaultHandler?.uncaughtException(thread, throwable)
                } catch (_: Throwable) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
        }
    }

    fun record(context: Context, thread: Thread, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val body = buildString {
            appendLine("时间: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA).format(Date())}")
            appendLine("线程: ${thread.name}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), 设备: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("------------------------------------------------")
            append(sw.toString())
        }
        lastCaughtThrowableText = body
        Log.e(TAG, body)
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val ts = System.currentTimeMillis()
        File(dir, "crash_$ts.txt").writeText(body, Charsets.UTF_8)
        trimOldLogs(dir)
    }

    fun listCrashLogs(context: Context): List<File> {
        val dir = File(context.filesDir, DIR_NAME)
        return (dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
    }

    fun latestLogText(context: Context): String? {
        val latest = listCrashLogs(context).firstOrNull()
        return try {
            latest?.readText(Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    fun clearLogs(context: Context) {
        val dir = File(context.filesDir, DIR_NAME)
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        lastCaughtThrowableText = null
    }

    private fun trimOldLogs(dir: File) {
        runCatching {
            val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
            if (files.size > MAX_LOG_FILES) {
                files.drop(MAX_LOG_FILES).forEach { it.delete() }
            }
        }
    }
}
