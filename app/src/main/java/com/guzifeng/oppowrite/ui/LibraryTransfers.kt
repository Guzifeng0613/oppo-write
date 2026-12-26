package com.guzifeng.oppowrite.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ProgressBar
import android.widget.Toast
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** SAF owns the destination. The app needs no broad storage permission. */
internal class LibraryTransfers(
    private val activity: Activity, private val host: View, private val scope: CoroutineScope,
    private val beforeRestore: () -> Unit, private val refresh: (Boolean) -> Unit
) {
    companion object {
        private const val EXPORT = 4105
        private const val RESTORE = 4106
    }

    private var progress: ReadingPreferences? = null

    private fun pick(export: Boolean) {
        val intent = Intent(if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = LibraryArchive.MIME
            if (export) putExtra(Intent.EXTRA_TITLE, "墨迹文库-${LocalDate.now()}.zip")
            else putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        runCatching { activity.startActivityForResult(intent, if (export) EXPORT else RESTORE) }
            .onFailure { Toast.makeText(activity, "无法打开文件选择器", Toast.LENGTH_SHORT).show() }
    }

    fun open() {
        val panel = ReadingPreferences(activity, host, "备份与还原", 520)
        panel.section("整库备份")
        panel.action("导出全部内容", "ZIP") { panel.dismiss(); pick(true) }
        panel.action("还原备份", "选择 ZIP") { panel.dismiss(); pick(false) }
        panel.statusNote("包含 PDF、题录、目录、标签、关联、荧光、手写、文字、图片、术语和回收站。备份未加密，请保存在可信位置。")
        panel.section("本地快照 · 保留 7 天")
        val status = panel.statusNote("正在读取快照…")
        panel.show()
        scope.launch {
            try {
                val snapshots = withContext(WorkThreads.io) { LibrarySnapshots.list(activity) }
                if (!panel.isShowing) return@launch
                status.text = if (snapshots.isEmpty()) "添加文献后每日自动保存，打开应用时会补做当天快照。"
                    else "点击日期还原。还原前会自动保留当前文库。"
                for (item in snapshots) {
                    val type = if (item.beforeRestore) "还原前" else "每日"
                    panel.action("${item.date}  ·  $type", Formatter.formatFileSize(activity, item.file.length())) {
                        panel.dismiss()
                        confirmRestore("${item.date} $type 快照") { LibraryArchive.restore(activity, item.file) }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                status.text = "暂时无法读取本地快照"
            }
        }
    }

    fun handle(code: Int, uri: Uri): Boolean {
        when (code) {
            EXPORT -> transfer(false) { LibraryArchive.export(activity, uri) }
            RESTORE -> confirmRestore("所选备份") { LibraryArchive.restore(activity, uri) }
            else -> return false
        }
        return true
    }

    private fun confirmRestore(source: String, read: () -> LibraryArchive.Summary) {
        host.confirmLibraryAction("还原文库？",
            "将用${source}替换整个文库。当前内容会先保存为本地快照，保留 7 天。校验失败时保留原文库。",
            "确认还原") { transfer(true, read) }
    }

    private fun transfer(restore: Boolean, operation: () -> LibraryArchive.Summary) {
        if (progress != null) return
        if (restore) beforeRestore()
        val verb = if (restore) "还原" else "导出"
        val dialog = ReadingPreferences(activity, host, "正在$verb", 390)
        dialog.content(activity.line().apply {
            addView(ProgressBar(activity), activity.px(35), activity.px(35))
            addView(activity.caption("正在处理文献和批注，请稍候…", 14f, Glass.muted).apply {
                setPadding(activity.px(14), activity.px(16), 0, activity.px(16))
            }, flexWidth(WRAP_CONTENT))
        })
        dialog.lockWhileWorking()
        progress = dialog
        dialog.show()
        scope.launch {
            var success = false
            val message = try {
                val result = withContext(WorkThreads.storage) { operation() }
                success = true
                "${result.papers} 篇文献、${result.notes} 条批注、${result.images} 张图片"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val reason = (error as? IllegalArgumentException)?.message?.takeIf { s -> s.any { it in '一'..'龥' } }
                reason ?: if (restore) "请检查 ZIP 是否完整以及可用空间。原文库已保留。" else "请检查可用空间、文件和目录写入权限。"
            } finally {
                dialog.dismiss()
                progress = null
            }
            if (restore) refresh(success)
            val result = ReadingPreferences(activity, host, verb + if (success) "完成" else "失败", 420)
            result.content(activity.caption(message, 15f).apply { setPadding(12, 24, 12, 24) })
            result.show()
        }
    }
}
