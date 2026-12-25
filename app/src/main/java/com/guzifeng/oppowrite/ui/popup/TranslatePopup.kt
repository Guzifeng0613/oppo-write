package com.guzifeng.oppowrite.ui.popup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.guzifeng.oppowrite.translate.ApiSettings
import com.guzifeng.oppowrite.translate.TranslateMode

/** 翻译结果小浮窗：显示原文、译文、引擎标签，可切换本地/API。三态在同一窗口原地更新。 */
class TranslatePopup(
    private val context: Context,
    private val hostView: View,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onModeChanged(mode: TranslateMode)
        fun onDismissed()
    }

    private var popup: PopupWindow? = null
    private var isDismissing = false
    private var currentMode: TranslateMode = ApiSettings.getMode(context)

    private var anchorInHost: RectF? = null
    private var lastOriginal: String = ""
    private var lastTranslated: String = ""

    private var engineLabelView: TextView? = null
    private var originalView: TextView? = null
    private var translatedView: TextView? = null
    private var errorView: TextView? = null
    private var loadingBox: LinearLayout? = null
    private var loadingTextView: TextView? = null
    private var localModeBtn: TextView? = null
    private var apiModeBtn: TextView? = null
    private var contentRoot: LinearLayout? = null

    private fun dp(d: Float): Int = (d * context.resources.displayMetrics.density).toInt()

    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    /** hostView 相对坐标 → 屏幕绝对坐标 RectF。 */
    private fun toScreenRect(anchor: RectF): RectF {
        val loc = IntArray(2)
        hostView.getLocationOnScreen(loc)
        return RectF(loc[0] + anchor.left, loc[1] + anchor.top, loc[0] + anchor.right, loc[1] + anchor.bottom)
    }

    private fun capsule(text: String, selected: Boolean): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                if (selected) {
                    setColor(Color.parseColor("#4F46E5"))
                    setStroke(0, Color.TRANSPARENT)
                } else {
                    setColor(Color.parseColor("#F1F5F9"))
                    setStroke(dp(1f), Color.parseColor("#E2E8F0"))
                }
            }
            setTextColor(if (selected) Color.WHITE else Color.parseColor("#475569"))
        }
    }

    private fun buildRoot(): LinearLayout {
        val maxW = (screenWidth() * 0.88f).toInt().coerceAtLeast(dp(280f))
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            elevation = dp(16f).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1f), Color.parseColor("#E2E8F0"))
            }
            layoutParams = LinearLayout.LayoutParams(maxW, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        // 顶部标题栏
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "本地翻译"
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        engineLabelView = TextView(context).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.parseColor("#4F46E5"))
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor("#EEF2FF"))
            }
        }
        localModeBtn = capsule(TranslateMode.LOCAL.label, currentMode == TranslateMode.LOCAL).apply {
            setOnClickListener { switchMode(TranslateMode.LOCAL) }
        }
        apiModeBtn = capsule(TranslateMode.API.label, currentMode == TranslateMode.API).apply {
            setOnClickListener { switchMode(TranslateMode.API) }
        }
        val close = TextView(context).apply {
            text = "✕"
            textSize = 15f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(10f), 0, 0, 0)
            setOnClickListener { dismiss() }
        }
        header.addView(title)
        header.addView(engineLabelView)
        header.addView(LinearLayout(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        // API 功能暂不启用：隐藏「本地词典 / API 大模型」切换按钮，默认直接走腾讯混元本地模型
        localModeBtn?.visibility = View.GONE
        apiModeBtn?.visibility = View.GONE
        header.addView(close)
        root.addView(header)

        // 可滚动内容区
        val scroll = android.widget.ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val origLabel = TextView(context).apply {
            text = "原文"
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, dp(10f), 0, dp(4f))
        }
        originalView = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#334155"))
            maxLines = 3
            setOnClickListener { maxLines = Int.MAX_VALUE }
        }
        body.addView(origLabel)
        body.addView(originalView)

        loadingBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, dp(16f))
            addView(ProgressBar(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f))
            })
            loadingTextView = TextView(context).apply {
                text = "混元模型准备中…"
                textSize = 14f
                setTextColor(Color.parseColor("#475569"))
                setPadding(dp(10f), 0, 0, 0)
            }
            addView(loadingTextView)
        }
        body.addView(loadingBox)

        translatedView = TextView(context).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, dp(10f), 0, 0)
            setLineSpacing(dp(4f).toFloat(), 1f)
        }
        body.addView(translatedView)

        errorView = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#DC2626"))
            setPadding(0, dp(12f), 0, 0)
            visibility = View.GONE
        }
        body.addView(errorView)

        scroll.addView(body)
        root.addView(scroll)

        // 底部复制按钮
        val copyBtn = TextView(context).apply {
            text = "复制译文"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, dp(10f), 0, dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor("#4F46E5"))
            }
            setOnClickListener { copyTranslated() }
        }
        val copyWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), 0, 0)
            addView(copyBtn)
        }
        root.addView(copyWrap)

        contentRoot = root
        return root
    }

    private fun switchMode(mode: TranslateMode) {
        if (currentMode == mode) return
        currentMode = mode
        refreshModeButtons()
        callbacks.onModeChanged(mode)
    }

    private fun refreshModeButtons() {
        localModeBtn?.let {
            (it.background as GradientDrawable).setColor(
                if (currentMode == TranslateMode.LOCAL) Color.parseColor("#4F46E5") else Color.parseColor("#F1F5F9")
            )
            it.setTextColor(if (currentMode == TranslateMode.LOCAL) Color.WHITE else Color.parseColor("#475569"))
        }
        apiModeBtn?.let {
            (it.background as GradientDrawable).setColor(
                if (currentMode == TranslateMode.API) Color.parseColor("#4F46E5") else Color.parseColor("#F1F5F9")
            )
            it.setTextColor(if (currentMode == TranslateMode.API) Color.WHITE else Color.parseColor("#475569"))
        }
    }

    private fun ensurePopup(anchor: RectF) {
        anchorInHost = anchor
        if (popup == null) {
            val root = buildRoot()
            val w = (screenWidth() * 0.88f).toInt().coerceAtLeast(dp(280f))
            val pw = PopupWindow(root, w, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                isFocusable = true
                isOutsideTouchable = true
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                elevation = dp(16f).toFloat()
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                setOnDismissListener {
                    popup = null
                }
            }
            popup = pw
        }
        positionPopup()
    }

    private fun positionPopup() {
        val pw = popup ?: return
        val root = contentRoot ?: return
        val anchor = anchorInHost ?: return
        val screen = toScreenRect(anchor)

        root.measure(
            View.MeasureSpec.makeMeasureSpec(screenWidth(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenHeight(), View.MeasureSpec.AT_MOST)
        )
        val popupW = root.measuredWidth.coerceAtMost(screenWidth() - dp(16f))
        val popupH = root.measuredHeight.coerceAtMost((screenHeight() * 0.75f).toInt())
        val margin = dp(10f)

        var x = (screen.centerX() - popupW / 2).toInt()
        x = x.coerceIn(margin, (screenWidth() - popupW - margin).coerceAtLeast(margin))

        var y = (screen.bottom + margin).toInt()
        if (y + popupH > screenHeight() - margin) y = (screen.top - popupH - margin).toInt()
        y = y.coerceIn(margin, (screenHeight() - popupH - margin).coerceAtLeast(margin))

        if (pw.isShowing) pw.update(x, y, popupW, popupH)
        else pw.showAtLocation(hostView, Gravity.TOP or Gravity.START, x, y)
    }

    private fun showCommon(originalText: String, anchor: RectF) {
        lastOriginal = originalText
        originalView?.text = originalText
        errorView?.visibility = View.GONE
        ensurePopup(anchor)
    }

    fun showLoading(originalText: String, anchorInHost: RectF) {
        showCommon(originalText, anchorInHost)
        loadingBox?.visibility = View.VISIBLE
        translatedView?.visibility = View.GONE
        loadingTextView?.text = "混元模型准备中…"
        engineLabelView?.text = "混元本地"
        positionPopup()
    }

    /** 更新加载/预热/导入期间的持续提示文字（主线程调用）。 */
    fun updateLoadingMessage(message: String) {
        if (loadingTextView != null) {
            loadingBox?.visibility = View.VISIBLE
            loadingTextView?.text = message
            positionPopup()
        }
    }

    /** 流式展示已生成的部分译文（主线程调用），不用干等整段翻完。 */
    fun showStreaming(originalText: String, partial: String) {
        val anchor = anchorInHost ?: RectF()
        if (popup == null || !isShowing()) {
            showCommon(originalText, anchor)
        }
        if (partial.isBlank()) return
        lastTranslated = partial
        loadingBox?.visibility = View.GONE
        translatedView?.visibility = View.VISIBLE
        translatedView?.text = partial
        engineLabelView?.text = "混元本地 · 翻译中"
        positionPopup()
    }

    fun showResult(originalText: String, translated: String, engineLabel: String) {
        showCommon(originalText, anchorInHost ?: RectF())
        lastTranslated = translated
        loadingBox?.visibility = View.GONE
        translatedView?.visibility = View.VISIBLE
        translatedView?.text = translated
        engineLabelView?.text = engineLabel
        positionPopup()
    }

    fun showError(originalText: String, message: String) {
        val anchor = anchorInHost
        showCommon(originalText, anchor ?: RectF())
        loadingBox?.visibility = View.GONE
        translatedView?.visibility = View.GONE
        errorView?.visibility = View.VISIBLE
        errorView?.text = message
        engineLabelView?.text = "出错了"
        positionPopup()
    }

    private fun copyTranslated() {
        val text = lastTranslated
        if (text.isBlank()) {
            Toast.makeText(context, "暂无可复制的译文", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("译文", text))
        Toast.makeText(context, "译文已复制", Toast.LENGTH_SHORT).show()
    }

    fun dismiss() {
        if (isDismissing) return
        isDismissing = true
        popup?.dismiss()
        popup = null
        callbacks.onDismissed()
        isDismissing = false
    }

    fun isShowing(): Boolean = popup?.isShowing == true
}
