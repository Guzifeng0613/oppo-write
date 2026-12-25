package com.guzifeng.oppowrite.stylus

import android.content.Context
import android.view.KeyEvent
import com.guzifeng.oppowrite.data.ToolMode

/**
 * 笔具状态与双击切换器：双击笔身在 PEN（圆珠笔）与 ERASER（橡皮）间切换。
 * 复用 OppoDoubleClickReceiver / OppoPencilDoubleTap，无震动、无额外权限 SDK。
 */
class PenToolSwitcher(
    initialMode: ToolMode = ToolMode.PEN,
    private val onModeChanged: (ToolMode) -> Unit
) {
    @Volatile
    var currentMode: ToolMode = initialMode
        private set

    var penColors: IntArray = intArrayOf(0xFF1F2937.toInt(), 0xFFDC2626.toInt(), 0xFF2563EB.toInt())
    var colorCycleEnabled: Boolean = true
    var penColorIndex: Int = 0
        private set

    val currentPenColor: Int
        get() = penColors[penColorIndex.coerceIn(0, (penColors.size - 1).coerceAtLeast(0))]

    private var receiver: OppoDoubleClickReceiver? = null
    private var receiverContext: Context? = null

    fun setMode(mode: ToolMode, notify: Boolean = true) {
        currentMode = mode
        if (notify) onModeChanged(mode)
    }

    /** 双击切笔：圆珠笔 -> 橡皮 -> 圆珠笔（PEN <-> ERASER）。 */
    fun onDoubleClick() {
        val next = if (currentMode == ToolMode.ERASER) ToolMode.PEN else ToolMode.ERASER
        setMode(next)
    }

    fun cyclePenColorsIfEnabled(): Boolean {
        if (!colorCycleEnabled || penColors.isEmpty()) return false
        penColorIndex = (penColorIndex + 1) % penColors.size
        return true
    }

    private var lastKeyToggleAtMs: Long = 0L

    /** KeyEvent 718 兜底：独立使用 uptimeMillis 防抖，返回 true 表示事件已消费。 */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != OppoPencilDoubleTap.KEYCODE_PENCIL_DOUBLE_CLICK) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastKeyToggleAtMs >= 350L) {
                lastKeyToggleAtMs = now
                onDoubleClick()
            }
        }
        return true
    }

    /** 注册系统笔身双击广播；重复调用安全。 */
    fun attach(context: Context) {
        if (receiver != null) return
        val appContext = context.applicationContext ?: context
        val r = OppoDoubleClickReceiver { onDoubleClick() }
        try {
            r.register(appContext)
            receiver = r
            receiverContext = appContext
        } catch (_: Throwable) {
            // 非 OPPO/未预装 ipemanager 的设备忽略注册失败，KeyEvent 兜底仍可用。
        }
    }

    fun detach() {
        val r = receiver ?: return
        try {
            receiverContext?.let { r.unregister(it) }
        } catch (_: Throwable) {
            // ignore
        } finally {
            receiver = null
            receiverContext = null
        }
    }
}
