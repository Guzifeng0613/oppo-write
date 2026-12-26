package com.guzifeng.oppowrite.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import com.guzifeng.oppowrite.translate.qwenmt.QwenKey
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig as Config
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore as Terms
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtTranslator
import com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode
import kotlinx.coroutines.*

/** Same native settings panel from the library and from the reader. */
internal class TranslationSettings(
    private val host: View,
    private val scope: CoroutineScope,
    private val onEngineChanged: () -> Unit
) {
    private val context: Context get() = host.context
    private var active: ReadingPreferences? = null

    fun close() {
        active?.dismiss()
        active = null
    }

    fun open() {
        close()
        val panel = ReadingPreferences(context, host, "翻译设置")
        active = panel
        val onlineMode = TranslationEngineMode.QWEN_MT
        panel.section("引擎")
        panel.statusNote("默认使用混元本地翻译。开启在线翻译后，选中的文字和启用的辅助内容会发送至阿里云百炼，可能产生费用。")
        panel.toggle("使用 Qwen-MT 在线翻译", Config.getEngineMode(context) == onlineMode) {
            Config.setEngineMode(context, if (it) onlineMode else TranslationEngineMode.HYMT_LOCAL)
            onEngineChanged()
        }
        panel.section("翻译辅助")
        panel.toggle("匹配术语", Config.isTermsEnabled(context)) { Config.setTermsEnabled(context, it) }
        panel.action("自定义术语", "${Terms.getCustomTerms(context).size} 条") { terms() }
        panel.toggle("混元本地增强", Config.isLocalEnhanceEnabled(context)) { Config.setLocalEnhanceEnabled(context, it) }
        panel.toggle("结合论文标题、摘要与上下文", Config.isPaperContextEnabled(context)) {
            Config.setPaperContextEnabled(context, it)
        }
        panel.toggle("在线翻译参考同篇译文", Config.isTmEnabled(context)) { Config.setTmEnabled(context, it) }
        panel.toggle("在线翻译使用学科提示", Config.isDomainEnabled(context)) { Config.setDomainEnabled(context, it) }
        panel.section("阿里云百炼 · 译为中文")
        lateinit var model: TextView
        model = panel.action("模型", Config.getModel(context)) {
            val next = if (Config.getModel(context) == Config.MODEL_FLASH) Config.MODEL_PLUS else Config.MODEL_FLASH
            Config.setModel(context, next)
            model.text = next
        }
        val key = panel.input("API Key", "", if (QwenKey.exists(context)) "已保存" else "输入密钥", true) {}
        val status = panel.statusNote("密钥只在此设备保存。测试连接会向百炼发送一句示例英文。")
        var job: Job? = null
        fun runAction(start: String, task: suspend () -> String) {
            if (job?.isActive == true) return
            status.text = start
            job = scope.launch {
                try {
                    status.text = task()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status.text = "操作失败，请检查设备密钥存储、网络或百炼配置。"
                }
            }
        }
        panel.action("保存密钥") {
            val value = key.text.toString().trim()
            if (value.isEmpty()) status.text = "请先输入密钥"
            else runAction("正在保存…") {
                withContext(Dispatchers.IO) { QwenKey.save(context, value) }
                key.text.clear()
                key.hint = "已保存"
                "已保存。点「重新翻译」可重试上次的选区。"
            }
        }
        panel.action("测试连接") {
            val value = key.text.toString().trim()
            if (value.isBlank() && !QwenKey.exists(context)) status.text = "请先输入密钥"
            else runAction("正在连接百炼…") {
                val credential = if (value.isNotEmpty()) value else withContext(Dispatchers.IO) { QwenKey.read(context) }
                QwenMtTranslator.translateWith(Config.DEFAULT_BASE_URL, credential, Config.getModel(context),
                    "The model improves translation quality.")
                "连接成功"
            }
        }
        panel.action("移除密钥") {
            runAction("正在移除…") {
                withContext(Dispatchers.IO) { QwenKey.clear(context) }
                key.text.clear()
                key.hint = "输入密钥"
                "已移除"
            }
        }
        panel.setOnDismissListener { job?.cancel(); key.text.clear() }
        panel.show()
    }

    private fun terms() {
        close()
        val panel = ReadingPreferences(context, host, "自定义术语")
        active = panel
        panel.section("术语对")
        val source = panel.input("原词", "", "如 attention") {}
        val target = panel.input("固定译法", "", "如 注意力") {}
        panel.action("添加或更新") {
            val src = source.text.toString().trim()
            val dst = target.text.toString().trim()
            when {
                src.isBlank() -> source.error = "请填写原词"
                dst.isBlank() -> target.error = "请填写译法"
                else -> {
                    Terms.addOrUpdateTerms(context, listOf(src to dst))
                    terms()
                }
            }
        }
        panel.action("返回翻译设置") { open() }
        panel.section("已添加术语 · 点按移除")
        Terms.getCustomTerms(context).forEach { (src, dst) ->
            panel.action(src, dst) {
                Terms.removeTerm(context, src)
                terms()
            }
        }
        panel.show()
    }
}
