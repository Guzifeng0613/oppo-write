package com.guzifeng.oppowrite.ui.popup

import android.content.Context
import android.graphics.RectF
import android.view.View
import com.guzifeng.oppowrite.translate.TranslateMode

/** 翻译结果小浮窗（由 feat/notes-translate 实现）：显示原文、译文、引擎标签，可切换本地/API。 */
class TranslatePopup(
    context: Context,
    private val hostView: View,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onModeChanged(mode: TranslateMode)
        fun onDismissed()
    }

    fun showLoading(originalText: String, anchorInHost: RectF) {}
    fun showResult(originalText: String, translated: String, engineLabel: String) {}
    fun showError(originalText: String, message: String) {}
    fun dismiss() {}
    fun isShowing(): Boolean = false
}
