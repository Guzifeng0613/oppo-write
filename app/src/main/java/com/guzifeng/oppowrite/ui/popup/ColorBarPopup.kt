package com.guzifeng.oppowrite.ui.popup

import android.graphics.Rect
import android.view.View

/** 荧光笔松手后弹出的选色条（由 feat/notes-translate 实现）。 */
class ColorBarPopup(private val anchorView: View) {
    companion object {
        /** 预设荧光色：黄（默认）/ 绿 / 蓝 / 粉 / 紫 */
        val PALETTE: List<Int> = listOf(
            0xFFFFD54F.toInt(), 0xFF80DE80.toInt(), 0xFF80D8FF.toInt(), 0xFFFF80AB.toInt(), 0xFFB39DDB.toInt()
        )
        val COLOR_NAMES = listOf("柠檬黄", "薄荷绿", "天空蓝", "樱花粉", "薰衣草紫")
    }

    private var showing = false
    fun show(anchorScreenRect: Rect, onPick: (Int) -> Unit) { showing = true }
    fun dismiss() { showing = false }
    fun isShowing(): Boolean = showing
}
