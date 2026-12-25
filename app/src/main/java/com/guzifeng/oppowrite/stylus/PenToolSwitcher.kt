package com.guzifeng.oppowrite.stylus

import com.guzifeng.oppowrite.data.ToolMode

/** 笔具状态与双击循环切换器（由 feat/stylus-ink 实现）。 */
class PenToolSwitcher(
    initialMode: ToolMode = ToolMode.PEN,
    private val onModeChanged: (ToolMode) -> Unit
) {
    @Volatile
    var currentMode: ToolMode = initialMode
        private set

    fun setMode(mode: ToolMode, notify: Boolean = true) {
        currentMode = mode
        if (notify) onModeChanged(mode)
    }

    /** 双击切笔：圆珠笔 -> 橡皮 -> 圆珠笔（PEN <-> ERASER）。 */
    fun onDoubleClick() {
        val next = if (currentMode == ToolMode.ERASER) ToolMode.PEN else ToolMode.ERASER
        setMode(next)
    }

    fun cyclePenColorsIfEnabled(): Boolean = false
}
