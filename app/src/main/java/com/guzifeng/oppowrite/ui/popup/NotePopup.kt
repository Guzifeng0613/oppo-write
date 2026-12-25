package com.guzifeng.oppowrite.ui.popup

import android.content.Context
import android.graphics.RectF
import android.view.View
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.NoteFormat

/** 批注小浮窗（由 feat/notes-translate 实现）：支持文本/富文本/Markdown/图片/手写五种格式。 */
class NotePopup(
    context: Context,
    private val hostView: View,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onSave(index: InkIndex)
        fun onDelete(index: InkIndex)
        fun onTranslateText(text: String)
        fun onDismissed(index: InkIndex)
    }

    private val appContext: Context = context.applicationContext
    private var current: InkIndex? = null

    fun show(index: InkIndex, anchorInHost: RectF) { current = index }
    fun dismiss() { current = null }
    fun isShowing(): Boolean = current != null
}
