package com.guzifeng.oppowrite.ui

import android.content.Context
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.guzifeng.oppowrite.R
import kotlin.math.abs

/** Dock on a wide landscape window, overlay in portrait or a narrow split. Never reparent the PDF. */
internal class ReaderWorkspace(
    context: Context,
    val navigation: View,
    val inspector: View,
    tools: View,
    openLibrary: () -> Unit,
    settings: () -> Unit
) : FrameLayout(context) {
    private enum class Side { LEFT, RIGHT }
    private var dockLeft = true
    private var dockRight = true
    private var drawer: Side? = null
    private var sizing: ReaderSizing? = null
    val docked get() = sizing?.docked == true
    val drawerOpen get() = drawer != null
    val showingInspector get() = if (docked) dockRight else drawer == Side.RIGHT
    var onDrawerChange: () -> Unit = {}
    var expandedTools: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }
    val viewport = HorizontalScrollView(context).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
    }
    val title = context.caption("墨迹论文", 15f, bold = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val page = context.caption("", 12f, Glass.muted).apply { maxLines = 1 }
    private val scrim = View(context).apply {
        setBackgroundColor(0x30203651)
        setOnClickListener { closeDrawer() }
        contentDescription = "收起侧栏"
    }
    private val left = context.icon(R.drawable.ic_panel_left, "目录与页面") { toggle(Side.LEFT) }
    private val right = context.icon(R.drawable.ic_panel_right, "笔记、翻译与预览") { toggle(Side.RIGHT) }
    private val library = context.icon(R.drawable.ic_library, "文献库", openLibrary)
    private val libraryLabel = context.caption("文献库", 14f, Glass.ink, true).apply {
        val book = context.getDrawable(R.drawable.ic_library)?.mutate()
        book?.setBounds(0, 0, context.px(21), context.px(21))
        setCompoundDrawables(book, null, null, null)
        compoundDrawablePadding = context.px(7)
        setPadding(context.px(14), 0, context.px(12), 0)
        gravity = Gravity.CENTER
        background = context.surface(0x92ffffff.toInt(), 22, 0x99ffffff.toInt())
        contentDescription = "文献库"
        setOnClickListener { openLibrary() }
    }
    private val start = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(library, context.px(48), context.px(48))
        addView(libraryLabel, LinearLayout.LayoutParams(context.px(100), context.px(44)).apply { marginEnd = context.px(8) })
        addView(this@ReaderWorkspace.left, context.px(48), context.px(48))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.px(9), 0, context.px(4), 0)
            addView(title)
            addView(page)
        }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    }
    private val end = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(context.icon(R.drawable.ic_settings_2, "阅读设置", settings), context.px(48), context.px(48))
        addView(this@ReaderWorkspace.right, context.px(48), context.px(48))
    }
    private val toolsDock = FrameLayout(context).apply {
        frost(27)
        addView(tools, MATCH_PARENT, MATCH_PARENT)
    }

    private val zoom = context.caption("100%", 13f, Glass.ink, true).apply {
        gravity = Gravity.CENTER
        contentDescription = "双击适应宽度"
        tooltipText = "双击适应宽度"
    }
    private val zoomBar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    fun setReadingActions(fit: () -> Unit, scale: (Float) -> Unit) {
        zoomBar.addView(context.icon(R.drawable.ic_minus, "缩小") { scale(1f / 1.2f) }, context.px(44), context.px(44))
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoom.performClick()
                return true
            }
        })
        // Touch needs a double tap. Accessibility and keyboard activation use performClick directly.
        zoom.setOnClickListener { fit() }
        zoom.setOnTouchListener { _, event -> detector.onTouchEvent(event); true }
        zoomBar.addView(zoom, context.px(54), context.px(48))
        zoomBar.addView(context.icon(R.drawable.ic_plus, "放大") { scale(1.2f) }, context.px(44), context.px(44))
    }

    fun updatePage(label: String, percent: Int) {
        val value = "$percent%"
        if (zoom.text != value) zoom.text = value
        val subtitle = when {
            label.isBlank() -> "打开文献库导入 PDF"
            zoomBar.visibility == VISIBLE -> "$label 页"
            else -> "$label 页  ·  $value"
        }
        if (page.text != subtitle) page.text = subtitle
    }

    init {
        addView(viewport)
        addView(zoomBar)
        addView(start)
        addView(end)
        addView(toolsDock)
        addView(scrim)
        addView(navigation)
        addView(inspector)
    }

    private fun toggleInspector() = toggle(Side.RIGHT)
    fun showInspector() { if (!showingInspector) toggleInspector() }
    fun closeDrawer(): Boolean {
        val side = drawer ?: return false
        toggle(side)
        return true
    }

    private fun toggle(side: Side) {
        if (docked) {
            if (side == Side.LEFT) dockLeft = !dockLeft else dockRight = !dockRight
        } else {
            val panel = if (side == Side.LEFT) navigation else inspector
            val direction = if (side == Side.LEFT) -1 else 1
            if (drawer == side) {
                panel.animate().translationX(direction * (panel.width + context.px(24)).toFloat())
                    .setDuration(160).withEndAction {
                        if (drawer == side) {
                            drawer = null
                            panel.translationX = 0f
                            requestLayout()
                            onDrawerChange()
                        }
                    }.start()
                return
            }
            drawer = side
            panel.animate().cancel()
            panel.translationX = direction * ((if (side == Side.LEFT) sizing?.navigation else sizing?.inspector) ?: 0).toFloat()
            panel.animate().translationX(0f).setDuration(220).start()
        }
        requestLayout()
        onDrawerChange()
    }

    private var keyboard = 0
    init {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            if (keyboard != ime) { keyboard = ime; requestLayout() }
            insets
        }
    }

    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private fun outward(x: Float) = (x - downX) * if (drawer == Side.LEFT) -1 else 1

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (drawerOpen && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y }
                MotionEvent.ACTION_MOVE -> if (outward(event.x) > maxOf(slop.toFloat(), abs(event.y - downY))) return true
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!drawerOpen) return super.onTouchEvent(event)
        val panel = if (drawer == Side.LEFT) navigation else inspector
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> panel.translationX =
                outward(event.x).coerceAtLeast(0f) * if (drawer == Side.LEFT) -1 else 1
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_UP && outward(event.x) > panel.width * .2f) closeDrawer()
                else panel.animate().translationX(0f).setDuration(140).start()
            }
        }
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val spec = ReaderSizing.calculate(w, h, resources.displayMetrics.density)
        if (sizing?.docked != spec.docked) {
            drawer = null
            for (panel in listOf(navigation, inspector)) {
                panel.animate().cancel()
                panel.translationX = 0f
                panel.frost(22, !spec.docked)
            }
            post { onDrawerChange() }
        }
        sizing = spec
        val l = if (docked) dockLeft else drawer == Side.LEFT
        val r = showingInspector
        val gap = spec.gutter
        val top = context.px(if (spec.stacked) 124 else 78)
        fun place(view: View, width: Int, height: Int, x: Int, y: Int, visible: Boolean = true) {
            view.visibility = if (visible) VISIBLE else GONE
            val lp = view.layoutParams as LayoutParams
            lp.width = width.coerceAtLeast(0)
            lp.height = height.coerceAtLeast(0)
            lp.leftMargin = x
            lp.topMargin = y
        }
        val bar = context.px(54)
        val namedLibrary = w >= context.px(1150) || (spec.stacked && w >= context.px(600))
        library.visibility = if (namedLibrary) GONE else VISIBLE
        libraryLabel.visibility = if (namedLibrary) VISIBLE else GONE
        val compact = w < context.px(480)
        val iconWidth = context.px(if (compact) 40 else 48)
        val actions = iconWidth * 2
        for (button in arrayOf(library, left, end.getChildAt(0), right)) {
            button.layoutParams.width = iconWidth
            val side = context.px(if (compact) 9 else 12)
            button.setPadding(side, context.px(12), side, context.px(12))
        }
        val zoomAction = context.px(if (compact) 36 else 44)
        val zoomLabel = context.px(if (compact) 48 else 54)
        val zoomWidth = zoomLabel + 2 * zoomAction
        for (i in 0 until zoomBar.childCount) {
            val child = zoomBar.getChildAt(i)
            child.layoutParams.width = if (child === zoom) zoomLabel else zoomAction
            if (child !== zoom) {
                val side = context.px(if (compact) 8 else 12)
                child.setPadding(side, context.px(12), side, context.px(12))
            }
        }
        val space = if (spec.stacked) w - gap * 2 else w - 2 * (actions + zoomWidth + gap)
        val dockW = minOf(space, context.px(if (expandedTools) 464 else 366))
        val dockLeftEdge = (w - dockW) / 2
        place(start, (if (spec.stacked) w - actions - gap - zoomWidth else dockLeftEdge) - gap, bar, gap, context.px(9))
        place(end, actions, bar, w - gap - actions, context.px(9))
        place(zoomBar, zoomWidth, bar, w - gap - actions - zoomWidth, context.px(9))
        place(toolsDock, dockW, bar, dockLeftEdge, context.px(if (spec.stacked) 60 else 9))
        val x1 = if (docked && l) spec.navigation + 2 * gap else gap
        val x2 = w - if (docked && r) spec.inspector + 2 * gap else gap
        place(viewport, x2 - x1, h - top, x1, top)
        place(scrim, w, h - top, 0, top, drawerOpen)
        place(navigation, spec.navigation, h - top - gap, gap, top, l)
        place(inspector, spec.inspector, h - top - gap - keyboard, w - gap - spec.inspector, top, r)
        if (left.isSelected != l) left.markActive(l)
        if (right.isSelected != r) right.markActive(r)
        viewport.importantForAccessibility = if (drawerOpen) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
