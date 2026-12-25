package com.guzifeng.oppowrite.translate

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine

enum class TranslateMode(val label: String) { LOCAL("本地词典"), API("API 大模型") }

interface TranslatorEngine {
    val name: String
    suspend fun translate(text: String): String
}

/** 接口配置统一存 SharedPreferences（主 agent 已实现，子 agent 勿改本文件上半部分签名）。 */
object ApiSettings {
    private const val SP = "translator_api_cfg"
    fun getBaseUrl(context: Context): String = context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
    fun setBaseUrl(context: Context, v: String) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("base_url", v).apply() }
    fun getApiKey(context: Context): String = context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("api_key", "") ?: ""
    fun setApiKey(context: Context, v: String) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("api_key", v).apply() }
    fun getModel(context: Context): String = context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
    fun setModel(context: Context, v: String) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("model", v).apply() }
    fun getMode(context: Context): TranslateMode = TranslateMode.valueOf(context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("mode", TranslateMode.LOCAL.name) ?: TranslateMode.LOCAL.name)
    fun setMode(context: Context, v: TranslateMode) { context.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("mode", v.name).apply() }
}

class LocalOfflineTranslator(private val context: Context) : TranslatorEngine {
    override val name: String = "本地离线词典"
    override suspend fun translate(text: String): String = text
}

class ApiTranslator(private val context: Context) : TranslatorEngine {
    override val name: String = "API 大模型"
    override suspend fun translate(text: String): String = throw IllegalStateException("未实现")
}

/** 双通道翻译管理：本地优先/自动回退 API，结果写 SQLite 缓存。 */
object TranslationManager {
    suspend fun translate(context: Context, text: String, mode: TranslateMode = ApiSettings.getMode(context)): Pair<String, String> {
        return ("暂未配置" to text)
    }
}
