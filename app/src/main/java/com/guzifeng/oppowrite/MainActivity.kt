package com.guzifeng.oppowrite

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.data.PdfDocInfo
import com.guzifeng.oppowrite.data.ToolMode
import com.guzifeng.oppowrite.pdf.DemoPdfGenerator
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.gpu.GpuAccelActivity
import com.guzifeng.oppowrite.gpu.RenderAccelPrefs
import com.guzifeng.oppowrite.stylus.OppoDoubleClickReceiver
import com.guzifeng.oppowrite.stylus.OppoPencilDoubleTap
import com.guzifeng.oppowrite.translate.ApiSettings
import com.guzifeng.oppowrite.translate.TranslateMode
import com.guzifeng.oppowrite.translate.TranslationManager
import com.guzifeng.oppowrite.ui.InkPadView
import com.guzifeng.oppowrite.ui.PdfPageView
import com.guzifeng.oppowrite.ui.SidebarDiff
import com.guzifeng.oppowrite.ui.ToolIconView
import com.guzifeng.oppowrite.ui.popup.ColorBarPopup
import com.guzifeng.oppowrite.ui.popup.NotePopup
import com.guzifeng.oppowrite.ui.popup.TranslatePopup
import com.guzifeng.oppowrite.util.CrashLogger
import com.guzifeng.oppowrite.util.PageWindowPlanner
import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class MainActivity : Activity() {

    companion object {
        private const val REQ_PICK_PDF = 4101
        private const val REQ_PICK_NOTE_IMAGE = 4102
        private const val REQ_PICK_MODEL_FILE = 4103
        private const val REQ_PICK_MODEL_DIR = 4104

        private val COLOR_PRIMARY = Color.rgb(79, 70, 229)      // #4F46E5
        private val COLOR_INK = Color.rgb(15, 23, 42)            // #0F172A
        private val COLOR_MUTED = Color.rgb(100, 116, 139)       // #64748B
        private val COLOR_BG = Color.rgb(241, 245, 249)          // #F1F5F9
        private val COLOR_BORDER = Color.rgb(226, 232, 240)      // #E2E8F0

        val PEN_QUICK_COLORS = intArrayOf(
            Color.rgb(31, 41, 55),    // 深墨黑
            Color.rgb(220, 38, 38),   // 朱红
            Color.rgb(37, 99, 235)    // 靛蓝
        )
    }

    private val db by lazy { IndexDatabase.get(this) }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    // 数据状态
    private var currentDocInfo: PdfDocInfo? = null
    private var pdfDoc: PdfDoc? = null
    private var docOpenJob: Job? = null
    private var docLoadGeneration: Int = 0
    private val pageTextCache = ConcurrentHashMap<Int, PageTextModel>()
    private val pageStrokeCache = ConcurrentHashMap<Int, MutableList<InkStroke>>()
    private val bitmapCache = object : android.util.LruCache<String, Bitmap>(90 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val pageViews = mutableMapOf<Int, PdfPageView>()
    /** 每页常驻的轻量外层占位容器（精确宽高、无阴影、无硬件层），真实 PdfPageView 按需挂进其中 */
    private val pageOuterContainers = mutableMapOf<Int, FrameLayout>()
    private val pageSizesPt = mutableMapOf<Int, Pair<Float, Float>>()
    private val pageRenderJobs = mutableMapOf<Int, Job>()
    private var nearRenderJob: Job? = null
    private var docPreloadJob: Job? = null
    private var lastPageWindowCenter: Int = -1
    private var pendingNoteOpenRunnable: Runnable? = null
    private val scrollWindowRunnable = Runnable { syncPageWindow(false) }

    private data class PendingInk(val docHash: String, val strokes: List<InkStroke>)
    /** 手写笔画写库去抖队列：高频落笔/擦除在后台 IO 线程合并落盘，绝不刷主线程也不频繁写库 */
    private val inkSaveQueue = WorkThreads.InkSaveQueue<PendingInk>(debounceMs = 500L) { pageIndex, payload ->
        db.savePageInk(payload.docHash, pageIndex, payload.strokes)
    }

    private val pageCardViews = mutableMapOf<String, View>()
    private val sidebarHolders = mutableMapOf<String, SidebarCardHolder>()
    private var sidebarHolderOrder = mutableListOf<String>()
    private var sidebarEmptyView: TextView? = null
    private var shelfRefreshGeneration: Int = 0
    private val highlightById = ConcurrentHashMap<String, InkIndex>()

    // UI 控件引用
    private lateinit var rootContainer: FrameLayout
    private lateinit var centerColumn: LinearLayout
    private lateinit var docTitleView: TextView
    private var pageIndicatorView: TextView? = null
    private lateinit var pdfScrollView: ScrollView
    private lateinit var pdfPagesColumn: LinearLayout
    private lateinit var rightIndexPanel: LinearLayout
    private lateinit var indexListColumn: LinearLayout
    private lateinit var indexCountView: TextView
    private lateinit var leftShelfOverlay: FrameLayout
    private lateinit var leftShelfList: LinearLayout

    private val modeButtons = mutableMapOf<ToolMode, View>()
    private val penColorDots = mutableListOf<View>()
    private var translateModeToggleView: TextView? = null
    private var translateJob: Job? = null
    /** 因缺权重弹出下载/选择后，权重就绪需要自动续翻的原文 */
    private var pendingTranslateAfterModel: String? = null
    private var localModelDialog: AlertDialog? = null
    private var modelStatusSubscribed = false
    private var modelDialogUiJob: Job? = null
    private var modelDialogStatusTv: TextView? = null
    private var modelDialogSubTv: TextView? = null
    private var modelDialogProgress: ProgressBar? = null
    private var indexToggleView: TextView? = null
    private var penWidthLabel: TextView? = null
    private var zoomLabelView: TextView? = null

    // 书写与防误触设置（持久化）
    private var fingerDrawingEnabled: Boolean = false
    private var shapeHoldEnabled: Boolean = true

    // 当前工具状态
    private var toolMode: ToolMode = ToolMode.HIGHLIGHT
        set(value) {
            if (field == value) {
                // 同模式重复点击仅轻量刷新顶栏样式，绝不遍历重设页面层
                refreshModeButtonStyles()
                return
            }
            field = value
            lastNonEraserMode = if (value == ToolMode.ERASER) lastNonEraserMode else value
            // 只遍历当前已挂载的可见附近页面（通常 6~10 页），非全量文档
            pageViews.values.forEach { it.toolMode = value }
            refreshModeButtonStyles()
        }
    private var lastNonEraserMode: ToolMode = ToolMode.PEN
    private var currentPenColor: Int = PEN_QUICK_COLORS[0]
    private var currentPenWidthPt: Float = 2.2f

    // 缩放与页面宽度状态
    private var userZoomFactor: Float? = null // null = 适应宽度
    private var currentPxPerPt: Float = 1.8f

    // 双击接收器与弹窗实例
    private var doubleClickReceiver: OppoDoubleClickReceiver? = null
    private var colorBarPopup: ColorBarPopup? = null
    private var activeNotePopup: NotePopup? = null
    private var activeNotePopupPage: PdfPageView? = null
    private var activeNotePopupIndexId: String? = null
    private var activeTranslatePopup: TranslatePopup? = null
    private var activeTranslatePopupPage: PdfPageView? = null
    private var activeTranslateText: String = ""
    private var pendingImagePopup: NotePopup? = null
    private var selectedIndexId: String? = null
    private var currentPageVisible: Int = 0

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogger.install(applicationContext)
        window.statusBarColor = COLOR_INK
        window.decorView.systemUiVisibility = 0

        try {
            PdfEngine.init(applicationContext)
        } catch (_: Exception) {}

        val prefs = getSharedPreferences("ink_write_prefs", Context.MODE_PRIVATE)
        fingerDrawingEnabled = prefs.getBoolean("finger_drawing_enabled", false)
        shapeHoldEnabled = prefs.getBoolean("shape_hold_enabled", true)

        rootContainer = FrameLayout(this)
        setContentView(rootContainer)

        buildMainLayout()
        setupPdfScrollListener()
        buildLeftShelfOverlay()
        applyRenderAccelSettings()

        // 注册 OPPO Pencil 双击广播（无震动、无 AUTH_CODE）
        val receiver = OppoDoubleClickReceiver {
            runOnUiThread { handlePenDoubleClick("笔身双击广播") }
        }
        doubleClickReceiver = receiver
        try {
            receiver.register(this)
        } catch (t: Throwable) {
            // 部分 ROM 非 OPPO 设备权限不存在时降级仅依赖 keyEvent，不影响其它功能
        }

        // 初始打开演示论文或上次文献
        openInitialDocument()

        subscribeHyMtStatusLabel()
        // 进入软件后后台自动查找本机权重并预加载/预热混元模型（延迟 1.2s 避开首帧与 PDF 打开高峰，不阻塞主线程）
        uiScope.launch {
            kotlinx.coroutines.delay(1200L)
            try {
                com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.preloadOnStartup(applicationContext)
            } catch (_: Throwable) {}
        }
    }

    private fun subscribeHyMtStatusLabel() {
        if (modelStatusSubscribed) return
        modelStatusSubscribed = true
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.init(applicationContext)
        uiScope.launch {
            com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.status.collect { st ->
                if (!isFinishing && !isDestroyed) {
                    translateModeToggleView?.text = when (st.phase) {
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.READY,
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.TRANSLATING -> "混元本地"
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.LOADING,
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.WARMING,
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.SEARCHING,
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.IMPORTING -> "加载中"
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.DOWNLOADING -> "下载中"
                        else -> "未安装"
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // 退后台前立即把内存中合并去抖的手写笔迹刷入数据库（后台 IO 线程执行，不卡主线程）
        uiScope.launch { try { inkSaveQueue.flushAll() } catch (_: Throwable) {} }
    }

    override fun onDestroy() {
        pendingNoteOpenRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingNoteOpenRunnable = null
        mainHandler.removeCallbacks(scrollWindowRunnable)
        nearRenderJob?.cancel()
        docPreloadJob?.cancel()
        pageRenderJobs.values.forEach { it.cancel() }
        pageRenderJobs.clear()
        try { inkSaveQueue.clearPending() } catch (_: Throwable) {}
        activeNotePopup?.dismissSilently()
        uiScope.cancel()
        try { doubleClickReceiver?.unregister(this) } catch (_: Exception) {}
        colorBarPopup?.dismiss()
        translateJob?.cancel()
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.abortCurrentTranslation()
        activeTranslatePopup?.dismiss()
        try { localModelDialog?.dismiss() } catch (_: Throwable) {}
        localModelDialog = null
        try { pdfDoc?.let { it.session.close() } } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (leftShelfOverlay.visibility == View.VISIBLE) {
            hideLeftShelf()
            return
        }
        if (activeNotePopup?.isShowing() == true) {
            activeNotePopup?.dismiss()
            activeNotePopup = null
            return
        }
        super.onBackPressed()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null) {
            if (keyCode == OppoPencilDoubleTap.KEYCODE_PENCIL_DOUBLE_CLICK || OppoPencilDoubleTap.handleKeyEvent(event)) {
                if (OppoPencilDoubleTap.shouldDispatchDoubleClick(event.eventTime.takeIf { it > 0 } ?: System.currentTimeMillis())) {
                    handlePenDoubleClick("按键双击兼容")
                }
                return true
            }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (leftShelfOverlay.visibility == View.VISIBLE) { hideLeftShelf(); return true }
            if (activeNotePopup?.isShowing() == true) { activeNotePopup?.dismiss(); return true }
            if (activeTranslatePopup?.isShowing() == true) { activeTranslatePopup?.dismiss(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun handlePenDoubleClick(source: String) {
        val next = if (toolMode == ToolMode.ERASER) {
            val restore = if (lastNonEraserMode == ToolMode.ERASER) ToolMode.PEN else lastNonEraserMode
            restore
        } else {
            ToolMode.ERASER
        }
        toolMode = next
        showLightToast(if (next == ToolMode.ERASER) "已切换为橡皮擦（无震动反馈）" else if (next == ToolMode.PEN) "已切换为圆珠笔" else "已切换回荧光笔")
    }

    private fun showLightToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ==================== 主界面构建 ====================

    private fun buildMainLayout() {
        val mainVertical = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
        }
        rootContainer.addView(mainVertical, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 1. 顶部极简工具栏：文献 | 荧光笔图标 | 钢笔图标 (三色点) | 橡皮图标 | 翻译 | …… | 设置
        val toolbarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(6f), dp(14f), dp(6f))
            setBackgroundColor(Color.WHITE)
        }
        mainVertical.addView(toolbarRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54f)))
        mainVertical.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)))

        toolbarRow.addView(toolButton("☰ 文献", primary = false) {
            if (leftShelfOverlay.visibility == View.VISIBLE) hideLeftShelf() else showLeftShelf()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f)).apply { marginEnd = dp(10f) })

        // 荧光笔、钢笔（圆珠笔）：仅圆形矢量图标 + 圆圈选中标注，不带文字
        addCircleToolButton(toolbarRow, ToolMode.HIGHLIGHT, ToolIconView.KIND_HIGHLIGHTER)
        addCircleToolButton(toolbarRow, ToolMode.PEN, ToolIconView.KIND_PEN_NIB)

        // 圆珠笔三色快选小圆点（紧挨钢笔图标）
        val dotsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3f), 0, dp(3f), 0)
        }
        penColorDots.clear()
        PEN_QUICK_COLORS.forEachIndexed { idx, color ->
            val dot = View(this)
            val lp = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { setMargins(dp(3f), 0, dp(3f), 0) }
            dotsRow.addView(dot, lp)
            dot.setOnClickListener {
                currentPenColor = color
                pageViews.values.forEach { it.penColor = color }
                refreshModeButtonStyles()
                if (toolMode != ToolMode.PEN) toolMode = ToolMode.PEN
            }
            penColorDots.add(dot)
        }
        toolbarRow.addView(dotsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginEnd = dp(8f) })

        // 橡皮：仅橡皮造型圆圈图标，不带文字
        addCircleToolButton(toolbarRow, ToolMode.ERASER, ToolIconView.KIND_ERASER)

        // 划词翻译：仅「翻译」两个字，不带图标
        addModeButton(toolbarRow, ToolMode.TRANSLATE, "翻译")

        // 弹性留白，把「设置」推到最右侧
        toolbarRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        toolbarRow.addView(toolButton("设置", primary = false) { showSettingsDialog() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f)))

        // 2. 中部工作区：左侧文档标题+页流 + 右侧常驻索引栏
        val workArea = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        mainVertical.addView(workArea, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        centerColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(229, 231, 235))
        }
        workArea.addView(centerColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        // 文档标题信息条
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(7f), dp(16f), dp(7f))
            setBackgroundColor(Color.WHITE)
        }
        docTitleView = TextView(this).apply {
            text = "墨迹论文 InkIndex"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(COLOR_INK)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        headerBar.addView(docTitleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        centerColumn.addView(headerBar)
        centerColumn.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)))

        // 提示横幅（引导操作，优雅小巧）
        pdfScrollView = ScrollView(this).apply {
            isFillViewport = false
            setBackgroundColor(Color.rgb(229, 231, 235))
        }
        pdfPagesColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16f), dp(16f), dp(16f), dp(48f))
        }
        pdfScrollView.addView(pdfPagesColumn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        centerColumn.addView(pdfScrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 右侧面板（批注索引列表）
        rightIndexPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val indexHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(8f))
        }
        indexCountView = TextView(this).apply {
            text = "批注索引（0）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(COLOR_INK)
        }
        indexHeader.addView(indexCountView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        indexHeader.addView(compactTextBtn("收起") { toggleIndexPanel(forceHide = true) })
        rightIndexPanel.addView(indexHeader)

        val indexHint = TextView(this).apply {
            text = "划荧光 → 松手选色 → 点击高亮写笔记。点卡片或高亮双向回溯，✏️ 图标表示已有笔记。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(COLOR_MUTED)
            setPadding(dp(14f), 0, dp(14f), dp(8f))
        }
        rightIndexPanel.addView(indexHint)
        rightIndexPanel.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)))

        val indexScroll = ScrollView(this)
        indexListColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(10f), dp(10f), dp(24f))
        }
        indexScroll.addView(indexListColumn)
        rightIndexPanel.addView(indexScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        workArea.addView(rightIndexPanel, LinearLayout.LayoutParams(dp(310f), ViewGroup.LayoutParams.MATCH_PARENT))

        refreshModeButtonStyles()
    }

    private fun buildLeftShelfOverlay() {
        leftShelfOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0x66000000)
            setOnClickListener { hideLeftShelf() }
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setOnClickListener { /* 拦截点击防止穿透关闭 */ }
            elevation = 24f
        }
        val lp = FrameLayout.LayoutParams(dp(290f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
        leftShelfOverlay.addView(panel, lp)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(20f), dp(18f), dp(14f))
            setBackgroundColor(COLOR_INK)
        }
        val title = TextView(this).apply {
            text = "墨迹论文 InkIndex"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val subtitle = TextView(this).apply {
            text = "OPPO Pad 5 Pro · Pencil 3 Pro 论文批注"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.rgb(199, 210, 254))
            setPadding(0, dp(4f), 0, 0)
        }
        header.addView(title)
        header.addView(subtitle)
        panel.addView(header)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(14f), dp(14f), dp(6f))
        }
        actions.addView(toolButton("＋ 导入本地 PDF", primary = true) { launchPdfPicker() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)))
        actions.addView(toolButton("打开内置演示论文", primary = false) {
            hideLeftShelf()
            openDemoPaper(forceOpenNew = true)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(8f) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(8f) })
        panel.addView(actions)

        val sectionLabel = TextView(this).apply {
            text = "最近文献（索引与文件 SHA-256 绑定，改名不丢批注）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(COLOR_MUTED)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        }
        panel.addView(sectionLabel)

        val shelfScroll = ScrollView(this)
        leftShelfList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(2f), dp(12f), dp(20f))
        }
        shelfScroll.addView(leftShelfList)
        panel.addView(shelfScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        rootContainer.addView(leftShelfOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun showLeftShelf() {
        refreshShelfList()
        leftShelfOverlay.visibility = View.VISIBLE
    }

    private fun hideLeftShelf() {
        leftShelfOverlay.visibility = View.GONE
    }

    private fun refreshShelfList() {
        val gen = ++shelfRefreshGeneration
        uiScope.launch {
            val docs = withContext(WorkThreads.io) {
                try { db.listDocs() } catch (_: Exception) { emptyList() }
            }
            if (gen == shelfRefreshGeneration) renderShelfCards(docs)
        }
    }

    private fun renderShelfCards(docs: List<PdfDocInfo>) {
        leftShelfList.removeAllViews()
        if (docs.isEmpty()) {
            leftShelfList.addView(TextView(this).apply {
                text = "暂无文献\n点击上方「导入本地 PDF」或打开演示论文开始。"
                setTextColor(COLOR_MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(8f), dp(12f), dp(8f), dp(12f))
            })
            return
        }
        docs.forEach { doc ->
            val isCurrent = currentDocInfo?.docHash == doc.docHash
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    if (isCurrent) 0xFFEEF2FF.toInt() else Color.WHITE,
                    10f,
                    if (isCurrent) COLOR_PRIMARY else COLOR_BORDER,
                    if (isCurrent) 1.5f else 1f
                )
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) }
                layoutParams = lp
            }
            card.addView(TextView(this).apply {
                text = doc.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(COLOR_INK)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val metaRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6f), 0, 0)
            }
            metaRow.addView(TextView(this).apply {
                text = "${doc.pageCount} 页 · 上次读至 P.${doc.lastPage + 1}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(COLOR_MUTED)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            metaRow.addView(TextView(this).apply {
                text = "删除"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Color.rgb(220, 38, 38))
                setPadding(dp(8f), dp(2f), dp(2f), dp(2f))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("删除文献记录？")
                        .setMessage("将移除《${doc.title}》在书架中的条目及本地索引批注记录（不删除原始 PDF 文件）。")
                        .setPositiveButton("删除") { _, _ ->
                            val isDeletingCurrent = currentDocInfo?.docHash == doc.docHash
                            // 删除当前正在读的文献：先同步停掉所有协程、渲染器、弹窗和页面，绝不留悬空句柄
                            if (isDeletingCurrent) closeCurrentDocumentImmediately()
                            uiScope.launch {
                                withContext(WorkThreads.io) {
                                    try { db.deleteDoc(doc.docHash) } catch (_: Exception) {}
                                }
                                refreshShelfList()
                                if (isDeletingCurrent) {
                                    val remaining = withContext(WorkThreads.io) {
                                        try { db.listDocs() } catch (_: Exception) { emptyList() }
                                    }
                                    if (remaining.isNotEmpty()) {
                                        openExistingDoc(remaining.first())
                                    } else {
                                        showEmptyReaderHint("该文献已删除\n点击左上角「☰ 文献」导入新的 PDF")
                                    }
                                }
                                showLightToast("已删除文献记录")
                            }
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            })
            card.addView(metaRow)
            card.setOnClickListener {
                hideLeftShelf()
                openExistingDoc(doc)
            }
            leftShelfList.addView(card)
        }
    }

    /** 立即释放当前文档的所有后台任务、弹窗、渲染器与页面视图（主线程安全执行）。 */
    private fun closeCurrentDocumentImmediately() {
        docLoadGeneration++
        docOpenJob?.cancel()
        docOpenJob = null
        docPreloadJob?.cancel()
        docPreloadJob = null
        nearRenderJob?.cancel()
        nearRenderJob = null
        pageRenderJobs.values.forEach { it.cancel() }
        pageRenderJobs.clear()
        mainHandler.removeCallbacks(scrollWindowRunnable)
        cancelPendingNoteOpen()
        dismissAllPopupsSilently()
        // 清理未落库的已删文档笔画合并队列（防止稍后异步写到别的文档）
        inkSaveQueue.clearPending()
        try { pdfDoc?.session?.close() } catch (_: Throwable) {}
        pdfDoc = null
        currentDocInfo = null
        pageViews.values.forEach { runCatching { it.releaseResources() } }
        pageViews.clear()
        pageOuterContainers.clear()
        pageSizesPt.clear()
        pageTextCache.clear()
        pageStrokeCache.clear()
        highlightById.clear()
        lastPageWindowCenter = -1
        selectedIndexId = null
        currentPageVisible = 0
        pdfPagesColumn.removeAllViews()
        bitmapCache.evictAll()
        refreshIndexSidebar()
        updatePageIndicator()
    }

    private fun dismissAllPopupsSilently() {
        runCatching { activeNotePopup?.dismissSilently() }
        activeNotePopup = null
        activeNotePopupPage = null
        activeNotePopupIndexId = null
        pendingImagePopup = null
        runCatching { colorBarPopup?.dismiss() }
        colorBarPopup = null
        runCatching { activeTranslatePopup?.dismiss() }
        activeTranslatePopup = null
        activeTranslatePopupPage = null
    }

    private fun cancelPendingNoteOpen() {
        pendingNoteOpenRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingNoteOpenRunnable = null
    }

    private fun showEmptyReaderHint(message: String) {
        pdfPagesColumn.removeAllViews()
        val tv = TextView(this).apply {
            text = message
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(COLOR_MUTED)
            gravity = Gravity.CENTER
            setPadding(dp(24f), dp(80f), dp(24f), dp(80f))
        }
        pdfPagesColumn.addView(tv)
        docTitleView.text = "未打开文献"
        updatePageIndicator()
    }

    private fun makeDivider(): View {
        return View(this).apply {
            setBackgroundColor(COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(dp(1f), dp(28f)).apply {
                setMargins(dp(8f), 0, dp(8f), 0)
            }
        }
    }

    private fun addModeButton(parent: LinearLayout, mode: ToolMode, label: String) {
        val tv = toolButton(label, primary = false) { toolMode = mode }
        modeButtons[mode] = tv
        parent.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38f)).apply {
            marginEnd = dp(6f)
        })
    }

    /** 圆形图标工具按钮：圆圈内绘制矢量图标，选中时圆圈主题色描边高亮，不显示文字。 */
    private fun addCircleToolButton(parent: LinearLayout, mode: ToolMode, iconKind: Int) {
        val iconView = ToolIconView(this, iconKind).apply {
            layoutParams = FrameLayout.LayoutParams(dp(29f), dp(29f), Gravity.CENTER)
        }
        val container = FrameLayout(this).apply {
            tag = iconView
            addView(iconView)
            setOnClickListener { toolMode = mode }
        }
        modeButtons[mode] = container
        parent.addView(container, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply {
            marginEnd = dp(8f)
        })
    }

    private fun toolButton(label: String, primary: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(12f), 0, dp(12f), 0)
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { onClick() }
        }.also { tv ->
            applyBtnStyle(tv, primary)
        }
    }

    private fun compactTextBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_INK)
            gravity = Gravity.CENTER
            setPadding(dp(7f), 0, dp(7f), 0)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36f)).apply { marginEnd = dp(2f) }
        }
    }

    private fun applyBtnStyle(tv: TextView, active: Boolean) {
        if (active) {
            tv.setTextColor(Color.WHITE)
            tv.background = roundedBg(COLOR_PRIMARY, 9f)
        } else {
            tv.setTextColor(COLOR_INK)
            tv.background = roundedBg(Color.rgb(248, 250, 252), 9f, COLOR_BORDER, 1f)
        }
    }

    private fun refreshModeButtonStyles() {
        modeButtons.forEach { (mode, view) ->
            val active = mode == toolMode
            if (view is TextView) {
                applyBtnStyle(view, active)
            } else {
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (active) Color.rgb(238, 242, 255) else Color.WHITE)
                    setStroke(dp(if (active) 2.2f else 1.2f), if (active) COLOR_PRIMARY else Color.rgb(203, 213, 225))
                }
                view.background = bg
                (view.tag as? ToolIconView)?.active = active
            }
        }
        penColorDots.forEachIndexed { idx, view ->
            val selected = PEN_QUICK_COLORS[idx] == currentPenColor
            val strokeW = if (selected) dp(2.5f) else dp(1f)
            view.background = roundedBg(PEN_QUICK_COLORS[idx], 20f, if (selected) COLOR_PRIMARY else Color.WHITE, (strokeW / density))
        }
    }

    private fun applyPenWidth() {
        pageViews.values.forEach { it.penWidthPt = currentPenWidthPt }
        penWidthLabel?.text = "${"%.1f".format(currentPenWidthPt)}pt"
    }

    private fun roundedBg(fill: Int, radiusDp: Float, strokeColor: Int? = null, strokeWidthDp: Float = 0f): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * density
            if (strokeColor != null && strokeWidthDp > 0f) {
                setStroke((strokeWidthDp * density).toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun toggleIndexPanel(forceHide: Boolean = false) {
        val show = if (forceHide) false else (rightIndexPanel.visibility != View.VISIBLE)
        rightIndexPanel.visibility = if (show) View.VISIBLE else View.GONE
        indexToggleView?.text = if (show) "索引 ◂" else "索引 ▸"
        if (!show) activeNotePopup?.dismiss()
        if (userZoomFactor == null) resetFitWidth() else applyLayoutAndRenderForScale()
    }

    // ==================== 文档打开与页面渲染 ====================

    private fun openInitialDocument() {
        uiScope.launch {
            val docs = withContext(Dispatchers.IO) { try { db.listDocs() } catch (_: Exception) { emptyList() } }
            if (docs.isNotEmpty()) {
                openExistingDoc(docs.first())
            } else {
                openDemoPaper(forceOpenNew = false)
            }
        }
    }

    private fun openDemoPaper(forceOpenNew: Boolean) {
        docOpenJob?.cancel()
        docOpenJob = uiScope.launch {
            try {
                val targetFile = File(filesDir, "demo/attention_is_all_you_need_demo.pdf")
                withContext(Dispatchers.IO) { DemoPdfGenerator.generate(applicationContext, targetFile) }
                if (!targetFile.exists() || targetFile.length() == 0L) {
                    throw IllegalStateException("演示 PDF 生成失败")
                }
                openFileInternal(targetFile, "Attention Is All You Need（演示论文）", null)
            } catch (t: Throwable) {
                showLightToast("演示论文生成失败：${t.message}")
            }
        }
    }

    private fun openExistingDoc(info: PdfDocInfo) {
        val f = File(info.filePath)
        if (!f.exists()) {
            showLightToast("原文件路径不存在，请重新导入 PDF（索引仍保留在本地）")
            return
        }
        openFileInternal(f, info.title, info)
    }

    private fun openFileInternal(file: File, fallbackTitle: String, knownInfo: PdfDocInfo?) {
        val generation = ++docLoadGeneration
        docOpenJob?.cancel()
        docPreloadJob?.cancel()
        nearRenderJob?.cancel()
        pageRenderJobs.values.forEach { it.cancel() }
        pageRenderJobs.clear()
        cancelPendingNoteOpen()
        dismissAllPopupsSilently()

        uiScope.launch {
            try {
                showLightToast("正在打开 PDF…")
                // 切文档前先把上一篇文档尚未落库的合并笔画刷入后台数据库，不丢笔迹
                withContext(WorkThreads.io) {
                    try { inkSaveQueue.flushAll() } catch (_: Throwable) {}
                }

                // 所有 PDF 打开、SHA256、数据库读取与 N 页尺寸/笔画读取集中在一个后台 IO 任务中完成，主线程零等待
                val bundle = withContext(WorkThreads.io) {
                    val doc = PdfEngine.open(file)
                    val hash = try { PdfEngine.computeSha256(file) } catch (_: Exception) { "sha_${file.absolutePath.hashCode()}" }
                    val existing = knownInfo ?: try { db.getDoc(hash) } catch (_: Exception) { null }
                    val count = doc.pageCount.coerceAtLeast(1)
                    val info = PdfDocInfo(
                        docHash = hash,
                        title = if (existing != null && existing.title.isNotBlank()) existing.title else fallbackTitle.ifBlank { file.name },
                        filePath = file.absolutePath,
                        pageCount = count,
                        lastPage = (existing?.lastPage ?: 0).coerceIn(0, (count - 1).coerceAtLeast(0)),
                        lastScale = existing?.lastScale ?: 1f
                    )
                    try { db.upsertDoc(info) } catch (_: Exception) {}
                    val savedIndexes = try { db.getIndexes(hash) } catch (_: Exception) { emptyList() }
                    val sizes = arrayOfNulls<Pair<Float, Float>>(count)
                    for (p in 0 until count) {
                        sizes[p] = try { PdfEngine.pageSizePt(doc, p) } catch (_: Exception) { 595.28f to 841.89f }
                    }
                    val strokesMap = HashMap<Int, MutableList<InkStroke>>()
                    for (p in 0 until count) {
                        strokesMap[p] = try { db.getPageInk(hash, p) } catch (_: Exception) { mutableListOf() }
                    }
                    DocOpenBundle(
                        doc = doc, info = info, savedIndexes = savedIndexes,
                        sizes = sizes, strokesMap = strokesMap, filename = file.name
                    )
                }

                if (generation != docLoadGeneration) {
                    try { bundle.doc.session.close() } catch (_: Exception) {}
                    return@launch
                }

                // 关闭旧文档句柄放到后台 IO 线程（PdfSession.close 内部可能等待渲染锁，绝不在主线程等）
                val oldDoc = pdfDoc
                withContext(WorkThreads.io) {
                    try { oldDoc?.let { it.session.close() } } catch (_: Throwable) {}
                }
                if (generation != docLoadGeneration) {
                    try { bundle.doc.session.close() } catch (_: Exception) {}
                    return@launch
                }

                pdfDoc = bundle.doc
                currentDocInfo = bundle.info
                pageTextCache.clear()
                pageStrokeCache.clear()
                pageSizesPt.clear()
                pageViews.values.forEach { runCatching { it.releaseResources() } }
                pageViews.clear()
                pageOuterContainers.clear()
                highlightById.clear()
                bitmapCache.evictAll()

                bundle.strokesMap.forEach { (k, v) -> pageStrokeCache[k] = v }
                for (p in 0 until bundle.info.pageCount) {
                    pageSizesPt[p] = bundle.sizes[p] ?: (595.28f to 841.89f)
                }
                bundle.savedIndexes.forEach { highlightById[it.indexId] = it }

                val firstSize = pageSizesPt[0] ?: (595.28f to 841.89f)
                val defaultScale = computeFitPxPerPt(firstSize.first)
                currentPxPerPt = defaultScale
                currentPageVisible = bundle.info.lastPage
                lastPageWindowCenter = -1
                updatePageIndicator()
                docTitleView.text = bundle.info.title

                // 先只把包含起始页的窗口页挂载出来，立即展示、立即可写可划，不等全部占位页入列
                pdfPagesColumn.removeAllViews()
                val startRange = PageWindowPlanner.mountRange(bundle.info.lastPage, bundle.info.pageCount)
                for (p in startRange) {
                    ensureOuterInColumn(p)
                    mountPage(p)
                }
                refreshIndexSidebar()
                pdfScrollView.post {
                    if (generation != docLoadGeneration) return@post
                    pdfScrollView.scrollTo(0, estimatedOffsetForPage(bundle.info.lastPage))
                    syncPageWindow(force = true)
                    renderNearPages(currentCenterPage())
                }

                // 其余页的外层轻量占位容器分帧批量挂载（每批 32 个让出主线程一帧，滚动条长度立即准确且全程不卡）
                val genNow = generation
                uiScope.launch {
                    var p = 0
                    while (p < bundle.info.pageCount) {
                        if (genNow != docLoadGeneration || !isActive) return@launch
                        val end = minOf(bundle.info.pageCount, p + 32)
                        while (p < end) {
                            ensureOuterInColumn(p)
                            p++
                        }
                        kotlinx.coroutines.yield()
                    }
                    if (genNow == docLoadGeneration) {
                        pdfScrollView.post {
                            if (genNow != docLoadGeneration) return@post
                            pdfScrollView.scrollTo(0, estimatedOffsetForPage(bundle.info.lastPage))
                            syncPageWindow(force = true)
                        }
                    }
                }

                startBackgroundTextAndBitmapPreload(bundle.info.pageCount, generation)
            } catch (t: Throwable) {
                CrashLogger.record(applicationContext, Thread.currentThread(), t)
                t.printStackTrace()
                showLightToast("打开 PDF 失败：${t.message ?: "文件格式不支持"}")
            }
        }
    }

    /** 所有页面数据批量装载临时容器（内部使用，避免主线程 IO）。 */
    private class DocOpenBundle(
        val doc: PdfDoc,
        val info: PdfDocInfo,
        val savedIndexes: List<InkIndex>,
        val sizes: Array<Pair<Float, Float>?>,
        val strokesMap: HashMap<Int, MutableList<InkStroke>>,
        val filename: String
    )

    private fun ensureOuterInColumn(p: Int): FrameLayout {
        pageOuterContainers[p]?.let { existing ->
            if (existing.parent !== pdfPagesColumn) {
                (existing.parent as? ViewGroup)?.removeView(existing)
                pdfPagesColumn.addView(existing, childInsertIndexForPage(p))
            }
            return existing
        }
        val sizePt = pageSizesPt[p] ?: (595.28f to 841.89f)
        val wPx = (sizePt.first * currentPxPerPt).toInt().coerceAtLeast(64)
        val hPx = (sizePt.second * currentPxPerPt).toInt().coerceAtLeast(64)
        val outer = FrameLayout(this).apply {
            tag = p
            layoutParams = LinearLayout.LayoutParams(wPx, hPx).apply { bottomMargin = dp(18f) }
            // 用细边框代替实时 elevation 阴影，零 GPU 阴影离屏渲染开销
            background = roundedBg(Color.WHITE, 2f, COLOR_BORDER, 1f)
            elevation = 0f
        }
        pageOuterContainers[p] = outer
        pdfPagesColumn.addView(outer, childInsertIndexForPage(p))
        return outer
    }

    /** pdfPagesColumn 中所有子 View 均按页码升序排列；二分查找 page = p 应插入的下标。 */
    private fun childInsertIndexForPage(p: Int): Int {
        val n = pdfPagesColumn.childCount
        var lo = 0
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val midPage = pdfPagesColumn.getChildAt(mid).tag as? Int ?: Int.MAX_VALUE
            if (midPage < p) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun estimatedOffsetForPage(page: Int): Int {
        val p = page.coerceIn(0, (currentDocInfo?.pageCount ?: 1) - 1)
        val marginBottom = dp(18f)
        var y = dp(16f)
        for (i in 0 until p) {
            val sizePt = pageSizesPt[i] ?: (595.28f to 841.89f)
            y += (sizePt.second * currentPxPerPt).toInt().coerceAtLeast(64) + marginBottom
        }
        return y.coerceAtLeast(0)
    }

    private fun currentCenterPage(): Int {
        val info = currentDocInfo ?: return 0
        val n = info.pageCount
        if (n <= 1) return 0
        // 纯算术估算当前 scrollY 落在哪一页（O(n) 简单加法或近似公式，不碰 View 测量），极快
        val scrollY = pdfScrollView.scrollY
        val targetY = scrollY + dp(120f)
        var acc = dp(16f)
        val mb = dp(18f)
        for (p in 0 until n) {
            val sizePt = pageSizesPt[p] ?: (595.28f to 841.89f)
            val h = (sizePt.second * currentPxPerPt).toInt().coerceAtLeast(64)
            if (targetY <= acc + h) return p
            acc += h + mb
        }
        return (n - 1).coerceAtLeast(0)
    }

    private fun setupPdfScrollListener() {
        pdfScrollView.viewTreeObserver.addOnScrollChangedListener {
            // 滚动过程中节流：80ms 最多处理一次窗口挂载检查，且主线程只做轻量判断
            val now = SystemClock.uptimeMillis()
            if (now - lastScrollWindowRunAt >= 90L) {
                lastScrollWindowRunAt = now
                syncPageWindow(false)
            } else {
                mainHandler.removeCallbacks(scrollWindowRunnable)
                mainHandler.postDelayed(scrollWindowRunnable, 90L)
            }
        }
    }

    private var lastScrollWindowRunAt: Long = 0L

    /** 页面挂载窗口同步：只让可视区附近 ±窗口内的页保持真实 PdfPageView，远页卸载回收，同时同步页码。 */
    private fun syncPageWindow(force: Boolean) {
        val info = currentDocInfo ?: return
        val center = currentCenterPage()
        currentPageVisible = center
        updatePageIndicator()

        val protectedPages = mutableSetOf<Int>()
        activeNotePopupPage?.let { pv ->
            if (activeNotePopup?.isShowing() == true) protectedPages.add(pv.pageIndex)
        }
        val mountRange = PageWindowPlanner.mountRange(center, info.pageCount)
        val windowChanged = force || center != lastPageWindowCenter
        lastPageWindowCenter = center

        // 只确保挂载窗口内的 outer 就位；其余 outer 由分帧协程平滑入列，不在主线程一次性全量 addView
        for (p in mountRange) {
            ensureOuterInColumn(p)
            mountPage(p)
        }
        // 卸载超半径页（上限 KEEP_RADIUS，预留滚动缓冲区避免来回滚动反复创建）
        val mountedSnapshot = pageViews.keys.toList()
        for (p in mountedSnapshot) {
            if (PageWindowPlanner.shouldUnload(p, center, info.pageCount, protectedPages = protectedPages)) {
                unmountPage(p)
            }
        }
        if (windowChanged) renderNearPages(center)
    }

    private fun mountPage(p: Int) {
        val info = currentDocInfo ?: return
        val hash = info.docHash
        val outer = ensureOuterInColumn(p)
        val existing = pageViews[p]
        if (existing != null && existing.parent === outer) return

        val sizePt = pageSizesPt[p] ?: (595.28f to 841.89f)
        val wPx = (sizePt.first * currentPxPerPt).toInt().coerceAtLeast(64)
        val hPx = (sizePt.second * currentPxPerPt).toInt().coerceAtLeast(64)
        val pv = PdfPageView(this@MainActivity)
        pv.bind(hash, p, sizePt.first, sizePt.second,
            highlightById.values.filter { it.pageIndex == p },
            pageStrokeCache[p] ?: emptyList()
        )
        // bind 会把 toolMode 设为当前值，若默认即相同需强制同步一次 inkPadView.mode
        pv.inkPadView.mode = toolMode
        pv.toolMode = toolMode
        pv.penColor = currentPenColor
        pv.penWidthPt = currentPenWidthPt
        pv.fingerDrawingEnabled = fingerDrawingEnabled
        pv.shapeHoldEnabled = shapeHoldEnabled
        pv.highlightWidthScale = RenderAccelPrefs.getHighlightWidthScale(this@MainActivity)
        pv.callbacks = pageCallbacks
        pageTextCache[p]?.let { pv.setPageText(it) }
        pv.applyHardwareLayerAcceleration(RenderAccelPrefs.isOverlayGpuLayerEnabled(this@MainActivity))
        pv.onMissingPageText = { pageView, pointsPt -> loadPageTextAndRetrySelection(pageView, pointsPt) }

        outer.removeAllViews()
        val lp = FrameLayout.LayoutParams(wPx, hPx)
        outer.addView(pv, lp)
        outer.layoutParams?.let { lpOuter ->
            if (lpOuter.width != wPx || lpOuter.height != hPx) {
                lpOuter.width = wPx
                lpOuter.height = hPx
                outer.layoutParams = lpOuter
            }
        }
        pv.layoutParams?.let { pvLp ->
            pvLp.width = wPx
            pvLp.height = hPx
        }
        pv.tag = outer
        pv.applyScale(currentPxPerPt)
        pageViews[p] = pv

        val cacheKey = "$hash:$p:$wPx"
        val cached = bitmapCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            pv.setRenderedBitmap(cached)
        }
        // 文本层若尚未就绪，挂载即高优先后台提取（用户一划即可识别）
        if (!pageTextCache.containsKey(p)) prefetchPageTextNow(p)
    }

    private fun unmountPage(p: Int) {
        val pv = pageViews.remove(p) ?: return
        if (activeNotePopupPage === pv && activeNotePopup?.isShowing() == true) {
            // 弹窗所在页不卸载，保护浮窗宿主
            pageViews[p] = pv
            return
        }
        pageRenderJobs.remove(p)?.cancel()
        pv.releaseResources()
        val outer = pv.tag as? ViewGroup ?: pageOuterContainers[p]
        try { outer?.removeView(pv) } catch (_: Throwable) {}
    }

    private fun loadPageTextAndRetrySelection(pageView: PdfPageView, pointsPt: List<PointF>) {
        val doc = pdfDoc ?: return
        val hash = currentDocInfo?.docHash ?: return
        val p = pageView.pageIndex
        val gen = docLoadGeneration
        uiScope.launch {
            val model = withContext(WorkThreads.io) {
                try { PdfEngine.pageText(doc, p) } catch (_: Exception) { null }
            } ?: return@launch
            if (gen != docLoadGeneration || currentDocInfo?.docHash != hash) return@launch
            pageTextCache[p] = model
            pageViews[p]?.setPageText(model)
            // 若该页当前挂载的仍是同一 View 实例，立即重试识别该笔划过的区域
            if (pageViews[p] === pageView && !model.text.isNullOrEmpty()) {
                pageView.retrySelectionNow(pointsPt)
            }
        }
    }

    private val priorityTextPages = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
    private fun prefetchPageTextNow(page: Int) {
        val doc = pdfDoc ?: return
        val hash = currentDocInfo?.docHash ?: return
        if (!priorityTextPages.add(page)) return
        uiScope.launch {
            try {
                val model = withContext(WorkThreads.io) { PdfEngine.pageText(doc, page) }
                if (currentDocInfo?.docHash == hash) {
                    pageTextCache[page] = model
                    pageViews[page]?.setPageText(model)
                }
            } catch (_: Throwable) {
            } finally {
                priorityTextPages.remove(page)
            }
        }
    }

    private fun computeFitPxPerPt(pageWidthPt: Float): Float {
        // 用阅读区预计宽度计算适应宽度的 px/pt：屏宽 - 右栏宽 - 左右留白
        val screenW = resources.displayMetrics.widthPixels
        val rightPanelW = if (rightIndexPanel.visibility == View.VISIBLE) dp(310f) else 0
        val availW = (screenW - rightPanelW - dp(40f)).coerceAtLeast(dp(220f))
        return (availW.toFloat() / pageWidthPt.coerceAtLeast(1f)).coerceIn(0.6f, 4.5f)
    }

    private fun resetFitWidth() {
        userZoomFactor = null
        zoomLabelView?.text = "适应宽"
        applyLayoutAndRenderForScale()
    }

    private fun adjustZoom(multiplier: Float) {
        val base = userZoomFactor ?: 1f
        val next = (base * multiplier).coerceIn(0.6f, 3.2f)
        userZoomFactor = next
        val percent = (next * 100f).toInt()
        zoomLabelView?.text = "$percent%"
        applyLayoutAndRenderForScale()
    }

    private fun applyLayoutAndRenderForScale() {
        val info = currentDocInfo ?: return
        val scale: Float
        run {
            val firstSize = pageSizesPt[0] ?: (595.28f to 841.89f)
            val baseFit = computeFitPxPerPt(firstSize.first)
            scale = if (userZoomFactor != null) (baseFit * (userZoomFactor ?: 1f)).coerceIn(0.5f, 6f) else baseFit
        }
        currentPxPerPt = scale

        // 主线程只按内存中已缓存的尺寸批量更新容器与已挂载页的宽高，不做逐页 IO 切换，也不全量渲染位图
        for (p in 0 until info.pageCount) {
            val sizePt = pageSizesPt[p] ?: continue
            val wPx = (sizePt.first * scale).toInt().coerceAtLeast(64)
            val hPx = (sizePt.second * scale).toInt().coerceAtLeast(64)
            val outer = pageOuterContainers[p]
            if (outer != null) {
                val lp = outer.layoutParams
                if (lp != null && (lp.width != wPx || lp.height != hPx)) {
                    lp.width = wPx
                    lp.height = hPx
                    outer.layoutParams = lp
                }
            }
            val pv = pageViews[p]
            if (pv != null) {
                pv.penWidthPt = currentPenWidthPt
                pv.applyScale(scale)
            }
        }
        pdfPagesColumn.requestLayout()
        // 只渲染当前可见附近的页，其他页等滚过去按需渲染
        syncPageWindow(force = true)
        renderNearPages(currentCenterPage())
    }

    private fun startBackgroundTextAndBitmapPreload(pageCount: Int, generation: Int) {
        // 只后台顺序预取文本层（供荧光划词秒识别），绝不预渲染全部页位图！
        docPreloadJob?.cancel()
        docPreloadJob = uiScope.launch {
            val doc = pdfDoc ?: return@launch
            val hash = currentDocInfo?.docHash ?: return@launch
            for (p in 0 until pageCount) {
                if (generation != docLoadGeneration || !isActive) return@launch
                if (pageTextCache.containsKey(p)) continue
                // 当前可见页 ±2 交给 mountPage 的高优先后台提取处理
                if (kotlin.math.abs(p - currentPageVisible) <= 2) {
                    prefetchPageTextNow(p)
                    continue
                }
                try {
                    val model = withContext(WorkThreads.io) {
                        try { PdfEngine.pageText(doc, p) } catch (_: Exception) { null }
                    } ?: continue
                    if (generation != docLoadGeneration || !isActive) return@launch
                    pageTextCache[p] = model
                    pageViews[p]?.setPageText(model)

                    val repaired = withContext(WorkThreads.compute) {
                        computeAnchorRepairsForPage(p, model)
                    }
                    if (repaired.isNotEmpty() && generation == docLoadGeneration) {
                        repaired.forEach { highlightById[it.indexId] = it }
                        withContext(WorkThreads.io) {
                            repaired.forEach { idx -> try { db.upsertIndex(idx) } catch (_: Exception) {} }
                        }
                        pageViews[p]?.setHighlights(highlightById.values.filter { it.pageIndex == p })
                    }
                    kotlinx.coroutines.delay(15L)
                } catch (_: Throwable) {}
            }
        }
    }

    /** 纯后台计算的锚点自愈：返回需要更新的高亮项列表（无改动返回空列表），不触碰任何 View 或数据库。 */
    private fun computeAnchorRepairsForPage(pageIndex: Int, model: PageTextModel): List<InkIndex> {
        if (model.text.isBlank()) return emptyList()
        val pageItems = highlightById.values.filter { it.pageIndex == pageIndex }
        if (pageItems.isEmpty()) return emptyList()
        val changedList = mutableListOf<InkIndex>()
        for (item in pageItems) {
            val s = item.charStart.coerceIn(0, model.text.length)
            val e = item.charEnd.coerceIn(s, model.text.length)
            val currentText = if (e > s) model.text.substring(s, e).trim() else ""
            val expected = item.quotedText.trim()
            if (expected.isBlank() || currentText == expected) continue
            val searchStart = if (item.prefix.isNotBlank()) model.text.indexOf(item.prefix.takeLast(12)) else -1
            var idx = if (searchStart >= 0) model.text.indexOf(expected, searchStart) else -1
            if (idx < 0) idx = model.text.indexOf(expected)
            if (idx >= 0) {
                val endIdx = (idx + expected.length).coerceAtMost(model.text.length)
                item.charStart = idx
                item.charEnd = endIdx
                item.quads = model.quadsForRange(idx, endIdx)
                item.textHash = Integer.toHexString(expected.hashCode())
                changedList.add(item)
            }
        }
        return changedList
    }

    private fun refreshVisibleHighlights() {
        val byPage = highlightById.values.groupBy { it.pageIndex }
        for ((p, pv) in pageViews) {
            pv.setHighlights(byPage[p] ?: emptyList())
        }
    }

    private fun ensurePageMounted(p: Int): PdfPageView? {
        pageViews[p]?.let { return it }
        ensureOuterInColumn(p)
        mountPage(p)
        val pv = pageViews[p]
        if (pv != null) renderNearPages(p)
        return pv
    }

    private fun goToPage(page: Int, smooth: Boolean = true, openNote: Boolean = false) {
        val info = currentDocInfo ?: return
        val targetPage = page.coerceIn(0, (info.pageCount - 1).coerceAtLeast(0))
        currentPageVisible = targetPage
        updatePageIndicator()
        val outer = ensureOuterInColumn(targetPage)
        ensurePageMounted(targetPage)
        val scrollTarget = if (outer.top > 0) outer.top else estimatedOffsetForPage(targetPage)
        if (smooth) pdfScrollView.smoothScrollTo(0, scrollTarget) else pdfScrollView.scrollTo(0, scrollTarget)
        uiScope.launch(WorkThreads.io) {
            try { db.updateDocPosition(info.docHash, targetPage, currentPxPerPt) } catch (_: Exception) {}
        }
        renderNearPages(targetPage)
    }

    private fun updatePageIndicator() {
        val count = currentDocInfo?.pageCount ?: 1
        pageIndicatorView?.text = "${currentPageVisible + 1} / ${count.coerceAtLeast(1)}"
    }

    // ==================== 设置面板（收纳缩放、翻页、笔宽、防误触、翻译、导出与加速） ====================

    private fun showSettingsDialog() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(8f), dp(18f), dp(6f))
            setBackgroundColor(Color.WHITE)
        }
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun makeLabel(text: String): TextView = TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(COLOR_INK)
            setPadding(0, 0, dp(12f), 0)
        }

        fun labelRow(label: String, buildRight: (LinearLayout) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val lpLabel = LinearLayout.LayoutParams(dp(74f), ViewGroup.LayoutParams.WRAP_CONTENT)
            row.addView(makeLabel(label), lpLabel)
            val rightBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
            }
            buildRight(rightBox)
            row.addView(rightBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5f)
                bottomMargin = dp(5f)
            })
        }

        fun stepBtn(text: String, onClick: () -> Unit): TextView {
            return compactTextBtn(text) { onClick() }.apply {
                background = roundedBg(Color.rgb(241, 245, 249), 8f)
                textSize = 14f
            }
        }

        fun valueText(init: String): TextView = TextView(this).apply {
            text = init
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(COLOR_INK)
            gravity = Gravity.CENTER
            setPadding(dp(6f), 0, dp(6f), 0)
        }

        // 缩放：− / 适应宽 / ＋
        labelRow("缩放") { box ->
            box.addView(stepBtn("−") { adjustZoom(0.85f) })
            zoomLabelView = valueText(if (userZoomFactor == null) "适应宽" else "${(userZoomFactor!! * 100f).toInt()}%").apply {
                setOnClickListener { resetFitWidth() }
            }
            box.addView(zoomLabelView, LinearLayout.LayoutParams(0, dp(36f), 1f))
            box.addView(stepBtn("＋") { adjustZoom(1.18f) })
        }

        // 翻页：‹ / 1 / N / ›
        labelRow("翻页") { box ->
            box.addView(stepBtn("‹") { goToPage((currentPageVisible - 1).coerceAtLeast(0)) })
            pageIndicatorView = valueText("${currentPageVisible + 1} / ${(currentDocInfo?.pageCount ?: 1).coerceAtLeast(1)}")
            box.addView(pageIndicatorView, LinearLayout.LayoutParams(0, dp(36f), 1f))
            box.addView(stepBtn("›") { goToPage(currentPageVisible + 1) })
        }

        // 笔宽
        labelRow("笔宽") { box ->
            box.addView(stepBtn("−") {
                currentPenWidthPt = (currentPenWidthPt - 0.4f).coerceIn(1.0f, 8f)
                applyPenWidth()
            })
            penWidthLabel = valueText("${"%.1f".format(currentPenWidthPt)}pt")
            box.addView(penWidthLabel, LinearLayout.LayoutParams(0, dp(36f), 1f))
            box.addView(stepBtn("＋") {
                currentPenWidthPt = (currentPenWidthPt + 0.4f).coerceIn(1.0f, 8f)
                applyPenWidth()
            })
        }

        // 荧光宽度
        var hlScale = RenderAccelPrefs.getHighlightWidthScale(this)
        labelRow("荧光宽") { box ->
            val hlLabel = valueText(String.format(java.util.Locale.US, "%.1fx", hlScale))
            box.addView(stepBtn("−") {
                hlScale = ((hlScale - 0.1f) * 10f).toInt() / 10f
                hlScale = hlScale.coerceIn(0.8f, 2.2f)
                hlLabel.text = String.format(java.util.Locale.US, "%.1fx", hlScale)
                RenderAccelPrefs.setHighlightWidthScale(this, hlScale)
                pageViews.values.forEach { it.highlightWidthScale = hlScale }
            })
            box.addView(hlLabel, LinearLayout.LayoutParams(0, dp(36f), 1f))
            box.addView(stepBtn("＋") {
                hlScale = ((hlScale + 0.1f) * 10f).toInt() / 10f
                hlScale = hlScale.coerceIn(0.8f, 2.2f)
                hlLabel.text = String.format(java.util.Locale.US, "%.1fx", hlScale)
                RenderAccelPrefs.setHighlightWidthScale(this, hlScale)
                pageViews.values.forEach { it.highlightWidthScale = hlScale }
            })
        }

        // 手指书写开关（无冗长说明）
        labelRow("手指书写") { box ->
            box.addView(Switch(this).apply {
                isChecked = fingerDrawingEnabled
                setOnCheckedChangeListener { _, isChecked ->
                    fingerDrawingEnabled = isChecked
                    pageViews.values.forEach { it.fingerDrawingEnabled = isChecked }
                    getSharedPreferences("ink_write_prefs", Context.MODE_PRIVATE).edit()
                        .putBoolean("finger_drawing_enabled", isChecked).apply()
                }
            })
        }

        // 停顿成形开关
        labelRow("停顿成形") { box ->
            box.addView(Switch(this).apply {
                isChecked = shapeHoldEnabled
                setOnCheckedChangeListener { _, isChecked ->
                    shapeHoldEnabled = isChecked
                    pageViews.values.forEach { it.shapeHoldEnabled = isChecked }
                    getSharedPreferences("ink_write_prefs", Context.MODE_PRIVATE).edit()
                        .putBoolean("shape_hold_enabled", isChecked).apply()
                }
            })
        }

        // 翻译（统一走腾讯混元本地离线模型；API 暂不启用、不暴露入口）
        labelRow("翻译") { box ->
            translateModeToggleView = compactTextBtn("混元本地") { showLocalModelDialog() }.apply {
                background = roundedBg(Color.rgb(238, 242, 255), 8f)
                setTextColor(COLOR_PRIMARY)
            }
            box.addView(translateModeToggleView)
            box.addView(compactTextBtn("权重") { showLocalModelDialog() }.apply {
                background = roundedBg(Color.rgb(241, 245, 249), 8f)
            })
        }

        // 底部 4 个短工具按钮：索引 / 导出 / 加速 / 日志
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, dp(2f))
        }
        indexToggleView = compactTextBtn("索引") { toggleIndexPanel() }.apply { background = roundedBg(COLOR_PRIMARY, 8f); setTextColor(Color.WHITE) }
        val exportBtn = compactTextBtn("导出") { exportPdfWithAnnotations() }.apply { background = roundedBg(Color.rgb(241, 245, 249), 8f) }
        val accelBtn = compactTextBtn("加速") { startActivity(Intent(this, GpuAccelActivity::class.java)) }.apply { background = roundedBg(Color.rgb(241, 245, 249), 8f) }
        val crashCount = try { CrashLogger.listCrashLogs(this).size } catch (_: Throwable) { 0 }
        val crashBtn = compactTextBtn("日志") { showCrashLogDialog() }.apply {
            background = roundedBg(Color.rgb(241, 245, 249), 8f)
            if (crashCount > 0) setTextColor(Color.rgb(220, 38, 38))
        }
        for (b in listOf(indexToggleView!!, exportBtn, accelBtn, crashBtn)) {
            toolRow.addView(b, LinearLayout.LayoutParams(0, dp(36f), 1f).apply { marginEnd = dp(8f) })
        }
        root.addView(toolRow)

        AlertDialog.Builder(this)
            .setTitle("设置")
            .setView(scroll)
            .setPositiveButton("完成", null)
            .show()
    }

    private fun renderNearPages(centerPage: Int) {
        val info = currentDocInfo ?: return
        val doc = pdfDoc ?: return
        val radius = if (RenderAccelPrefs.isPrefetchEnabled(this@MainActivity)) 2 else 1
        val candidates = (centerPage - radius..centerPage + radius).filter { it in 0 until info.pageCount }
        for (p in candidates) {
            // 只给已挂载的可见附近页面渲染位图
            if (pageViews[p] == null) continue
            val running = pageRenderJobs[p]
            if (running != null && running.isActive) continue
            val sizePt = pageSizesPt[p] ?: continue
            val widthPx = (sizePt.first * currentPxPerPt).toInt().coerceAtLeast(64)
            val hash = info.docHash
            val cacheKey = "$hash:$p:$widthPx"
            val cached = bitmapCache.get(cacheKey)
            if (cached != null && !cached.isRecycled) {
                pageViews[p]?.setRenderedBitmap(cached)
                continue
            }
            val job = uiScope.launch {
                try {
                    val bmp = withContext(WorkThreads.render) { PdfEngine.renderPage(doc, p, widthPx, 1f) }
                    if (isActive && currentDocInfo?.docHash == hash && !bmp.isRecycled) {
                        bitmapCache.put(cacheKey, bmp)
                        pageViews[p]?.setRenderedBitmap(bmp)
                    } else if (!bmp.isRecycled) {
                        bmp.recycle()
                    }
                } catch (t: Throwable) {
                    // 忽略取消或单页渲染异常
                } finally {
                    if (pageRenderJobs[p] === coroutineContext[Job]) pageRenderJobs.remove(p)
                }
            }
            pageRenderJobs[p] = job
        }
    }

    private val pageCallbacks = object : PdfPageView.Callbacks {
        override fun onHighlightDraftCreated(draft: InkIndex, anchorScreenRect: Rect) {
            handleHighlightDraftCreated(draft, anchorScreenRect)
        }

        override fun onHighlightClicked(item: InkIndex, anchorInPageView: RectF) {
            // 点击高亮只更新选中态颜色（不重建侧栏 View 树），并直接打开笔记浮窗
            selectedIndexId = item.indexId
            updateSidebarSelectionStyles()
            val pv = pageViews[item.pageIndex] ?: ensurePageMounted(item.pageIndex) ?: return
            val stored = highlightById[item.indexId] ?: return
            openNotePopupFor(stored, pv, getAnchorRectInPage(stored, pv) ?: anchorInPageView)
        }

        override fun onTranslateRequested(pageView: PdfPageView, text: String, anchorInPageView: RectF) {
            startTranslateInPage(text, pageView, anchorInPageView)
        }

        override fun onFreeInkChanged(pageIndex: Int, strokes: List<InkStroke>) {
            val info = currentDocInfo ?: return
            val snapshot = strokes.map { it.copyDeep() }
            pageStrokeCache[pageIndex] = snapshot.toMutableList()
            // 高频落笔/擦除只提交到后台去抖合并队列，不再每笔都全量 JSON 编码并写 SQLite
            inkSaveQueue.submit(pageIndex, PendingInk(info.docHash, snapshot))
        }

        override fun onPalmRejected() {
            // 防误触静默拦截，不震动也不刷 Toast（保持书写沉浸感）
        }

        override fun onPenModeRequestFromInkPad(mode: ToolMode) {
            toolMode = mode
        }
    }

    private fun getAnchorRectInPage(item: InkIndex, pv: PdfPageView): RectF? {
        return pv.getHighlightRectInView(item.indexId)
    }

    // ==================== 荧光高亮与选色条 ====================

    private fun handleHighlightDraftCreated(draft: InkIndex, anchorScreenRect: Rect) {
        val info = currentDocInfo ?: return
        uiScope.launch {
            // 若与已有高亮重叠度极高（重复划同一处），复用已有高亮，避免叠加重影导致找不到唯一索引
            val existingSame = highlightById.values.firstOrNull { old ->
                old.pageIndex == draft.pageIndex && overlapRatio(old.quads, draft.quads) > 0.72f
            }

            val target: InkIndex
            if (existingSame != null) {
                target = existingSame
            } else {
                val newSeq = withContext(Dispatchers.IO) { db.nextSeqNo(info.docHash) }
                target = draft.copy(seqNo = newSeq)
                highlightById[target.indexId] = target
                withContext(Dispatchers.IO) { db.upsertIndex(target) }
            }
            // 注意：刚划出的高亮本身没有笔记，只显示荧光（hasAnyNote()==false），不显示小笔图标
            refreshVisibleHighlights()
            refreshIndexSidebar(highlightId = target.indexId)

            // 松手弹出选色条（默认黄已显示，选色立即改色）
            showColorBarFor(target, anchorScreenRect)
        }
    }

    private fun showColorBarFor(target: InkIndex, anchorScreenRect: Rect) {
        val anchorView = pageViews[target.pageIndex] ?: ensurePageMounted(target.pageIndex) ?: pdfScrollView
        if (colorBarPopup?.isShowing() == true) colorBarPopup?.dismiss()
        val bar = ColorBarPopup(anchorView)
        colorBarPopup = bar
        try {
            bar.show(anchorScreenRect) { pickedColor ->
                if (highlightById[target.indexId] == null) return@show
                val cur = highlightById[target.indexId] ?: target
                cur.color = pickedColor
                highlightById[target.indexId] = cur
                uiScope.launch(WorkThreads.io) { try { db.upsertIndex(cur) } catch (_: Exception) {} }
                refreshVisibleHighlights()
                refreshIndexSidebar(highlightId = cur.indexId)
            }
        } catch (t: Throwable) {
            CrashLogger.record(applicationContext, Thread.currentThread(), t)
        }
    }

    private fun overlapRatio(a: List<RectF>, b: List<RectF>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        fun area(list: List<RectF>) = list.sumOf { (it.width() * it.height()).toDouble() }.toFloat()
        var inter = 0f
        for (ra in a) {
            for (rb in b) {
                val w = minOf(ra.right, rb.right) - maxOf(ra.left, rb.left)
                val h = minOf(ra.bottom, rb.bottom) - maxOf(ra.top, rb.top)
                if (w > 0 && h > 0) inter += w * h
            }
        }
        val union = area(a) + area(b) - inter
        return if (union <= 0f) 0f else inter / union
    }

    // ==================== 右侧索引栏与双向回溯 ====================

    /** 单张索引卡片的轻量 View 引用持有器：跨刷新复用实例，只更新变化的字段。 */
    private class SidebarCardHolder(
        val root: LinearLayout,
        val colorBar: View,
        val titleTv: TextView,
        val badgeTv: TextView,
        val quoteTv: TextView,
        val summaryTv: TextView
    ) {
        var currentIndexId: String = ""
        var boundSelected: Boolean? = null
        var boundColor: Int? = null
    }

    private fun refreshIndexSidebar(highlightId: String? = null) {
        if (highlightId != null) selectedIndexId = highlightId
        val items = highlightById.values.sortedWith(compareBy<InkIndex> { it.pageIndex }.thenBy { it.quads.firstOrNull()?.top ?: 0f })
        val countText = "批注索引（${items.size}）· 带✏️笔记 ${items.count { it.hasAnyNote() }}"
        if (indexCountView.text.toString() != countText) indexCountView.text = countText

        if (items.isEmpty()) {
            sidebarHolders.values.forEach { runCatching { indexListColumn.removeView(it.root) } }
            sidebarHolders.clear()
            pageCardViews.clear()
            sidebarHolderOrder.clear()
            val empty = sidebarEmptyView ?: TextView(this).apply {
                text = "还没有荧光索引\n\n切换到荧光笔，在论文文字上划过：\n1. 划过显示淡灰色预览\n2. 松手变黄并弹出选色条\n3. 点击黄色高亮写入你的想法"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(COLOR_MUTED)
                setLineSpacing(dp(3f).toFloat(), 1f)
                setPadding(dp(8f), dp(12f), dp(8f), dp(12f))
            }.also { sidebarEmptyView = it }
            if (empty.parent !== indexListColumn) {
                indexListColumn.removeAllViews()
                indexListColumn.addView(empty)
            }
            return
        }

        val empty = sidebarEmptyView
        if (empty != null && empty.parent === indexListColumn) {
            indexListColumn.removeView(empty)
        }

        val incomingIds = items.map { it.indexId }
        val plan = SidebarDiff.plan(sidebarHolderOrder, incomingIds)

        plan.toRemoveIds.forEach { id ->
            sidebarHolders.remove(id)?.let { holder -> runCatching { indexListColumn.removeView(holder.root) } }
            pageCardViews.remove(id)
        }

        items.forEach { item ->
            val holder = sidebarHolders[item.indexId] ?: buildSidebarCardHolder(item).also { sidebarHolders[item.indexId] = it }
            bindSidebarCard(holder, item, isSelected = item.indexId == selectedIndexId)
            pageCardViews[item.indexId] = holder.root
        }

        if (plan.needsReorder) {
            // 仅当顺序真的发生变化时才重排容器（View 实例全部复用，不重新创建）
            indexListColumn.removeAllViews()
            for (id in plan.newOrder) {
                sidebarHolders[id]?.let { indexListColumn.addView(it.root) }
            }
        }
        sidebarHolderOrder = plan.newOrder.toMutableList()
    }

    private fun updateSidebarSelectionStyles() {
        for ((id, holder) in sidebarHolders) {
            val selected = id == selectedIndexId
            if (holder.boundSelected != selected) {
                holder.boundSelected = selected
                holder.root.background = roundedBg(
                    if (selected) 0xFFEEF2FF.toInt() else Color.WHITE,
                    10f,
                    if (selected) COLOR_PRIMARY else COLOR_BORDER,
                    if (selected) 1.6f else 1f
                )
            }
        }
    }

    private fun buildSidebarCardHolder(item: InkIndex): SidebarCardHolder {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(9f)
            }
            elevation = 0f
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val colorBar = View(this)
        topRow.addView(colorBar, LinearLayout.LayoutParams(dp(5f), dp(18f)).apply { marginEnd = dp(7f) })
        val titleTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(COLOR_INK)
        }
        topRow.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val badgeTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
        }
        topRow.addView(badgeTv)
        card.addView(topRow)

        val quoteTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.rgb(55, 65, 81))
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = roundedBg(Color.rgb(249, 250, 251), 6f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7f)
            }
        }
        card.addView(quoteTv)

        val summaryTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(6f), 0, dp(4f))
        }
        card.addView(summaryTv)

        val holder = SidebarCardHolder(card, colorBar, titleTv, badgeTv, quoteTv, summaryTv)
        holder.currentIndexId = item.indexId

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(2f), 0, 0)
        }
        btnRow.addView(compactTextBtn("换色") {
            val cur = highlightById[holder.currentIndexId] ?: return@compactTextBtn
            val pv = ensurePageMounted(cur.pageIndex)
            val loc = IntArray(2).also { pv?.getLocationOnScreen(it) }
            val q = cur.quads.firstOrNull()
            val sr = if (pv != null && q != null) Rect(
                (loc[0] + q.left * pv.getScalePxPerPt()).toInt(),
                (loc[1] + q.top * pv.getScalePxPerPt()).toInt(),
                (loc[0] + q.right * pv.getScalePxPerPt()).toInt(),
                (loc[1] + q.bottom * pv.getScalePxPerPt()).toInt()
            ) else Rect(200, 200, 300, 240)
            showColorBarFor(cur, sr)
        })
        btnRow.addView(compactTextBtn("翻译") {
            val cur = highlightById[holder.currentIndexId] ?: return@compactTextBtn
            startTranslate(cur.quotedText, pageViews[cur.pageIndex], cur.quads.firstOrNull())
        })
        btnRow.addView(compactTextBtn("定位回溯") {
            val cur = highlightById[holder.currentIndexId] ?: return@compactTextBtn
            jumpToIndex(cur, openNote = true)
        })
        card.addView(btnRow)

        card.setOnClickListener {
            val cur = highlightById[holder.currentIndexId] ?: return@setOnClickListener
            jumpToIndex(cur, openNote = true)
        }
        return holder
    }

    private fun bindSidebarCard(holder: SidebarCardHolder, item: InkIndex, isSelected: Boolean) {
        holder.currentIndexId = item.indexId
        if (holder.boundSelected != isSelected) {
            holder.boundSelected = isSelected
            holder.root.background = roundedBg(
                if (isSelected) 0xFFEEF2FF.toInt() else Color.WHITE,
                10f,
                if (isSelected) COLOR_PRIMARY else COLOR_BORDER,
                if (isSelected) 1.6f else 1f
            )
        }
        if (holder.boundColor != item.color) {
            holder.boundColor = item.color
            holder.colorBar.setBackgroundColor(item.color)
        }
        val titleText = "#${item.seqNo}  ·  P.${item.pageIndex + 1}"
        if (holder.titleTv.text.toString() != titleText) holder.titleTv.text = titleText

        if (item.hasAnyNote()) {
            val badgeText = "✏️ 有笔记 · ${item.lastFormat.label}"
            if (holder.badgeTv.text.toString() != badgeText) holder.badgeTv.text = badgeText
            holder.badgeTv.setTextColor(COLOR_PRIMARY)
            holder.badgeTv.background = roundedBg(0xFFE0E7FF.toInt(), 8f)
        } else {
            if (holder.badgeTv.text.toString() != "纯荧光标注") holder.badgeTv.text = "纯荧光标注"
            holder.badgeTv.setTextColor(COLOR_MUTED)
            holder.badgeTv.background = roundedBg(Color.rgb(248, 250, 252), 8f)
        }
        val quoteText = "“${item.quotedText}”"
        if (holder.quoteTv.text.toString() != quoteText) holder.quoteTv.text = quoteText
        val summaryText = if (item.hasAnyNote()) item.notePreview() else "点击写笔记：你的看法 / 总结 / 疑问…"
        if (holder.summaryTv.text.toString() != summaryText) holder.summaryTv.text = summaryText
        holder.summaryTv.setTextColor(if (item.hasAnyNote()) COLOR_INK else COLOR_MUTED)
    }

    /** 索引 -> PDF 双向回溯：跳页滚动、闪烁定位框、打开批注浮窗、选中侧栏卡。 */
    private fun jumpToIndex(item: InkIndex, openNote: Boolean) {
        selectedIndexId = item.indexId
        updateSidebarSelectionStyles()
        if (rightIndexPanel.visibility != View.VISIBLE) {
            rightIndexPanel.visibility = View.VISIBLE
            indexToggleView?.text = "索引 ◂"
            if (userZoomFactor == null) applyLayoutAndRenderForScale()
        }
        val pv = ensurePageMounted(item.pageIndex) ?: return
        currentPageVisible = item.pageIndex
        updatePageIndicator()

        val qTop = item.quads.firstOrNull()?.top ?: 0f
        val container = pv.tag as? View
        val containerTop = container?.top ?: estimatedOffsetForPage(item.pageIndex)
        val targetScrollY = (containerTop + qTop * pv.getScalePxPerPt() - dp(150f)).toInt().coerceAtLeast(0)
        pdfScrollView.smoothScrollTo(0, targetScrollY)
        pv.highlightAndFlash(item.indexId)
        renderNearPages(item.pageIndex)

        // 取消上一次未触发的延迟弹窗，防止已删除批注或已切文档时弹出悬空浮窗
        cancelPendingNoteOpen()
        if (openNote) {
            val expectedHash = item.docHash
            val targetId = item.indexId
            val r = Runnable {
                pendingNoteOpenRunnable = null
                if (currentDocInfo?.docHash != expectedHash) return@Runnable
                val current = highlightById[targetId] ?: return@Runnable
                val targetPv = ensurePageMounted(current.pageIndex) ?: return@Runnable
                val anchorInPage = getAnchorRectInPage(current, targetPv)
                    ?: RectF(0f, qTop * targetPv.getScalePxPerPt(), 100f, (qTop + 16f) * targetPv.getScalePxPerPt())
                openNotePopupFor(current, targetPv, anchorInPage)
            }
            pendingNoteOpenRunnable = r
            mainHandler.postDelayed(r, 360L)
        }

        // 右侧索引列表同步滚动到选中卡片
        val cardView = pageCardViews[item.indexId]
        cardView?.post {
            var p = cardView.parent
            while (p != null) {
                if (p is ScrollView) { p.smoothScrollTo(0, (cardView.top - dp(30f)).coerceAtLeast(0)); break }
                p = p.parent
            }
        }
    }

    // ==================== 批注小浮窗与图片选择对接 ====================

    private fun openNotePopupFor(item: InkIndex, pv: PdfPageView, anchorInPage: RectF) {
        cancelPendingNoteOpen()
        colorBarPopup?.dismiss()
        // 已删除或非当前文档的索引绝不弹窗
        if (item.docHash != currentDocInfo?.docHash || highlightById[item.indexId] == null) return

        try {
            // 若旧弹窗开着（编辑中或别的页），先走正常保存关闭；否则静默清理
            val old = activeNotePopup
            if (old != null) {
                if (old.isShowing()) old.dismiss() else old.dismissSilently()
            }
            activeNotePopup = null
            activeNotePopupPage = null

            // 每次为当前页创建全新 NotePopup 实例，保证 hostView 精确且绝不复用旧窗口视图
            val popup = NotePopup(this, pv, notePopupCallbacks)
            popup.onRequestPickImage = { popupRef ->
                pendingImagePopup = popupRef
                launchNoteImagePicker()
            }
            activeNotePopup = popup
            activeNotePopupPage = pv
            activeNotePopupIndexId = item.indexId
            popup.show(item, anchorInPage)
            selectedIndexId = item.indexId
            updateSidebarSelectionStyles()
        } catch (t: Throwable) {
            CrashLogger.record(applicationContext, Thread.currentThread(), t)
            showLightToast("打开笔记浮窗异常：${t.message ?: ""}")
        }
    }

    private val notePopupCallbacks = object : NotePopup.Callbacks {
        override fun onSave(index: InkIndex) {
            // 若该索引已被删除则忽略迟到回调，防止已删除批注被复活
            if (highlightById[index.indexId] == null) return
            highlightById[index.indexId] = index
            val snapshot = index.copy(
                imagePaths = index.imagePaths.toMutableList(),
                inkStrokes = index.inkStrokes.map { it.copyDeep() }.toMutableList(),
                quads = index.quads.map { RectF(it) }.toMutableList()
            )
            uiScope.launch(WorkThreads.io) {
                try { db.upsertIndex(snapshot) } catch (_: Exception) {}
            }
            refreshVisibleHighlights()
            refreshIndexSidebar(highlightId = index.indexId)
        }

        override fun onDelete(index: InkIndex) {
            cancelPendingNoteOpen()
            // 先同步更新内存并立即刷新界面（用户点删除立刻看到高亮与索引卡片消失），不等待数据库 IO
            highlightById.remove(index.indexId)
            if (selectedIndexId == index.indexId) selectedIndexId = null
            if (activeNotePopupIndexId == index.indexId) {
                activeNotePopupIndexId = null
                activeNotePopup = null
                activeNotePopupPage = null
            }
            refreshVisibleHighlights()
            refreshIndexSidebar()
            // 数据库删除放到后台 IO 线程执行
            uiScope.launch(WorkThreads.io) {
                try { db.deleteIndex(index.indexId) } catch (_: Exception) {}
            }
        }

        override fun onTranslateText(text: String) {
            val pv = activeNotePopupPage ?: pageViews[currentPageVisible]
            startTranslate(text, pv, null)
        }

        override fun onDismissed(index: InkIndex) {
            if (activeNotePopupIndexId == index.indexId) {
                activeNotePopupIndexId = null
                activeNotePopup = null
                activeNotePopupPage = null
            }
        }
    }

    private fun launchNoteImagePicker() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(Intent.createChooser(intent, "选择批注图片"), REQ_PICK_NOTE_IMAGE)
        } catch (t: Throwable) {
            showLightToast("无法打开图片选择器：${t.message}")
        }
    }

    // ==================== 翻译流程（本地 / API） ====================

    private fun buildTranslateCallbacks(): TranslatePopup.Callbacks {
        return object : TranslatePopup.Callbacks {
            override fun onModeChanged(newMode: TranslateMode) {
                // 模式切换按钮已隐藏（统一走本地混元），此回调保留仅为兼容接口签名
            }
            override fun onDismissed() {
                // 关闭翻译浮窗时中止当前后台推理（不阻塞主线程，原生原子标志毫秒级打断）
                translateJob?.cancel()
                com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.abortCurrentTranslation()
            }
        }
    }

    private fun startTranslate(text: String, hostPageView: PdfPageView?, anchorQuad: RectF?) {
        val pv = hostPageView ?: pageViews[currentPageVisible] ?: return
        val anchorRect: RectF = if (anchorQuad != null) {
            val s = pv.getScalePxPerPt()
            RectF(anchorQuad.left * s, anchorQuad.top * s, anchorQuad.right * s, anchorQuad.bottom * s)
        } else {
            val svLoc = IntArray(2).also { pdfScrollView.getLocationOnScreen(it) }
            val pvLoc = IntArray(2).also { pv.getLocationOnScreen(it) }
            val offsetY = (svLoc[1] + dp(90f) - pvLoc[1]).coerceIn(dp(40f), (pv.height - dp(200f)).coerceAtLeast(dp(60f)))
            RectF(pv.width * 0.15f, offsetY.toFloat(), pv.width * 0.85f, (offsetY + dp(40f)).toFloat())
        }
        startTranslateInPage(text, pv, anchorRect)
    }

    private fun startTranslateInPage(text: String, pv: PdfPageView, anchorInPageView: RectF) {
        activeTranslateText = text
        if (activeTranslatePopup != null && activeTranslatePopupPage !== pv) {
            activeTranslatePopup?.dismiss()
            activeTranslatePopup = null
        }
        activeTranslatePopupPage = pv
        if (activeTranslatePopup == null) {
            activeTranslatePopup = TranslatePopup(this, pv, buildTranslateCallbacks())
        }
        activeTranslatePopup?.showLoading(text, anchorInPageView)
        launchTranslation(text)
    }

    private fun launchTranslation(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            activeTranslatePopup?.showError(text, "没有可翻译的文字")
            return
        }
        // 连续划词抢占：立即取消上一段未完成的推理，优先响应最新选中的文字，绝不排队积压
        translateJob?.cancel()
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.abortCurrentTranslation()

        translateJob = uiScope.launch {
            try {
                val (engineLabel, result) = TranslationManager.translateLocal(
                    context = this@MainActivity,
                    text = clean,
                    onStatus = { msg ->
                        mainHandler.post {
                            if (activeTranslateText == text && isActive) {
                                activeTranslatePopup?.updateLoadingMessage(msg)
                            }
                        }
                    },
                    onPartial = { partial ->
                        mainHandler.post {
                            if (activeTranslateText == text && activeTranslatePopup?.isShowing() == true) {
                                activeTranslatePopup?.showStreaming(text, partial)
                            }
                        }
                    }
                )
                if (activeTranslateText == text && isActive) {
                    activeTranslatePopup?.showResult(text, result, engineLabel)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // 用户关闭弹窗或新划词抢占，属正常流程，不显示错误
            } catch (t: Throwable) {
                if (!isActive) return@launch
                if (activeTranslateText == text) {
                    val detail = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(t)
                    when (t) {
                        is com.guzifeng.oppowrite.translate.hymt.HyMtModelNotFoundException,
                        is com.guzifeng.oppowrite.translate.hymt.HyMtIncompatibleModelException -> {
                            activeTranslatePopup?.showError(text, "需安装混元本地权重，请在弹出的窗口中下载或选择已有文件")
                            pendingTranslateAfterModel = text
                            showLocalModelDialog(autoOpen = true)
                        }
                        else -> activeTranslatePopup?.showError(text, detail)
                    }
                }
            }
        }
    }

    // ==================== 腾讯混元本地权重管理（设置内极简短标签 + 进度可见 + 明确结果弹窗） ====================

    private fun hyMtPhaseTag(phase: com.guzifeng.oppowrite.translate.hymt.HyMtPhase): String = when (phase) {
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.READY,
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.TRANSLATING -> "已就绪"
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.LOADING -> "加载中"
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.WARMING -> "预热中"
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.SEARCHING -> "查找中"
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.DOWNLOADING -> "下载中"
        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.IMPORTING -> "导入中"
        else -> "未安装"
    }

    private fun buildReadySummary(st: com.guzifeng.oppowrite.translate.hymt.HyMtStatus): String {
        val sizeMb = com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.formatSize(
            if (st.modelSizeBytes > 0) st.modelSizeBytes else com.guzifeng.oppowrite.translate.hymt.HyMtPrompt.MODEL_SIZE_BYTES
        )
        return buildString {
            append("权重大小：").append(sizeMb).append('\n')
            append("加载耗时：").append(st.loadMs).append(" ms\n")
            append("预热耗时：").append(st.warmMs).append(" ms\n")
            append("实测内存增量：+").append(st.modelPssDeltaMb).append(" MB\n")
            append("当前进程总内存：").append(st.processPssMb).append(" MB\n")
            if (!st.locationLabel.isNullOrBlank()) {
                append("权重位置：").append(st.locationLabel).append('\n')
            }
            val dir = com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.defaultModelDir(this@MainActivity).absolutePath
            append("固定存放目录：").append(dir)
        }
    }

    /** 关闭结果弹窗时，若有等待权重就绪的翻译任务则自动续翻（全程无感知衔接） */
    private fun consumePendingModelTranslation() {
        val pending = pendingTranslateAfterModel ?: return
        pendingTranslateAfterModel = null
        if (pending.isNotBlank()) {
            uiScope.launch {
                kotlinx.coroutines.delay(150)
                launchTranslation(pending)
            }
        }
    }

    private fun showModelResultAlert(title: String, message: String, positiveText: String = "完成") {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            // 保留底层模型管理弹窗不关闭（用户点完成后回到管理弹窗，也可再测；若无待续翻直接收起更清爽）
            try {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(positiveText) { _, _ -> consumePendingModelTranslation() }
                    .setOnDismissListener { consumePendingModelTranslation() }
                    .show()
            } catch (_: Throwable) {}
        }
    }

    private fun showLocalModelDialog(autoOpen: Boolean = false) {
        if (isFinishing || isDestroyed) return
        if (localModelDialog?.isShowing == true) return
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.init(applicationContext)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }

        val statusTv = TextView(this).apply {
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(COLOR_INK)
            text = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.status.value.message
        }
        container.addView(statusTv)

        val subTv = TextView(this).apply {
            textSize = 12f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(4f), 0, dp(6f))
            val dir = com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.defaultModelDir(this@MainActivity).absolutePath
            text = "固定目录：$dir"
        }
        container.addView(subTv)

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            visibility = View.GONE
        }
        container.addView(progressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6f)).apply {
            topMargin = dp(4f); bottomMargin = dp(8f)
        })

        modelDialogStatusTv = statusTv
        modelDialogSubTv = subTv
        modelDialogProgress = progressBar

        fun dialogBtn(label: String, accent: Boolean = false, onClick: () -> Unit): TextView {
            return compactTextBtn(label, onClick).apply {
                background = roundedBg(if (accent) COLOR_PRIMARY else Color.rgb(241, 245, 249), 8f)
                if (accent) setTextColor(Color.WHITE)
            }
        }
        fun addBtnRow(btns: List<TextView>) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(5f), 0, dp(5f))
            }
            btns.forEachIndexed { i, b ->
                row.addView(b, LinearLayout.LayoutParams(0, dp(38f), 1f).apply {
                    if (i < btns.lastIndex) marginEnd = dp(8f)
                })
            }
            container.addView(row)
        }

        addBtnRow(
            listOf(
                dialogBtn("自动查找") { onModelAutoSearchClicked() },
                dialogBtn("选择文件") { launchModelFilePicker() },
                dialogBtn("固定目录") { launchModelDirPicker() }
            )
        )
        addBtnRow(
            listOf(
                dialogBtn("下载权重", accent = true) { onModelDownloadClicked() },
                dialogBtn("重新预热") { onModelWarmUpClicked() },
                dialogBtn("测试翻译") { onModelTestClicked() }
            )
        )

        // 目标语言一行（默认「自动」：英文译中、中文译英；点按循环切换）
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f), 0, dp(4f))
        }
        langRow.addView(TextView(this).apply {
            text = "目标语言"
            textSize = 13.5f
            setTextColor(COLOR_INK)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val langOrder = listOf("auto", "zh", "en", "ja")
        fun langLabel(code: String): String = when (code) {
            "zh" -> "中文"; "en" -> "英语"; "ja" -> "日语"; else -> "自动"
        }
        val curCode = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.targetLangCode() ?: "auto"
        lateinit var langBtn: TextView
        langBtn = dialogBtn(langLabel(curCode)) {
            // 在 onClick 内部按当前持久化值计算下一项，永远准确
            val now = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.targetLangCode() ?: "auto"
            val next = langOrder[(langOrder.indexOf(now).coerceAtLeast(0) + 1) % langOrder.size]
            com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.setTargetLangCode(if (next == "auto") null else next)
            langBtn.text = langLabel(next)
        }
        langRow.addView(langBtn, LinearLayout.LayoutParams(dp(96f), dp(34f)))
        container.addView(langRow)

        container.addView(TextView(this).apply {
            text = "Powered by Tencent HY"
            textSize = 10f
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(0, dp(6f), 0, dp(2f))
        })

        val dlg = AlertDialog.Builder(this)
            .setTitle("本地混元")
            .setView(container)
            .setNegativeButton("关闭", null)
            .setNeutralButton("取消下载") { _, _ ->
                com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.cancelDownload()
            }
            .create()

        dlg.setOnDismissListener {
            modelDialogUiJob?.cancel()
            modelDialogUiJob = null
            modelDialogStatusTv = null
            modelDialogSubTv = null
            modelDialogProgress = null
            localModelDialog = null
        }
        localModelDialog = dlg
        dlg.show()

        // 订阅引擎状态流与下载流：弹窗内持续可见的状态文字与进度条实时更新
        modelDialogUiJob = uiScope.launch {
            launch {
                com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.status.collect { st ->
                    modelDialogStatusTv?.text = st.message
                    val subParts = mutableListOf<String>()
                    st.locationLabel?.let { subParts.add(it) }
                    if (st.phase == com.guzifeng.oppowrite.translate.hymt.HyMtPhase.READY && st.processPssMb > 0) {
                        subParts.add("内存 +${st.modelPssDeltaMb} MB / 总 ${st.processPssMb} MB")
                    }
                    com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.getSavedTreeDisplay(applicationContext)?.let {
                        subParts.add("固定授权目录：$it")
                    }
                    modelDialogSubTv?.text = subParts.joinToString(" · ").ifBlank {
                        "固定目录：${com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.defaultModelDir(applicationContext).absolutePath}"
                    }
                    when (st.phase) {
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.LOADING -> {
                            modelDialogProgress?.visibility = View.VISIBLE
                            modelDialogProgress?.isIndeterminate = true
                        }
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.WARMING,
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.IMPORTING,
                        com.guzifeng.oppowrite.translate.hymt.HyMtPhase.SEARCHING -> {
                            if (com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.download.value.active) return@collect
                            modelDialogProgress?.visibility = View.VISIBLE
                            modelDialogProgress?.isIndeterminate = true
                        }
                        else -> {
                            if (!com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.download.value.active) {
                                modelDialogProgress?.visibility = View.GONE
                            }
                        }
                    }
                }
            }
            launch {
                com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.download.collect { d ->
                    if (d.active) {
                        modelDialogProgress?.visibility = View.VISIBLE
                        modelDialogProgress?.isIndeterminate = false
                        modelDialogProgress?.progress = (d.percent * 10).coerceIn(0, 1000)
                    }
                }
            }
        }
    }

    private fun onModelAutoSearchClicked() {
        modelDialogStatusTv?.text = "正在自动查找本机权重…"
        modelDialogProgress?.visibility = View.VISIBLE
        modelDialogProgress?.isIndeterminate = true
        uiScope.launch {
            val res = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.reloadModel(this@MainActivity, null, forceReload = false)
            res.fold(
                onSuccess = { st ->
                    showModelResultAlert("已找到权重并预热成功", buildReadySummary(st))
                },
                onFailure = { e ->
                    val reason = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(e)
                    val dir = com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.defaultModelDir(applicationContext).absolutePath
                    showModelResultAlert(
                        if (e is com.guzifeng.oppowrite.translate.hymt.HyMtModelNotFoundException) "未找到本机权重" else "加载失败",
                        "$reason\n\n固定存放目录：\n$dir\n\n你可以点击「下载权重」在线获取（约 440.5 MB），或点击「选择文件」直接指定手机里的 .gguf 文件。"
                    )
                }
            )
        }
    }

    private fun onModelDownloadClicked() {
        modelDialogStatusTv?.text = "正在检查本机是否已有权重（有则直接复用，不重复下载）…"
        modelDialogProgress?.visibility = View.VISIBLE
        modelDialogProgress?.isIndeterminate = true
        uiScope.launch {
            val res = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.ensureDownloadedAndLoad(this@MainActivity)
            res.fold(
                onSuccess = { (st, newlyDownloaded) ->
                    val title = if (newlyDownloaded) "权重下载并预热成功" else "已找到现有权重（未重复下载）"
                    val prefix = if (newlyDownloaded) {
                        "已下载至固定目录并通过完整性校验。\n\n"
                    } else {
                        "手机中已存在兼容权重，已直接为你加载使用。\n\n"
                    }
                    showModelResultAlert(title, prefix + buildReadySummary(st))
                },
                onFailure = { e ->
                    if (e is kotlinx.coroutines.CancellationException && e.message?.contains("取消") == false) {
                        // 协程框架取消（如弹窗/Activity 销毁）不弹窗
                    } else {
                        val msg = e.message ?: ""
                        if (msg.contains("取消")) {
                            showModelResultAlert("已取消下载", "已下载的部分已保留在固定目录中，下次点击「下载权重」会自动断点续传，无需重头下载。")
                        } else {
                            val reason = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(e)
                            showModelResultAlert("下载未完成", reason + "\n\n可再次点击「下载权重」继续断点续传，或点「选择文件」使用本机已有权重。")
                        }
                    }
                }
            )
        }
    }

    private fun onModelWarmUpClicked() {
        modelDialogStatusTv?.text = "正在重新加载并预热模型…"
        modelDialogProgress?.visibility = View.VISIBLE
        modelDialogProgress?.isIndeterminate = true
        uiScope.launch {
            val res = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.reloadModel(this@MainActivity, null, forceReload = true)
            res.fold(
                onSuccess = { st -> showModelResultAlert("重新预热成功", buildReadySummary(st)) },
                onFailure = { e ->
                    val reason = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(e)
                    showModelResultAlert("预热未完成", reason + "\n\n若尚未下载权重，请点击「下载权重」或「选择文件」。")
                }
            )
        }
    }

    private fun onModelTestClicked() {
        modelDialogStatusTv?.text = "正在测试翻译（首次需先加载模型）…"
        uiScope.launch {
            val res = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.runTestTranslation(this@MainActivity)
            res.fold(
                onSuccess = { r ->
                    val msg = buildString {
                        append("【原文】\n").append(r.testSource).append("\n\n")
                        append("【译文】\n").append(r.testOutput).append("\n\n")
                        append("推理速度：").append(String.format(Locale.US, "%.1f", r.tokensPerSec)).append(" token/s\n")
                        append("生成耗时：解码 ").append(r.decodeMs.toInt()).append(" ms（").append(r.generatedTokens).append(" token）· 输入处理 ").append(r.prefillMs.toInt()).append(" ms\n")
                        append("加载 / 预热：").append(r.loadMs).append(" ms / ").append(r.warmMs).append(" ms\n")
                        append("权重大小：").append(r.modelSizeMbText).append('\n')
                        append("实测内存增量：+").append(r.modelPssDeltaMb).append(" MB\n")
                        append("当前进程总内存：").append(r.processPssMb).append(" MB")
                    }
                    showModelResultAlert("测试翻译成功 · 模型运行正常", msg)
                },
                onFailure = { e ->
                    val reason = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(e)
                    showModelResultAlert("测试失败", reason + "\n\n可先点「下载权重」获取官方配套权重后再测试。")
                }
            )
        }
    }

    private fun launchModelFilePicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*" // 兼容文件管理器将 .gguf 标为 octet-stream 的情况
            }
            startActivityForResult(intent, REQ_PICK_MODEL_FILE)
        } catch (t: Throwable) {
            showModelResultAlert("无法打开文件选择器", t.message ?: "请改用「下载权重」")
        }
    }

    private fun launchModelDirPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            startActivityForResult(intent, REQ_PICK_MODEL_DIR)
        } catch (t: Throwable) {
            showModelResultAlert("无法打开目录选择器", t.message ?: "请改用「选择文件」或「下载权重」")
        }
    }

    private fun handleModelFilePicked(uri: Uri) {
        modelDialogStatusTv?.text = "正在读取所选权重信息…"
        modelDialogProgress?.visibility = View.VISIBLE
        modelDialogProgress?.isIndeterminate = true
        uiScope.launch {
            try {
                val (name, size) = withContext(Dispatchers.IO) {
                    com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.queryUriMeta(applicationContext, uri)
                }
                com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.saveFileUri(applicationContext, uri, name)
                val ref = com.guzifeng.oppowrite.translate.hymt.LocalModelRef(name, size, uri = uri)
                val res = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.reloadModel(applicationContext, explicitRef = ref, forceReload = true)
                res.fold(
                    onSuccess = { st ->
                        showModelResultAlert("已选择权重并预热成功", "已记住所选文件，下次打开自动加载。\n\n" + buildReadySummary(st))
                    },
                    onFailure = { e ->
                        val reason = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(e)
                        showModelResultAlert("权重加载失败", "$name\n\n$reason")
                    }
                )
            } catch (e: Throwable) {
                showModelResultAlert("读取文件失败", e.message ?: "无法读取所选文件")
            }
        }
    }

    private fun handleModelDirPicked(uri: Uri) {
        com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.saveTreeUri(applicationContext, uri)
        modelDialogStatusTv?.text = "正在从已记住目录查找权重…"
        uiScope.launch {
            val res = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.reloadModel(applicationContext, null, forceReload = false)
            val treeLabel = com.guzifeng.oppowrite.translate.hymt.HyMtModelStore.getSavedTreeDisplay(applicationContext) ?: "所选目录"
            res.fold(
                onSuccess = { st ->
                    showModelResultAlert("固定目录已设置并加载成功", "已持久记住目录：$treeLabel\n以后每次启动与自动查找都会优先扫描此目录，无需重复设置。\n\n" + buildReadySummary(st))
                },
                onFailure = { e ->
                    if (e is com.guzifeng.oppowrite.translate.hymt.HyMtModelNotFoundException) {
                        showModelResultAlert(
                            "目录已记住，暂未找到权重",
                            "已持久记住目录：$treeLabel\n\n该目录下暂未找到 Hy-MT1.5-1.8B-1.25bit.gguf（约 440.5 MB）。\n\n你可以把权重文件放进该目录后点「自动查找」，或直接点「下载权重」。"
                        )
                    } else {
                        val reason = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(e)
                        showModelResultAlert("目录权重加载失败", "目录：$treeLabel\n\n$reason")
                    }
                }
            )
        }
    }

    private fun showApiSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }

        fun addField(label: String, hint: String, initial: String): EditText {
            container.addView(TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(COLOR_INK)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(8f), 0, dp(3f))
            })
            val et = EditText(this).apply {
                this.hint = hint
                setText(initial)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setSingleLine(true)
                background = roundedBg(Color.rgb(248, 250, 252), 8f, COLOR_BORDER, 1f)
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            }
            container.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)))
            return et
        }

        val baseEt = addField("API Base URL（OpenAI 兼容 /chat/completions）", "https://api.openai.com/v1 或 DeepSeek / 通义兼容地址", ApiSettings.getBaseUrl(this))
        val keyEt = addField("API Key", "sk-...", ApiSettings.getApiKey(this))
        val modelEt = addField("模型名称 Model", "gpt-4o-mini / deepseek-chat / qwen-plus", ApiSettings.getModel(this))

        container.addView(TextView(this).apply {
            text = "提示：API Key 仅保存在本机 SharedPreferences。离线时随时在顶部工具栏切换「翻译: 本地」使用内置离线学术词典。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(10f), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("配置大模型翻译 API")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                ApiSettings.setBaseUrl(this, baseEt.text.toString().trim())
                ApiSettings.setApiKey(this, keyEt.text.toString().trim())
                ApiSettings.setModel(this, modelEt.text.toString().trim())
                ApiSettings.setMode(this, TranslateMode.API)
                translateModeToggleView?.text = "翻译: API"
                showLightToast("API 配置已保存，翻译通道已切换至 API")
            }
            .setNeutralButton("测试连接") { _, _ ->
                ApiSettings.setBaseUrl(this, baseEt.text.toString().trim())
                ApiSettings.setApiKey(this, keyEt.text.toString().trim())
                ApiSettings.setModel(this, modelEt.text.toString().trim())
                testApiConnection()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun testApiConnection() {
        showLightToast("正在测试 API 连接…")
        uiScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    com.guzifeng.oppowrite.translate.ApiTranslator(applicationContext).translate("Attention mechanism")
                }
                showLightToast("API 测试成功，示例译文：${result.take(40)}")
            } catch (t: Throwable) {
                showLightToast("API 测试失败：${t.message}")
            }
        }
    }

    // ==================== PDF 导入与导出 ====================

    private fun launchPdfPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/pdf"
            }
            startActivityForResult(Intent.createChooser(intent, "导入 PDF 论文"), REQ_PICK_PDF)
        } catch (t: Throwable) {
            showLightToast("无法打开文件选择器：${t.message}")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_MODEL_FILE || requestCode == REQ_PICK_MODEL_DIR) {
            if (resultCode == RESULT_OK && data?.data != null) {
                val uri = data.data!!
                if (requestCode == REQ_PICK_MODEL_FILE) handleModelFilePicked(uri) else handleModelDirPicked(uri)
            }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        val uri: Uri = data.data ?: return
        if (requestCode == REQ_PICK_PDF) {
            importPdfFromUri(uri)
        } else if (requestCode == REQ_PICK_NOTE_IMAGE) {
            val popup = pendingImagePopup ?: activeNotePopup
            pendingImagePopup = null
            if (popup != null) {
                popup.handlePickedImage(uri)
            } else {
                showLightToast("批注浮窗已关闭，图片未添加")
            }
        }
    }

    private fun importPdfFromUri(uri: Uri) {
        uiScope.launch {
            try {
                showLightToast("正在导入 PDF…")
                val doc = withContext(Dispatchers.IO) { PdfEngine.open(applicationContext, uri) }
                val localFile = File(doc.path)
                val hash = withContext(Dispatchers.IO) { PdfEngine.computeSha256(localFile) }
                // 若同一内容文献已存在，直接复用（索引与文件内容绑定！）
                val existing = withContext(Dispatchers.IO) { db.getDoc(hash) }
                if (existing != null && File(existing.filePath).exists()) {
                    try { doc.session.close() } catch (_: Exception) {}
                    showLightToast("这篇论文已在书架中，已恢复其原有全部批注索引")
                    openExistingDoc(existing)
                    return@launch
                }
                val info = PdfDocInfo(
                    docHash = hash,
                    title = localFile.nameWithoutExtension,
                    filePath = localFile.absolutePath,
                    pageCount = doc.pageCount.coerceAtLeast(1)
                )
                withContext(Dispatchers.IO) { db.upsertDoc(info) }
                try { doc.session.close() } catch (_: Exception) {}
                openExistingDoc(info)
            } catch (t: Throwable) {
                t.printStackTrace()
                showLightToast("导入 PDF 失败：${t.message ?: "无法解析该文件"}")
            }
        }
    }

    private fun exportPdfWithAnnotations() {
        val doc = pdfDoc ?: return
        val info = currentDocInfo ?: return
        showLightToast("正在导出带荧光与批注的 PDF…")
        uiScope.launch {
            try {
                val allIndexes = withContext(Dispatchers.IO) { db.getIndexes(info.docHash) }
                val allStrokes = withContext(Dispatchers.IO) {
                    val map = mutableMapOf<Int, List<InkStroke>>()
                    for (p in 0 until info.pageCount) {
                        map[p] = try { db.getPageInk(info.docHash, p) } catch (_: Exception) { emptyList() }
                    }
                    map
                }
                val exportDir = File(filesDir, "exports").apply { mkdirs() }
                val safeName = info.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(48)
                val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
                val outFile = File(exportDir, "${safeName}_批注_${stamp}.pdf")
                withContext(Dispatchers.IO) {
                    PdfEngine.exportAnnotatedPdf(applicationContext, doc, allIndexes, allStrokes, outFile)
                }
                if (!outFile.exists() || outFile.length() == 0L) throw IllegalStateException("导出文件为空")

                AlertDialog.Builder(this@MainActivity)
                    .setTitle("导出成功（共 ${allIndexes.size} 条荧光索引已写入标准 PDF 高亮批注）")
                    .setMessage("已保存至应用私有目录，可点击「分享 / 用其他应用打开」发送到 Zotero、微信或电脑。")
                    .setPositiveButton("分享 / 打开") { _, _ -> shareExportedFile(outFile) }
                    .setNegativeButton("知道了", null)
                    .show()
            } catch (t: Throwable) {
                showLightToast("导出 PDF 失败：${t.message}")
            }
        }
    }

    private fun shareExportedFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享批注后的 PDF"))
        } catch (t: Throwable) {
            showLightToast("分享失败：${t.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        updatePageIndicator()
        applyRenderAccelSettings()
    }

    private fun showCrashLogDialog() {
        val latest = CrashLogger.latestLogText(this)
        val tv = TextView(this).apply {
            text = latest ?: "目前没有捕获到未处理崩溃日志。\n如遇到闪退，重启 App 后此处会显示详细错误堆栈，可长按复制或点下方按钮复制反馈。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_INK)
            setTextIsSelectable(true)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        val sv = ScrollView(this).apply {
            addView(tv)
            setPadding(0, 0, 0, 0)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("真机异常日志")
            .setView(sv)
            .setPositiveButton("复制日志") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("InkIndex Crash Log", latest ?: "无崩溃记录"))
                showLightToast("日志已复制到剪贴板，可直接粘贴反馈")
            }
            .setNegativeButton("关闭", null)
            .setNeutralButton("清空日志") { _, _ ->
                try { CrashLogger.clearLogs(this) } catch (_: Throwable) {}
                showLightToast("异常日志已清空")
            }
            .show()
        dialog.window?.setLayout(dp(560f).coerceAtMost(resources.displayMetrics.widthPixels - dp(32f)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun applyRenderAccelSettings() {
        RenderAccelPrefs.applyRefreshRate(this)
        val gpuLayer = RenderAccelPrefs.isOverlayGpuLayerEnabled(this)
        pageViews.values.forEach { it.applyHardwareLayerAcceleration(gpuLayer) }
    }
}
