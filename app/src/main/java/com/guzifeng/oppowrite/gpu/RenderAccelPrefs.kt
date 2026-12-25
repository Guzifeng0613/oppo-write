package com.guzifeng.oppowrite.gpu

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.WindowManager

/** 阅读器自身 GPU 加速开关（持久化于 SharedPreferences，开关立即生效）。 */
object RenderAccelPrefs {
    private const val PREF = "inkindex_render_accel"
    private const val K_OVERLAY_GPU = "overlay_gpu_layer"
    private const val K_HIGH_REFRESH = "high_refresh_rate"
    private const val K_PREFETCH = "neighbor_prefetch"

    private fun sp(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    // 默认关闭整页离屏 LAYER_TYPE_HARDWARE 纹理层：直接走 Android 硬件加速 Canvas 绘制路径最快，
    // 避免长页面或高分辨率下分配整页离屏纹理显存造成展开/切换笔刷卡顿。
    fun isOverlayGpuLayerEnabled(context: Context): Boolean = sp(context).getBoolean(K_OVERLAY_GPU, false)
    fun setOverlayGpuLayerEnabled(context: Context, v: Boolean) { sp(context).edit().putBoolean(K_OVERLAY_GPU, v).apply() }

    fun isHighRefreshEnabled(context: Context): Boolean = sp(context).getBoolean(K_HIGH_REFRESH, true)
    fun setHighRefreshEnabled(context: Context, v: Boolean) { sp(context).edit().putBoolean(K_HIGH_REFRESH, v).apply() }

    fun isPrefetchEnabled(context: Context): Boolean = sp(context).getBoolean(K_PREFETCH, true)
    fun setPrefetchEnabled(context: Context, v: Boolean) { sp(context).edit().putBoolean(K_PREFETCH, v).apply() }

    /** 荧光高亮厚度倍率（相对字高，默认 1.3x，可调范围 0.8x ~ 2.2x）。 */
    fun getHighlightWidthScale(context: Context): Float =
        sp(context).getFloat("highlight_width_scale", 1.3f).coerceIn(0.7f, 2.4f)
    fun setHighlightWidthScale(context: Context, v: Float) {
        sp(context).edit().putFloat("highlight_width_scale", v.coerceIn(0.7f, 2.4f)).apply()
    }

    /**
     * 应用窗口刷新率偏好：开启时选择当前分辨率下屏幕支持的最高刷新率模式（如 OPPO Pad 5 Pro 的 120/144Hz），
     * 返回选中的刷新率 Hz。
     */
    fun applyRefreshRate(activity: Activity): Float {
        val lp: WindowManager.LayoutParams = activity.window.attributes
        if (!isHighRefreshEnabled(activity)) {
            lp.preferredDisplayModeId = 0
            lp.preferredRefreshRate = 0f
            activity.window.attributes = lp
            return currentRefreshRate(activity)
        }
        try {
            val d = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
            val modes = d?.supportedModes ?: emptyArray()
            if (modes.isNotEmpty()) {
                val cur = d?.mode
                val candidates = modes.filter { m ->
                    if (cur == null) true else (m.physicalWidth == cur.physicalWidth && m.physicalHeight == cur.physicalHeight) ||
                        (m.physicalWidth == cur.physicalHeight && m.physicalHeight == cur.physicalWidth)
                }.ifEmpty { modes.toList() }
                val best = candidates.maxByOrNull { it.refreshRate }
                if (best != null) {
                    lp.preferredDisplayModeId = best.modeId
                    lp.preferredRefreshRate = best.refreshRate
                    activity.window.attributes = lp
                    return best.refreshRate
                }
            }
        } catch (_: Throwable) {
        }
        return currentRefreshRate(activity)
    }

    fun currentRefreshRate(activity: Activity): Float {
        return try {
            val d = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
            d?.refreshRate ?: 60f
        } catch (_: Throwable) {
            60f
        }
    }

    fun maxSupportedRefreshRate(activity: Activity): Float {
        return try {
            val d = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
            val modes = d?.supportedModes ?: emptyArray()
            val maxR = modes.maxOfOrNull { it.refreshRate } ?: d?.refreshRate ?: 60f
            maxOf(maxR, d?.refreshRate ?: 60f)
        } catch (_: Throwable) {
            60f
        }
    }
}
