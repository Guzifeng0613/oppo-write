package com.guzifeng.oppowrite.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.Toast
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.PaperAttachment
import com.guzifeng.oppowrite.util.WorkThreads
import com.guzifeng.oppowrite.zotero.ZoteroImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class ZoteroTransfers(
    private val activity: Activity, private val host: View, private val scope: CoroutineScope,
    private val refresh: () -> Unit
) {
    private companion object {
        const val TREE = 4107
        const val FILE = 4108
        const val ATTACHMENT = 4109
    }

    private var folder = 0L
    private var pendingPaper: String? = null
    private var pendingDigest: String? = null

    fun saveState(state: Bundle) {
        state.putLong("rdfFolder", folder)
        state.putString("rdfDoc", pendingPaper)
        state.putString("rdfFile", pendingDigest)
    }

    fun restoreState(state: Bundle) {
        folder = state.getLong("rdfFolder")
        pendingPaper = state.getString("rdfDoc")
        pendingDigest = state.getString("rdfFile")
    }

    fun open(parent: Long) {
        folder = parent
        val panel = ReadingPreferences(activity, host, "导入 Zotero", 490)
        panel.section("Zotero RDF")
        panel.statusNote("在 Zotero 导出时勾选「导出笔记」和「导出文件」。如需保留 PDF 荧光，请同时导出批注。").setTextColor(Glass.muted)
        panel.action("选择导出文件夹", "含 RDF 和 files") {
            panel.dismiss()
            launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), TREE)
        }
        panel.action("选择 RDF 或 ZIP", "本地文件") {
            panel.dismiss()
            launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }, FILE)
        }
        panel.statusNote("单独选择 RDF 可导入题录、目录和富文本笔记。要一起导入论文和图片，请选整个导出文件夹，或将其压缩成 ZIP。").setTextColor(Glass.muted)
        panel.statusNote((if (parent > 0) "导入到当前目录" else "导入到文库根目录") +
            "，保留原目录层级。已有笔记不会被覆盖。")
        panel.show()
    }

    fun saveAttachment(hash: String, asset: PaperAttachment) {
        pendingPaper = hash
        pendingDigest = asset.digest
        launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            type = asset.type.takeIf { it.contains('/') } ?: "application/octet-stream"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_TITLE, asset.name.substringAfterLast('/').substringAfterLast('\\'))
        }, ATTACHMENT)
    }

    private fun launch(intent: Intent, code: Int) {
        runCatching { activity.startActivityForResult(intent, code) }.onFailure {
            Toast.makeText(activity, "无法打开文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    fun handle(code: Int, uri: Uri): Boolean {
        if (code !in setOf(TREE, FILE, ATTACHMENT)) return false
        val export = code == ATTACHMENT
        val progress = ReadingPreferences(activity, host, if (export) "保存附件" else "正在导入 Zotero", 400)
        val title = activity.caption(if (export) "正在复制附件…" else "正在读取目录和条目信息…", 14f, Glass.muted)
            .apply {
                setPadding(activity.px(6), activity.px(16), activity.px(6), activity.px(16))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        progress.content(title)
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        progress.content(bar)
        progress.lockWhileWorking()
        progress.show()
        scope.launch {
            var success = false
            val message = try {
                val result = withContext(WorkThreads.storage) {
                    if (export) {
                        val info = IndexDatabase.get(activity).getDoc(checkNotNull(pendingPaper))
                        val asset = checkNotNull(info?.metadata?.attachments?.firstOrNull { it.digest == pendingDigest })
                        checkNotNull(activity.contentResolver.openOutputStream(uri, "wt")).use { output ->
                            File(asset.path).inputStream().use { it.copyTo(output) }
                        }
                        asset.name + " 已保存至所选位置。"
                    } else {
                        ZoteroImporter.importUri(activity, uri, code == TREE, folder) { count, total ->
                            if (count == 1 || count == total || count % 10 == 0) bar.post {
                                if (progress.isShowing) {
                                    title.text = "正在处理条目和附件   $count / $total"
                                    bar.isIndeterminate = false
                                    bar.max = total
                                    bar.progress = count
                                }
                            }
                        }.details()
                    }
                }
                success = true
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (export) "保存失败，请检查原文件和目标目录。"
                else (e.message?.takeIf { (e is IllegalArgumentException || e is IllegalStateException) &&
                    it.any { ch -> ch in '一'..'龥' } } ?: "请检查是否为有效的 Zotero RDF、导出文件夹或 ZIP，以及设备可用空间。") +
                    "\n原文库已保留。"
            } finally {
                progress.dismiss()
                if (export) {
                    pendingPaper = null
                    pendingDigest = null
                }
            }
            if (success && !export) refresh()
            ReadingPreferences(activity, host,
                (if (export) "保存" else "Zotero 导入") + if (success) "完成" else "失败", 470).apply {
                content(activity.caption(message, 15f).apply {
                    setLineSpacing(activity.px(3).toFloat(), 1f)
                    setPadding(activity.px(8), activity.px(14), activity.px(8), activity.px(20))
                })
                show()
            }
        }
        return true
    }
}
