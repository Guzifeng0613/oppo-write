package com.guzifeng.oppowrite.translate.qwenmt

import android.content.Context

/** 翻译引擎模式：Qwen-MT 在线 API 或腾讯混元本地离线模型 */
enum class TranslationEngineMode { QWEN_MT, HYMT_LOCAL }

object QwenMtConfig {
    private const val PREFS = "qwen_mt_prefs"
    private const val KEY_ENGINE_MODE = "engine_mode"
    private const val KEY_MODEL = "model"
    private const val KEY_TERMS_ENABLED = "terms_enabled"
    private const val KEY_TM_ENABLED = "tm_enabled"
    private const val KEY_DOMAIN_ENABLED = "domain_enabled"
    private const val KEY_PAPER_CONTEXT_ENABLED = "paper_context_enabled"
    private const val KEY_LOCAL_ENHANCE_ENABLED = "local_enhance_enabled"

    const val DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    const val MODEL_FLASH = "qwen-mt-flash"
    const val MODEL_PLUS = "qwen-mt-plus"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getEngineMode(context: Context): TranslationEngineMode =
        if (prefs(context).getString(KEY_ENGINE_MODE, null) == TranslationEngineMode.QWEN_MT.name)
            TranslationEngineMode.QWEN_MT else TranslationEngineMode.HYMT_LOCAL

    fun setEngineMode(context: Context, mode: TranslationEngineMode) {
        prefs(context).edit().putString(KEY_ENGINE_MODE, mode.name).apply()
    }

    fun getModel(context: Context): String =
        (prefs(context).getString(KEY_MODEL, MODEL_FLASH) ?: MODEL_FLASH).trim().ifBlank { MODEL_FLASH }

    fun setModel(context: Context, model: String) {
        prefs(context).edit().putString(KEY_MODEL, model.trim().ifBlank { MODEL_FLASH }).apply()
    }

    fun isTermsEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_TERMS_ENABLED, true)
    fun setTermsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TERMS_ENABLED, enabled).apply()
    }

    fun isTmEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_TM_ENABLED, false)
    fun setTmEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TM_ENABLED, enabled).apply()
    }

    fun isDomainEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_DOMAIN_ENABLED, true)
    fun isPaperContextEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_PAPER_CONTEXT_ENABLED, false)
    fun isLocalEnhanceEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_LOCAL_ENHANCE_ENABLED, true)
    fun setLocalEnhanceEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCAL_ENHANCE_ENABLED, enabled).apply()
    }
    fun setPaperContextEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAPER_CONTEXT_ENABLED, enabled).apply()
    }
    fun setDomainEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DOMAIN_ENABLED, enabled).apply()
    }

    fun displayLabel(context: Context): String = when (getEngineMode(context)) {
        TranslationEngineMode.QWEN_MT -> "Qwen-MT"
        TranslationEngineMode.HYMT_LOCAL -> "混元本地"
    }

    fun engineBadgeLabel(model: String): String = when {
        model.startsWith(MODEL_PLUS) -> "Qwen-MT · plus"
        model.startsWith(MODEL_FLASH) -> "Qwen-MT · flash"
        else -> "Qwen-MT"
    }
}
