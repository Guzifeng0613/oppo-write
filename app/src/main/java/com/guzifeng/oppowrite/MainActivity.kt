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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.data.ReaderRepository.Source
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.ReadingFlowCore
import com.guzifeng.oppowrite.gpu.GpuAccelActivity
import com.guzifeng.oppowrite.gpu.RenderAccelPrefs
import com.guzifeng.oppowrite.scan.GlobalScanOverlayService
import com.guzifeng.oppowrite.scan.ReaderScanSource
import com.guzifeng.oppowrite.scan.ScanArea
import com.guzifeng.oppowrite.stylus.OppoDoubleClickReceiver
import com.guzifeng.oppowrite.stylus.OppoPencilDoubleTap
import com.guzifeng.oppowrite.translate.ApiSettings
import com.guzifeng.oppowrite.translate.TranslateMode
import com.guzifeng.oppowrite.translate.TranslationManager
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtMissingKeyException
import com.guzifeng.oppowrite.translate.qwenmt.PaperContextExtractor
import com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode
import com.guzifeng.oppowrite.ui.TranslationSettings
import com.guzifeng.oppowrite.ui.GlobalScanSettings
import com.guzifeng.oppowrite.ui.TranslationPaneCallbacks
import com.guzifeng.oppowrite.ui.PdfPageView
import com.guzifeng.oppowrite.ui.Glass
import com.guzifeng.oppowrite.ui.LibraryShelf
import com.guzifeng.oppowrite.ui.PageMarks
import com.guzifeng.oppowrite.ui.LibraryTransfers
import com.guzifeng.oppowrite.ink.InkHistory
import com.guzifeng.oppowrite.ui.LibraryNotes
import com.guzifeng.oppowrite.ui.ZoteroTransfers
import com.guzifeng.oppowrite.ui.ReadingPreferences
import com.guzifeng.oppowrite.ui.PaperReferenceEditor
import com.guzifeng.oppowrite.ui.confirmLibraryAction
import com.guzifeng.oppowrite.ui.caption
import com.guzifeng.oppowrite.ui.column
import com.guzifeng.oppowrite.ui.field
import androidx.core.widget.doAfterTextChanged
import com.guzifeng.oppowrite.ui.ReaderNavigation
import com.guzifeng.oppowrite.ui.ReaderInspector
import com.guzifeng.oppowrite.ui.ReaderWorkspace
import com.guzifeng.oppowrite.ui.ReaderSizing
import com.guzifeng.oppowrite.ui.icon
import com.guzifeng.oppowrite.ui.markActive
import androidx.core.view.doOnNextLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.guzifeng.oppowrite.ui.popup.ColorBarPopup
import com.guzifeng.oppowrite.ui.popup.NoteEditor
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

        private val COLOR_PRIMARY = Glass.blue
        private val COLOR_INK = Glass.ink
        private val COLOR_MUTED = Glass.muted
        private val COLOR_BORDER = Glass.line

        val PEN_QUICK_COLORS = intArrayOf(
            Color.rgb(31, 41, 55),    // 深墨黑
            Color.rgb(220, 38, 38),   // 朱红
            Color.rgb(37, 99, 235)    // 靛蓝
        )
    }

    private val db by lazy { IndexDatabase.get(this) }
    private val repository by lazy { ReaderRepository(applicationContext) }
    // A user can leave immediately after saving. Already queued writes must outlive the Activity.
    private val writes = CoroutineScope(SupervisorJob() + WorkThreads.storage)

    private fun writeSafely(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            CrashLogger.record(applicationContext, Thread.currentThread(), error)
            mainHandler.post {
                if (!isDestroyed && !isFinishing) showLightToast("保存失败，请检查存储空间")
            }
        }
    }

    private fun persist(item: InkIndex) {
        val snapshot = item.snapshot()
        writes.launch { writeSafely { db.upsertIndex(snapshot) } }
    }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    // 数据状态
    private var currentDocInfo: PdfDocInfo? = null
    private var pdfDoc: PdfDoc? = null
    private var docOpenJob: Job? = null
    private var docLoadGeneration: Int = 0
    private val pageTextCache = ConcurrentHashMap<Int, PageTextModel>()
    private val pageStrokeCache = ConcurrentHashMap<Int, List<InkStroke>>()
    private val pageInkHistory = InkHistory()
    private lateinit var pageUndo: View
    private lateinit var pageRedo: View
    private lateinit var pageClear: View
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
    private var importFolder = 0L
    private val scrollWindowRunnable = Runnable { syncPageWindow(false) }

    private data class PendingInk(val docHash: String, val strokes: List<InkStroke>)
    /** 手写笔画写库去抖队列：高频落笔/擦除在后台 IO 线程合并落盘，绝不刷主线程也不频繁写库 */
    private val inkSaveQueue = WorkThreads.InkSaveQueue<PendingInk>(debounceMs = 500L) { pageIndex, payload ->
        writeSafely { db.savePageInk(payload.docHash, pageIndex, payload.strokes) }
    }

    private var shelfRefreshGeneration: Int = 0
    private val highlightById = ConcurrentHashMap<String, InkIndex>()
    private var pageHighlights: Map<Int, List<InkIndex>> = emptyMap()

    // UI 控件引用
    private lateinit var rootContainer: FrameLayout
    private lateinit var workspace: ReaderWorkspace
    private lateinit var navigation: ReaderNavigation
    private lateinit var inspector: ReaderInspector
    private lateinit var pdfScrollView: ScrollView
    private lateinit var pdfPagesColumn: LinearLayout
    private lateinit var leftShelfOverlay: LibraryShelf
    private val modeButtons = mutableMapOf<ToolMode, android.widget.ImageButton>()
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
    private var activeNoteEditor: NoteEditor? = null
    private var editingIndexId: String? = null
    private var activeTranslateText: String = ""
    private lateinit var translationSettings: TranslationSettings
    private lateinit var scanSettings: GlobalScanSettings
    private var preferencesPanel: android.app.Dialog? = null
    private var pendingImageEditor: NoteEditor? = null
    private var selectedIndexId: String? = null
    private var currentPageVisible: Int = 0

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogger.install(applicationContext)

        try {
            PdfEngine.init(applicationContext)
        } catch (_: Exception) {}

        val prefs = getSharedPreferences("ink_write_prefs", Context.MODE_PRIVATE)
        currentPenWidthPt = prefs.getFloat("pen_width_pt", 2.2f).coerceIn(1f, 8f)
        currentPenColor = prefs.getInt("pen_color", PEN_QUICK_COLORS[0])
        fingerDrawingEnabled = prefs.getBoolean("finger_drawing_enabled", false)
        shapeHoldEnabled = prefs.getBoolean("shape_hold_enabled", true)

        rootContainer = FrameLayout(this)
        setContentView(rootContainer)
        Glass.behind(this, rootContainer)

        buildMainLayout()
        setupPdfScrollListener()
        buildLeftShelfOverlay()
        savedInstanceState?.let(zoteroTransfers::restoreState)
        applyRenderAccelSettings()
        scanSettings = GlobalScanSettings(rootContainer, uiScope)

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

        if (savedInstanceState?.getBoolean("reading") == true) {
            openDocument(Source.Recent)
        } else if (savedInstanceState != null || !openExternalPdf(intent)) {
            showLeftShelf()
        }

        subscribeHyMtStatusLabel()
        handleScanShortcut(intent)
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("reading", !shelfOpen && currentDocInfo != null)
        zoteroTransfers.saveState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!openExternalPdf(intent)) handleScanShortcut(intent)
    }

    private fun handleScanShortcut(request: Intent) {
        val local = request.getBooleanExtra(GlobalScanOverlayService.EXTRA_OPEN_LOCAL_MODEL, false)
        if (!local && !request.getBooleanExtra(GlobalScanOverlayService.EXTRA_OPEN_TRANSLATION_SETTINGS, false)) return
        request.removeExtra(GlobalScanOverlayService.EXTRA_OPEN_TRANSLATION_SETTINGS)
        request.removeExtra(GlobalScanOverlayService.EXTRA_OPEN_LOCAL_MODEL)
        preferencesPanel?.dismiss()
        scanSettings.close()
        if (local) showLocalModelDialog() else showTranslationSettings()
    }

    private fun openExternalPdf(request: Intent): Boolean {
        val uri = request.data ?: return false
        if (request.action != Intent.ACTION_VIEW || uri.scheme != "content") return false
        workspace.closeDrawer()
        openDocument(Source.Import(uri))
        return true
    }

    private val readerScan = { area: ScanArea? ->
        if (shelfOpen || pdfDoc == null || !hasWindowFocus() || activeNoteEditor != null || workspace.drawerOpen) null
        else ReaderScanSource.read(workspace.viewport, pageViews.values, pageTextCache, area)
    }

    override fun onPause() {
        if (ReaderScanSource.active === readerScan) ReaderScanSource.active = null
        activeNoteEditor?.saveDraft()
        libraryNotes.saveDraft()
        rememberReadingPosition()
        inkSaveQueue.flushAllNowAsync()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(scrollWindowRunnable)
        nearRenderJob?.cancel()
        docPreloadJob?.cancel()
        pageRenderJobs.values.forEach { it.cancel() }
        pageRenderJobs.clear()
        inkSaveQueue.flushAllNowAsync()
        activeNoteEditor?.dismissSilently()
        libraryNotes.close()
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        preferencesPanel?.dismiss()
        scanSettings.close()
        translationSettings.close()
        uiScope.cancel()
        try { doubleClickReceiver?.unregister(this) } catch (_: Exception) {}
        colorBarPopup?.dismiss()
        translateJob?.cancel()
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.abortCurrentTranslation()
        workspace.viewport.removeCallbacks(resizeReader)
        try { localModelDialog?.dismiss() } catch (_: Throwable) {}
        localModelDialog = null
        pdfDoc?.let { old -> writes.launch { PdfEngine.closeDoc(old) } }
        super.onDestroy()
    }

    private var shelfOpen = false
    private var backCallback: android.window.OnBackInvokedCallback? = null

    private fun updateBackHandler() {
        if (Build.VERSION.SDK_INT < 33 || isDestroyed || !::leftShelfOverlay.isInitialized) return
        val open = !shelfOpen
        if (open && backCallback == null) {
            val callback = android.window.OnBackInvokedCallback {
                backToLibrary()
            }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        } else if (!open) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }

    private fun backToLibrary() {
        when {
            workspace.closeDrawer() -> Unit
            activeNoteEditor != null -> activeNoteEditor?.dismiss()
            else -> showLeftShelf()
        }
    }

    override fun onBackPressed() {
        if (shelfOpen) super.onBackPressed() else backToLibrary()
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
        navigation = ReaderNavigation(this, uiScope) { page, offset ->
            workspace.closeDrawer()
            goToPage(page, offsetPt = offset)
        }
        navigation.marksFor = { number ->
            pageSizesPt[number]?.let { (width, height) ->
                PageMarks(width, height, pageHighlights[number].orEmpty(), pageStrokeCache[number].orEmpty(),
                    RenderAccelPrefs.getHighlightWidthScale(this))
            }
        }
        translationSettings = TranslationSettings(rootContainer, uiScope) {
            translateJob?.cancel()
            pendingTranslateAfterModel = null
            inspector.translation.updateEngineBadge(QwenMtConfig.displayLabel(this))
            if (activeTranslateText.isNotEmpty()) {
                inspector.translation.show(activeTranslateText, "", "已切换引擎，点「重新翻译」继续")
            }
        }
        inspector = ReaderInspector(this,
            onOpen = ::jumpToIndex,
            onColor = { item, swatch ->
                val xy = IntArray(2).also(swatch::getLocationOnScreen)
                showColorBarFor(item, Rect(xy[0], xy[1], xy[0] + swatch.width, xy[1] + swatch.height))
            },
            onTranslate = ::startTranslate,
            translationCallbacks = TranslationPaneCallbacks(
                selectText = {
                    toolMode = ToolMode.TRANSLATE
                    workspace.closeDrawer()
                    showLightToast("在论文上划过要翻译的文字")
                },
                openSettings = ::showTranslationSettings,
                switchEngine = ::showTranslationSettings,
                retry = { if (activeTranslateText.isNotBlank()) launchTranslation(activeTranslateText) }
            ),
            getPage = { pageViews[currentPageVisible] },
            jump = { delta -> goToPage(currentPageVisible + delta) }
        )
        workspace = ReaderWorkspace(this, navigation, inspector, createTools(),
            ::showLeftShelf, ::showSettingsDialog)
        rootContainer.addView(workspace, FrameLayout.LayoutParams(-1, -1))
        inspector.onLeaveEditor = { activeNoteEditor?.dismiss() }
        workspace.onDrawerChange = {
            if (!workspace.showingInspector) activeNoteEditor?.dismiss()
            updateBackHandler()
            inspector.post { inspector.refreshPreview() }
            updateOverlayBlur()
        }
        workspace.title.text = "墨迹论文"
        workspace.setReadingActions(::resetFitWidth, ::adjustZoom)

        pdfScrollView = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        pdfPagesColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, dp(36f))
        }
        pdfScrollView.addView(pdfPagesColumn, ViewGroup.LayoutParams(-1, -2))
        workspace.viewport.addView(pdfScrollView, FrameLayout.LayoutParams(-2, -1))
        workspace.viewport.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                colorBarPopup?.dismiss()
                workspace.viewport.removeCallbacks(resizeReader)
                workspace.viewport.postOnAnimation(resizeReader)
            }
        }
        refreshModeButtonStyles()
        refreshIndexSidebar()
    }

    private val resizeReader = Runnable {
        if (!isDestroyed && currentDocInfo != null) {
            applyLayoutAndRenderForScale()
        }
    }

    private fun createTools(): LinearLayout {
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6f), 0, dp(6f), 0)
        }
        fun tool(mode: ToolMode, res: Int, label: String) {
            val button = icon(res, label) {
                toolMode = mode
                if (mode == ToolMode.TRANSLATE) {
                    if (workspace.docked) {
                        workspace.showInspector()
                        inspector.showTab(1)
                    } else showLightToast("在论文上划过要翻译的文字")
                } else if (mode == ToolMode.HIGHLIGHT) inspector.showTab(0)
                workspace.closeDrawer()
            }
            modeButtons[mode] = button
            bar.addView(button, LinearLayout.LayoutParams(0, dp(46f), 1f))
        }
        tool(ToolMode.HIGHLIGHT, R.drawable.ic_highlighter, "荧光笔")
        tool(ToolMode.PEN, R.drawable.ic_pen_tool, "圆珠笔")
        PEN_QUICK_COLORS.forEachIndexed { index, color ->
            val dot = View(this)
            val target = FrameLayout(this).apply {
                contentDescription = listOf("黑色圆珠笔", "红色圆珠笔", "蓝色圆珠笔")[index]
                tooltipText = contentDescription
                addView(dot, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER))
                setOnClickListener {
                    currentPenColor = color
                    getSharedPreferences("ink_write_prefs", MODE_PRIVATE).edit().putInt("pen_color", color).apply()
                    pageViews.values.forEach { it.penColor = color }
                    toolMode = ToolMode.PEN
                    workspace.closeDrawer()
                }
            }
            bar.addView(target, LinearLayout.LayoutParams(0, dp(48f), .94f))
            penColorDots.add(dot)
        }
        tool(ToolMode.ERASER, R.drawable.ic_eraser, "橡皮擦")
        pageUndo = icon(R.drawable.ic_undo, "撤销页面手写") { replayInk(pageInkHistory.undo()) }
        pageRedo = icon(R.drawable.ic_redo, "重做页面手写") { replayInk(pageInkHistory.redo()) }
        pageClear = icon(R.drawable.ic_trash, "清空本页手写") {
            val page = currentPageVisible
            val before = pageStrokeCache[page].orEmpty()
            if (before.isNotEmpty()) {
                pageInkHistory.record(page, before, emptyList())
                replayInk(InkHistory.State(page, emptyList()))
            }
        }
        for (target in listOf(pageUndo, pageRedo, pageClear)) {
            target.setPadding(dp(8f), dp(11f), dp(8f), dp(11f))
            bar.addView(target, LinearLayout.LayoutParams(0, dp(46f), 1f))
        }
        bar.addView(View(this).apply { setBackgroundColor(Glass.line) },
            LinearLayout.LayoutParams(dp(1f), dp(24f)).apply { setMargins(dp(5f), 0, dp(5f), 0) })
        tool(ToolMode.TRANSLATE, R.drawable.ic_languages, "划词翻译")
        return bar
    }

    private fun replayInk(state: InkHistory.State?) {
        val info = currentDocInfo ?: return
        if (state == null || state.page !in 0 until info.pageCount) return
        storeInk(info.docHash, state.page, state.strokes)
        pageViews[state.page]?.inkPadView?.setStrokes(state.strokes)
        if (state.page != currentPageVisible) goToPage(state.page, smooth = false)
    }

    private fun storeInk(hash: String, page: Int, strokes: List<InkStroke>) {
        if (strokes.isEmpty()) pageStrokeCache.remove(page) else pageStrokeCache[page] = strokes
        inkSaveQueue.submit(page, PendingInk(hash, strokes))
        navigation.refreshMarks(page)
        inspector.refreshPreview()
        refreshInkActions()
    }

    private fun refreshInkActions() {
        if (!::pageUndo.isInitialized) return
        val drawing = toolMode == ToolMode.PEN || toolMode == ToolMode.ERASER
        fun update(button: View, enabled: Boolean) {
            button.visibility = if (drawing) View.VISIBLE else View.GONE
            button.isEnabled = enabled
            button.alpha = if (enabled) 1f else .32f
        }
        update(pageUndo, pageInkHistory.canUndo)
        update(pageRedo, pageInkHistory.canRedo)
        update(pageClear, !pageStrokeCache[currentPageVisible].isNullOrEmpty())
        if (::workspace.isInitialized) workspace.expandedTools = drawing
    }

    private fun refreshModeButtonStyles() {
        refreshInkActions()
        modeButtons.forEach { (mode, view) -> view.markActive(mode == toolMode, primary = true) }
        penColorDots.forEachIndexed { index, dot ->
            val color = PEN_QUICK_COLORS[index]
            val selected = color == currentPenColor
            (dot.parent as View).isSelected = selected && toolMode == ToolMode.PEN
            dot.background = android.graphics.drawable.LayerDrawable(arrayOf(
                roundedBg(Color.TRANSPARENT, 12f, if (selected) color else Color.TRANSPARENT, 1.5f),
                roundedBg(color, 10f)
            )).apply {
                val inset = dp(4f)
                setLayerInset(1, inset, inset, inset, inset)
            }
        }
    }


    private val transfers by lazy {
        LibraryTransfers(this, rootContainer, uiScope, ::closeCurrentDocumentImmediately) { reset ->
            if (!shelfOpen) showLeftShelf()
            refreshShelfList(reset = reset)
        }
    }

    private val zoteroTransfers by lazy {
        ZoteroTransfers(this, rootContainer, uiScope) {
            refreshShelfList(reset = true, reloadNotes = true)
            ensureDailySnapshot()
        }
    }

    private val libraryNotes by lazy {
        LibraryNotes(rootContainer, uiScope, ::mutateLibrary, {
            pendingImageEditor = it
            launchNoteImagePicker()
        }, zoteroTransfers::saveAttachment)
    }

    private fun buildLeftShelfOverlay() {
        leftShelfOverlay = LibraryShelf(this, uiScope,
            onImport = { importFolder = leftShelfOverlay.importFolder; launchPdfPicker() },
            onZotero = { zoteroTransfers.open(leftShelfOverlay.importFolder) },
            onMaterials = libraryNotes::open,
            onDemo = { openDocument(Source.Demo) },
            onOpen = ::openExistingDoc,
            onDelete = ::confirmDeleteDocument,
            mutate = ::mutateLibrary,
            searchContents = { term -> withContext(WorkThreads.io) { db.searchContents(term) } },
            onReference = ::showReferenceEditor,
            onSettings = ::showLibrarySettings,
            onBackup = { transfers.open() },
            onClose = ::hideLeftShelf
        )
        rootContainer.addView(leftShelfOverlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun mutateLibrary(write: IndexDatabase.() -> Unit) {
        uiScope.launch {
            try {
                withContext(WorkThreads.storage) { db.write() }
                refreshShelfList(reloadNotes = true)
                ensureDailySnapshot()
            } catch (error: Exception) {
                showLightToast(if (error is IllegalArgumentException) error.message ?: "更新失败"
                    else "更新失败，请检查名称、文件和存储空间")
            }
        }
    }

    private fun showReferenceEditor(info: PdfDocInfo) {
        PaperReferenceEditor(rootContainer, uiScope, info) { reference ->
            mutateLibrary {
                val current = requireNotNull(getDoc(info.docHash)) { "文献已变化" }
                changeLibrary(LibraryEdit.Details(info.docHash, current.title, current.metadata.copy(reference = reference)))
            }
        }.open()
    }

    private var snapshotJob: Job? = null
    private fun ensureDailySnapshot() {
        if (snapshotJob?.isActive == true) return
        val app = applicationContext
        snapshotJob = uiScope.launch(WorkThreads.io) {
            runCatching { LibrarySnapshots.schedule(app) }.onFailure {
                android.util.Log.w("InkIndex", "无法安排文库快照", it)
            }
            runCatching { LibrarySnapshots.daily(app) }.onFailure {
                android.util.Log.w("InkIndex", "文库快照未完成", it)
            }
        }
    }

    private fun rememberReadingPosition() {
        val hash = currentDocInfo?.docHash ?: return
        val page = currentCenterPage(lookAhead = 0)
        val scale = currentPxPerPt
        val zoom = userZoomFactor ?: 1f
        val offset = (pdfScrollView.scrollY - estimatedOffsetForPage(page)).coerceAtLeast(0) / scale
        writes.launch { writeSafely { db.updateDocPosition(hash, page, scale, zoom, offset) } }
    }

    private fun updateOverlayBlur() {
        if (Build.VERSION.SDK_INT < 31) return
        fun blur() = android.graphics.RenderEffect.createBlurEffect(
            dp(6f).toFloat(), dp(6f).toFloat(), android.graphics.Shader.TileMode.CLAMP
        )
        // Only blur the obscured layer. Drawing on the PDF always uses the unfiltered canvas.
        workspace.viewport.setRenderEffect(if (workspace.drawerOpen && !shelfOpen) blur() else null)
    }

    private fun showLeftShelf() {
        activeNoteEditor?.dismiss()
        colorBarPopup?.dismiss()
        workspace.closeDrawer()
        workspace.visibility = View.INVISIBLE
        workspace.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        WindowCompat.getInsetsController(window, rootContainer).show(WindowInsetsCompat.Type.systemBars())
        inkSaveQueue.flushAllNowAsync()
        shelfOpen = true
        refreshShelfList()
        updateOverlayBlur()
        leftShelfOverlay.open()
        updateBackHandler()
    }

    private fun hideLeftShelf() {
        workspace.visibility = View.VISIBLE
        workspace.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        WindowCompat.getInsetsController(window, rootContainer).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        shelfOpen = false
        updateOverlayBlur()
        leftShelfOverlay.close()
        updateBackHandler()
    }


    private fun refreshShelfList(reset: Boolean = false, reloadNotes: Boolean = false) {
        val gen = ++shelfRefreshGeneration
        if (shelfOpen) rememberReadingPosition()
        val hash = currentDocInfo?.docHash
        uiScope.launch {
            try {
                val (data, notes) = withContext(WorkThreads.storage) {
                    db.libraryData() to if (reloadNotes && hash != null) db.getIndexes(hash) else null
                }
                val library = withContext(WorkThreads.compute) { LibraryCatalog(data) }
                if (gen != shelfRefreshGeneration) return@launch
                val current = currentDocInfo
                if (current != null && current.docHash == hash) {
                    library.documents[hash]?.let { updated ->
                        currentDocInfo = current.copy(title = updated.title, metadata = updated.metadata,
                            folderId = updated.folderId, otherFolders = updated.otherFolders, related = updated.related)
                        workspace.title.text = updated.title
                    }
                    if (notes != null && shelfOpen) {
                        highlightById.clear()
                        notes.forEach { highlightById[it.indexId] = it }
                        refreshVisibleHighlights()
                        refreshIndexSidebar()
                    }
                }
                if (shelfOpen) leftShelfOverlay.bind(library, hash, reset)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                showLightToast("读取文献库失败")
            }
        }
    }

    private fun confirmDeleteDocument(doc: PdfDocInfo) {
        rootContainer.confirmLibraryAction("移至回收站？",
            "《${doc.title}》和它的笔记、图片及手写内容都会保留，可以在回收站还原。", "移至回收站", true) {
            if (currentDocInfo?.docHash == doc.docHash) closeCurrentDocumentImmediately()
            mutateLibrary { deleteDoc(doc.docHash) }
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
        dismissAllPopupsSilently()
        // Queue the final strokes before the document deletion transaction.
        inkSaveQueue.flushAllNowAsync()
        pdfDoc?.let { old -> writes.launch { PdfEngine.closeDoc(old) } }
        pdfDoc = null
        currentDocInfo = null
        navigation.bind(null, 0)
        inspector.reset()
        pageViews.values.forEach { runCatching { it.releaseResources() } }
        pageViews.clear()
        pageOuterContainers.clear()
        pageSizesPt.clear()
        pageTextCache.clear()
        pageStrokeCache.clear()
        pageInkHistory.reset()
        pageHighlights = emptyMap()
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
        runCatching { activeNoteEditor?.dismissSilently() }
        activeNoteEditor = null
        editingIndexId = null
        pendingImageEditor = null
        runCatching { colorBarPopup?.dismiss() }
        colorBarPopup = null
        translateJob?.cancel()
        activeTranslateText = ""
        pendingTranslateAfterModel = null
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.abortCurrentTranslation()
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

    private fun applyPenWidth() {
        pageViews.values.forEach { it.penWidthPt = currentPenWidthPt }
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

    // ==================== 文档打开与页面渲染 ====================

    private fun openExistingDoc(info: PdfDocInfo) = openDocument(Source.Existing(info))

    private fun importPdfFromUri(uri: Uri) = openDocument(Source.Import(uri, importFolder))

    private fun openDocument(source: Source) {
        docOpenJob?.cancel()
        activeNoteEditor?.dismiss()
        rememberReadingPosition()
        docOpenJob = uiScope.launch {
            var opened: ReaderRepository.OpenDocument? = null
            try {
                inkSaveQueue.flushAll()
                // A switch waits for the preceding note/ink writes, including an immediate reopen.
                withContext(WorkThreads.storage) { opened = repository.open(source) }
                val bundle = checkNotNull(opened)
                opened = null
                showDocument(bundle)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (currentDocInfo == null) showLeftShelf()
                showLightToast("打开 PDF 失败：${error.message ?: "文件格式不支持"}")
            } finally {
                // A newer open request may have won during blocking file I/O.
                opened?.let { pending -> writes.launch { PdfEngine.closeDoc(pending.doc) } }
            }
        }
    }

    private fun showDocument(bundle: ReaderRepository.OpenDocument) {
        hideLeftShelf()
        ensureDailySnapshot()
        val generation = ++docLoadGeneration
        docPreloadJob?.cancel()
        nearRenderJob?.cancel()
        pageRenderJobs.values.forEach { it.cancel() }
        pageRenderJobs.clear()
        activeNoteEditor?.dismiss()
        dismissAllPopupsSilently()
        inkSaveQueue.flushAllNowAsync()
        pdfDoc?.let { old -> writes.launch { PdfEngine.closeDoc(old) } }
        pdfDoc = bundle.doc
        currentDocInfo = bundle.info
        pageTextCache.clear()
        pageStrokeCache.clear()
        pageInkHistory.reset()
        pageSizesPt.clear()
        pageViews.values.forEach { runCatching { it.releaseResources() } }
        pageViews.clear()
        pageOuterContainers.clear()
        highlightById.clear()
        pageHighlights = emptyMap()
        bitmapCache.evictAll()

        bundle.strokesMap.forEach { (k, v) -> pageStrokeCache[k] = v }
        for (p in 0 until bundle.info.pageCount) {
            pageSizesPt[p] = bundle.sizes[p]
        }
        bundle.savedIndexes.forEach { highlightById[it.indexId] = it }
        pageHighlights = bundle.savedIndexes.groupBy { it.pageIndex }

        val firstSize = pageSizesPt[0] ?: (595.28f to 841.89f)
        userZoomFactor = bundle.info.zoomFactor.takeUnless { it == 1f }
        selectedIndexId = null
        inspector.reset()
        inspector.translation.updateEngineBadge(QwenMtConfig.displayLabel(this))
        navigation.bind(bundle.doc, bundle.info.lastPage)
        val defaultScale = computeFitPxPerPt(firstSize.first)
        currentPxPerPt = userZoomFactor?.let { (defaultScale * it).coerceIn(0.5f, 6f) } ?: defaultScale
        workspace.viewport.scrollTo(0, 0)
        currentPageVisible = bundle.info.lastPage
        lastPageWindowCenter = -1
        updatePageIndicator()
        workspace.title.text = bundle.info.title

        // 先只把包含起始页的窗口页挂载出来，立即展示、立即可写可划，不等全部占位页入列
        pdfPagesColumn.removeAllViews()
        val startRange = PageWindowPlanner.mountRange(bundle.info.lastPage, bundle.info.pageCount)
        for (p in startRange) {
            ensureOuterInColumn(p)
            mountPage(p)
        }
        refreshIndexSidebar()
        // A posted scroll can run before the new column has a height. Restore only once
        // the page placeholders have been measured, using the current window's scale.
        fun restorePosition() {
            pdfPagesColumn.doOnNextLayout {
                if (generation != docLoadGeneration) return@doOnNextLayout
                val y = estimatedOffsetForPage(bundle.info.lastPage) +
                    (bundle.info.offsetPt * currentPxPerPt).toInt()
                pdfScrollView.scrollTo(0, y)
                syncPageWindow(force = true)
            }
            pdfPagesColumn.requestLayout()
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
            if (genNow == docLoadGeneration) restorePosition()
        }

        startBackgroundTextAndBitmapPreload(bundle.info.pageCount, generation)
    }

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
            background = roundedBg(Color.WHITE, 9f)
            clipToOutline = true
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
        var y = pdfPagesColumn.paddingTop
        for (i in 0 until p) {
            val sizePt = pageSizesPt[i] ?: (595.28f to 841.89f)
            y += (sizePt.second * currentPxPerPt).toInt().coerceAtLeast(64) + marginBottom
        }
        return y.coerceAtLeast(0)
    }

    private fun currentCenterPage(lookAhead: Int = dp(120f)): Int {
        val info = currentDocInfo ?: return 0
        val n = info.pageCount
        if (n <= 1) return 0
        // 纯算术估算当前 scrollY 落在哪一页（O(n) 简单加法或近似公式，不碰 View 测量），极快
        val scrollY = pdfScrollView.scrollY
        val targetY = scrollY + lookAhead
        var acc = pdfPagesColumn.paddingTop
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
            if (PageWindowPlanner.shouldUnload(p, center, info.pageCount)) {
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
            pageHighlights[p].orEmpty(),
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
        pv.neighborPage = { pageViews[it] }
        pv.onMissingPageText = ::loadPageTextAndRetrySelection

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
        pageRenderJobs.remove(p)?.cancel()
        pv.releaseResources()
        val outer = pv.tag as? ViewGroup ?: pageOuterContainers[p]
        try { outer?.removeView(pv) } catch (_: Throwable) {}
    }

    private fun loadPageTextAndRetrySelection(pageView: PdfPageView, retry: () -> Unit) {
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
            navigation.indexText(p, model)
            pageViews[p]?.setPageText(model)
            // 若该页当前挂载的仍是同一 View 实例，立即重试识别该笔划过的区域
            if (pageViews[p] === pageView) retry()
        }
    }

    private val priorityTextPages = mutableSetOf<Pair<Int, Int>>()
    private fun prefetchPageTextNow(page: Int) {
        val doc = pdfDoc ?: return
        val hash = currentDocInfo?.docHash ?: return
        val key = docLoadGeneration to page
        if (!priorityTextPages.add(key)) return
        uiScope.launch {
            try {
                val model = withContext(WorkThreads.io) { PdfEngine.pageText(doc, page) }
                if (pdfDoc === doc && currentDocInfo?.docHash == hash) {
                    pageTextCache[page] = model
                    navigation.indexText(page, model)
                    pageViews[page]?.setPageText(model)
                }
            } catch (_: Throwable) {
            } finally {
                priorityTextPages.remove(key)
            }
        }
    }

    private fun computeFitPxPerPt(pageWidthPt: Float): Float {
        val width = workspace.viewport.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        return (width.toFloat() / pageWidthPt.coerceAtLeast(1f)).coerceAtMost(6f)
    }

    private fun resetFitWidth() {
        userZoomFactor = null
        applyLayoutAndRenderForScale()
    }

    private fun adjustZoom(multiplier: Float) {
        val base = userZoomFactor ?: 1f
        val next = (base * multiplier).coerceIn(0.6f, 3.2f)
        userZoomFactor = next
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
        if (scale == currentPxPerPt) { updatePageIndicator(); return }
        val page = currentCenterPage(lookAhead = 0)
        val heightPt = pageSizesPt[page]?.second ?: 841.89f
        val offset = pdfScrollView.scrollY - estimatedOffsetForPage(page)
        val restoredOffset = ReaderSizing.scrollAfterResize(offset,
            (heightPt * currentPxPerPt).toInt(), (heightPt * scale).toInt())
        currentPxPerPt = scale
        pageRenderJobs.values.forEach { it.cancel() }
        pageRenderJobs.clear()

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
        pdfPagesColumn.doOnNextLayout {
            if (currentDocInfo !== info || currentPxPerPt != scale) return@doOnNextLayout
            pdfScrollView.scrollTo(0, estimatedOffsetForPage(page) + restoredOffset)
            if (userZoomFactor == null) workspace.viewport.scrollTo(0, 0)
            syncPageWindow(force = true)
            inspector.refreshPreview()
        }
        pdfPagesColumn.requestLayout()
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
                    navigation.indexText(p, model)
                    pageViews[p]?.setPageText(model)

                    val repaired = withContext(WorkThreads.compute) {
                        computeAnchorRepairsForPage(p, model)
                    }
                    if (repaired.isNotEmpty() && generation == docLoadGeneration) {
                        repaired.filter { highlightById[it.indexId] === it }.forEach(::persist)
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
            // Standalone notes and PDF-native annotations have no character anchors to repair.
            // Searching their titles can otherwise paint an unrelated occurrence of the same text.
            if (item.quads.isEmpty() || item.charEnd <= item.charStart) continue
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
        pageHighlights = highlightById.values.groupBy { it.pageIndex }
        for ((p, pv) in pageViews) pv.setHighlights(pageHighlights[p].orEmpty())
        navigation.refreshMarks()
        inspector.refreshPreview()
    }

    private fun ensurePageMounted(p: Int): PdfPageView? {
        pageViews[p]?.let { return it }
        ensureOuterInColumn(p)
        mountPage(p)
        val pv = pageViews[p]
        if (pv != null) renderNearPages(p)
        return pv
    }

    private fun goToPage(page: Int, smooth: Boolean = true, offsetPt: Float = 0f) {
        val info = currentDocInfo ?: return
        val targetPage = page.coerceIn(0, (info.pageCount - 1).coerceAtLeast(0))
        currentPageVisible = targetPage
        updatePageIndicator()
        val outer = ensureOuterInColumn(targetPage)
        ensurePageMounted(targetPage)
        val scrollTarget = (if (outer.top > 0) outer.top else estimatedOffsetForPage(targetPage)) + (offsetPt * currentPxPerPt).toInt()
        if (smooth) pdfScrollView.smoothScrollTo(0, scrollTarget) else pdfScrollView.scrollTo(0, scrollTarget)
        val scale = currentPxPerPt
        val zoom = userZoomFactor ?: 1f
        writes.launch { writeSafely { db.updateDocPosition(info.docHash, targetPage, scale, zoom, offsetPt) } }
        renderNearPages(targetPage)
    }

    private fun updatePageIndicator() {
        val count = currentDocInfo?.pageCount ?: 0
        val label = if (count > 0) "${currentPageVisible + 1} / $count" else ""
        val zoom = Math.round((userZoomFactor ?: 1f) * 100f)
        workspace.updatePage(label, zoom)
        refreshInkActions()
        val y = pdfScrollView.scrollY - (pageOuterContainers[currentPageVisible]?.top ?: 0)
        navigation.update(currentPageVisible, y / currentPxPerPt)
        inspector.refreshPreview()
    }

    // ==================== 阅读设置 ====================

    private fun openSettingsSafely(label: String, open: () -> Unit) {
        if (isDestroyed || isFinishing) return
        try {
            open()
        } catch (error: Exception) {
            CrashLogger.record(applicationContext, Thread.currentThread(), error)
            showLightToast("${label}暂时无法打开，请重试")
        }
    }

    private fun showTranslationSettings() = openSettingsSafely("翻译设置", translationSettings::open)

    private fun showSettingsDialog() = openSettingsSafely("阅读设置") {
        if (preferencesPanel?.isShowing == true) return@openSettingsSafely
        val panel = com.guzifeng.oppowrite.ui.ReadingPreferences(this, rootContainer)
        val prefs = getSharedPreferences("ink_write_prefs", Context.MODE_PRIVATE)
        panel.section("书写与标记")
        fun penWidth() = "%.1f pt".format(currentPenWidthPt)
        panel.stepper("笔宽", penWidth()) { direction ->
            currentPenWidthPt = (currentPenWidthPt + direction * 0.4f).coerceIn(1f, 8f)
            prefs.edit().putFloat("pen_width_pt", currentPenWidthPt).apply()
            applyPenWidth()
            penWidth()
        }
        var highlight = RenderAccelPrefs.getHighlightWidthScale(this)
        panel.stepper("荧光宽度", "%.1f×".format(highlight)) { direction ->
            highlight = ((Math.round(highlight * 10) + direction).coerceIn(8, 22)) / 10f
            RenderAccelPrefs.setHighlightWidthScale(this, highlight)
            pageViews.values.forEach { it.highlightWidthScale = highlight }
            navigation.refreshMarks()
            inspector.refreshPreview()
            "%.1f×".format(highlight)
        }
        panel.toggle("手指书写", fingerDrawingEnabled) { enabled ->
            fingerDrawingEnabled = enabled
            pageViews.values.forEach { it.fingerDrawingEnabled = enabled }
            prefs.edit().putBoolean("finger_drawing_enabled", enabled).apply()
        }
        panel.toggle("停顿成形", shapeHoldEnabled) { enabled ->
            shapeHoldEnabled = enabled
            pageViews.values.forEach { it.shapeHoldEnabled = enabled }
            prefs.edit().putBoolean("shape_hold_enabled", enabled).apply()
        }


        panel.section("翻译")
        panel.action("翻译设置", QwenMtConfig.displayLabel(this)) { panel.dismiss(); showTranslationSettings() }
        currentDocInfo?.let { info ->
            panel.action("本篇翻译参考", if (info.metadata.reference.enabled) "已启用" else "未启用") {
                panel.dismiss()
                showReferenceEditor(info)
            }
        }
        showPreferences(panel)
    }

    private fun showLibrarySettings() = openSettingsSafely("文库设置") {
        if (preferencesPanel?.isShowing == true) return@openSettingsSafely
        val panel = ReadingPreferences(this, rootContainer, "文库设置")
        panel.section("文库与导出")
        panel.action("导入 Zotero", "RDF 或 ZIP") { panel.dismiss(); zoteroTransfers.open(leftShelfOverlay.importFolder) }
        panel.action("备份与还原", "整库 ZIP") { panel.dismiss(); transfers.open() }
        panel.action("导出单篇论文", "带批注 PDF") { panel.dismiss(); choosePaperToExport() }
        panel.action("阅读设置") { panel.dismiss(); showSettingsDialog() }
        panel.section("翻译与扫译")
        val model = com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.status.value
        panel.action("翻译设置", QwenMtConfig.displayLabel(this)) { panel.dismiss(); showTranslationSettings() }
        panel.action("全局悬浮扫译", if (GlobalScanOverlayService.running.value) "运行中" else "未开启") {
            panel.dismiss()
            openSettingsSafely("全局扫译", scanSettings::open)
        }
        translateModeToggleView = panel.action("本地翻译模型", hyMtPhaseTag(model.phase)) { showLocalModelDialog() }
        panel.section("性能与诊断")
        panel.action("硬件加速与驱动") {
            panel.dismiss()
            startActivity(Intent(this, GpuAccelActivity::class.java))
        }
        val logs = runCatching { CrashLogger.listCrashLogs(this).size }.getOrDefault(0)
        panel.action("崩溃日志", if (logs > 0) "${logs} 条" else "") { showCrashLogDialog() }
        showPreferences(panel)
    }

    private fun showPreferences(panel: ReadingPreferences) {
        preferencesPanel = panel
        panel.setOnDismissListener {
            preferencesPanel = null
            translateModeToggleView = null
        }
        panel.show()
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
                        if (p == currentPageVisible) inspector.refreshPreview()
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
        override fun onHighlightDraftCreated(drafts: List<InkIndex>, anchorScreenRect: Rect) {
            handleHighlightDraftCreated(drafts, anchorScreenRect)
        }

        override fun onHighlightClicked(item: InkIndex, anchorInPageView: RectF) {
            // 点击高亮只更新选中态颜色（不重建侧栏 View 树），并直接打开笔记编辑区
            selectedIndexId = item.indexId
            inspector.showTab(0)
            inspector.select(item)
            highlightById[item.indexId]?.let(::openNote)
        }

        override fun onTranslateRequested(pageView: PdfPageView, text: String, anchorInPageView: RectF) {
            startTranslate(text)
        }

        override fun onFreeInkChanged(pageIndex: Int, strokes: List<InkStroke>) {
            val info = currentDocInfo ?: return
            // Only the list changes after a pen-up. Share the immutable point arrays across history entries.
            val snapshot = strokes.toList()
            pageInkHistory.record(pageIndex, pageStrokeCache[pageIndex].orEmpty(), snapshot)
            storeInk(info.docHash, pageIndex, snapshot)
        }

        override fun onPalmRejected() {
            // 防误触静默拦截，不震动也不刷 Toast（保持书写沉浸感）
        }

        override fun onPenModeRequestFromInkPad(mode: ToolMode) {
            toolMode = mode
        }
    }

    private fun handleHighlightDraftCreated(drafts: List<InkIndex>, anchorScreenRect: Rect) {
        val hash = currentDocInfo?.docHash ?: return
        if (drafts.isEmpty() || drafts.any { it.docHash != hash }) return
        val parts = drafts.map { (pageViews[it.pageIndex] ?: return) to it }
        colorBarPopup?.dismiss()
        // A downward stroke already carries its grey colour. Do not replace existing notes
        // or a chosen colour if the user retraces the same lines.
        if (drafts.all { it.color != Color.TRANSPARENT }) {
            val additions = drafts.filter { draft ->
                highlightById.values.none { it.pageIndex == draft.pageIndex && overlapRatio(it.quads, draft.quads) > .72f }
            }
            if (additions.isNotEmpty()) commitSelection(additions, drafts.first().color)
            return
        }
        parts.forEach { (page, draft) -> page.previewSelection(draft.quads) }
        val bar = ColorBarPopup(parts.first().first)
        colorBarPopup = bar
        bar.show(anchorScreenRect,
            translate = { startTranslate(ReadingFlowCore.joinWrappedLines(drafts.map { it.quotedText })) },
            onClose = { parts.forEach { (page, _) -> page.previewSelection(emptyList()) } }
        ) { color ->
            if (parts.all { (page, draft) -> pageViews[draft.pageIndex] === page }) {
                commitSelection(drafts, color)
            }
        }
    }

    private fun commitSelection(drafts: List<InkIndex>, color: Int) {
        var seq = highlightById.values.maxOfOrNull { it.seqNo } ?: 0
        val snapshots = drafts.map { draft ->
            val target = highlightById.values.firstOrNull {
                it.pageIndex == draft.pageIndex && overlapRatio(it.quads, draft.quads) > 0.72f
            } ?: draft.copy(seqNo = ++seq)
            target.color = color
            highlightById[target.indexId] = target
            target.snapshot()
        }
        writes.launch { writeSafely { db.upsertSelection(snapshots) } }
        refreshVisibleHighlights()
        refreshIndexSidebar(highlightId = snapshots.first().indexId)
    }

    private fun showColorBarFor(target: InkIndex, anchorScreenRect: Rect) {
        val anchorView = pageViews[target.pageIndex] ?: ensurePageMounted(target.pageIndex) ?: pdfScrollView
        if (colorBarPopup?.isShowing() == true) colorBarPopup?.dismiss()
        val bar = ColorBarPopup(anchorView)
        colorBarPopup = bar
        try {
            bar.show(anchorScreenRect, target.color) { pickedColor ->
                if (highlightById[target.indexId] == null) return@show
                val cur = highlightById[target.indexId] ?: target
                cur.color = pickedColor
                highlightById[target.indexId] = cur
                persist(cur)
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

    private fun refreshIndexSidebar(highlightId: String? = null) {
        if (highlightId != null) selectedIndexId = highlightId
        val items = highlightById.values.sortedWith(compareBy<InkIndex> { it.pageIndex }.thenBy { it.quads.firstOrNull()?.top ?: 0f })
        inspector.bind(items, selectedIndexId)
        inspector.refreshPreview()
    }

    private fun jumpToIndex(item: InkIndex) {
        if (item.quads.isEmpty()) return openNote(item)
        val pv = ensurePageMounted(item.pageIndex) ?: return
        currentPageVisible = item.pageIndex
        updatePageIndicator()
        val y = estimatedOffsetForPage(item.pageIndex) +
            ((item.quads.firstOrNull()?.top ?: 0f) * pv.getScalePxPerPt()).toInt() - dp(150f)
        pdfScrollView.smoothScrollTo(0, y.coerceAtLeast(0))
        pv.highlightAndFlash(item.indexId)
        renderNearPages(item.pageIndex)
        openNote(item)
    }

    private fun openNote(item: InkIndex) {
        if (item.docHash != currentDocInfo?.docHash || item.indexId !in highlightById.keys) return
        colorBarPopup?.dismiss()
        activeNoteEditor?.dismiss()
        workspace.showInspector()
        val editor = NoteEditor(this, inspector.editor, noteEditorCallbacks)
        editor.onRequestPickImage = {
            pendingImageEditor = it
            launchNoteImagePicker()
        }
        activeNoteEditor = editor
        editingIndexId = item.indexId
        selectedIndexId = item.indexId
        editor.show(item)
        inspector.showTab(0)
        inspector.select(item)
    }

    private val noteEditorCallbacks = object : NoteEditor.Callbacks {
        override fun onSave(index: InkIndex) {
            // 若该索引已被删除则忽略迟到回调，防止已删除批注被复活
            if (highlightById[index.indexId] == null) return
            highlightById[index.indexId] = index
            persist(index)
            refreshVisibleHighlights()
            refreshIndexSidebar(highlightId = index.indexId)
        }

        override fun onDelete(index: InkIndex) {
            // 先同步更新内存并立即刷新界面（用户点删除立刻看到高亮与索引卡片消失），不等待数据库 IO
            highlightById.remove(index.indexId)
            if (selectedIndexId == index.indexId) selectedIndexId = null
            if (editingIndexId == index.indexId) {
                editingIndexId = null
                activeNoteEditor = null
                inspector.showTab(0)
            }
            refreshVisibleHighlights()
            refreshIndexSidebar()
            val draft = index.snapshot()
            writes.launch { writeSafely {
                db.writableDatabase.transaction {
                    db.upsertIndex(draft)
                    db.deleteIndex(draft.indexId)
                }
            } }
        }

        override fun onTranslateText(text: String) {
            startTranslate(text)
        }

        override fun onDismissed(index: InkIndex) {
            if (editingIndexId == index.indexId) {
                editingIndexId = null
                activeNoteEditor = null
                inspector.showTab(0)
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

    // ==================== 右栏翻译 ====================

    private fun startTranslate(text: String) {
        activeTranslateText = text
        workspace.showInspector()
        inspector.showTab(1)
        launchTranslation(text)
    }

    private fun launchTranslation(text: String) {
        val clean = text.trim()
        val pane = inspector.translation
        pendingTranslateAfterModel = null
        val label = QwenMtConfig.displayLabel(this)
        val online = QwenMtConfig.getEngineMode(this) == TranslationEngineMode.QWEN_MT
        pane.updateEngineBadge(label)
        pane.show(text, "", "$label · 准备中…")
        if (clean.isEmpty()) {
            pane.show(text, "", "没有可翻译的文字")
            return
        }
        // 连续划词抢占：立即取消上一段未完成的推理，优先响应最新选中的文字，绝不排队积压
        translateJob?.cancel()
        com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.abortCurrentTranslation()

        val info = currentDocInfo ?: return
        val preferred = currentPageVisible
        val contextOn = QwenMtConfig.isPaperContextEnabled(this)
        val pages = if (contextOn) ((preferred - 2..preferred + 2) + listOf(0, 1))
            .associateWith { pageTextCache[it]?.text.orEmpty() } else emptyMap()
        translateJob = uiScope.launch {
            try {
                val hint = (if (contextOn) withContext(WorkThreads.compute) {
                    val (_, page) = PaperContextExtractor.selectBestPageText(pages, preferred, clean)
                    QwenMtContextStore.PageContextHint(
                        info.title,
                        PaperContextExtractor.extractSurroundingPassage(page, clean),
                        PaperContextExtractor.extractAbstractSnippet(pages[0].orEmpty(), pages[1].orEmpty()),
                        PaperContextExtractor.extractPrecedingContext(page, clean),
                        info.docHash
                    )
                } else QwenMtContextStore.PageContextHint(documentId = info.docHash)).withPaper(info)
                val (engineLabel, result) = TranslationManager.translateSmart(
                    hint = hint,
                    context = this@MainActivity,
                    text = clean,
                    onStatus = { msg ->
                        mainHandler.post {
                            if (activeTranslateText == text && isActive) {
                                pane.show(text, "", msg)
                            }
                        }
                    },
                    onPartial = { partial ->
                        mainHandler.post {
                            if (activeTranslateText == text && isActive) {
                                pane.show(text, partial, "$label · 翻译中")
                            }
                        }
                    }
                )
                if (activeTranslateText == text && isActive) {
                    pane.show(text, result, engineLabel)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // 切换文档或新划词抢占，属正常流程，不显示错误
            } catch (t: Throwable) {
                if (!isActive) return@launch
                if (activeTranslateText == text) {
                    val detail = if (online) t.message ?: "在线翻译失败，请检查网络和密钥"
                        else com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine.friendlyError(t)
                    when (t) {
                        is QwenMtMissingKeyException -> pane.showError(
                            text, "请填写百炼 API Key，或切回混元本地翻译。", "打开翻译设置", ::showTranslationSettings
                        )
                        is com.guzifeng.oppowrite.translate.hymt.HyMtModelNotFoundException,
                        is com.guzifeng.oppowrite.translate.hymt.HyMtIncompatibleModelException -> {
                            pane.show(text, "", "需安装混元本地权重，请在弹出的窗口中下载或选择已有文件")
                            pendingTranslateAfterModel = text
                            showLocalModelDialog(autoOpen = true)
                        }
                        else -> pane.show(text, "", detail)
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
        if (transfers.handle(requestCode, uri) || zoteroTransfers.handle(requestCode, uri)) return
        if (requestCode == REQ_PICK_PDF) {
            importPdfFromUri(uri)
        } else if (requestCode == REQ_PICK_NOTE_IMAGE) {
            val popup = pendingImageEditor
            pendingImageEditor = null
            if (popup != null) {
                popup.handlePickedImage(uri)
            } else {
                showLightToast("批注浮窗已关闭，图片未添加")
            }
        }
    }


    private fun choosePaperToExport() {
        uiScope.launch {
            val documents = withContext(WorkThreads.storage) { db.listDocs().filter { it.hasPdf } }
            if (documents.isEmpty()) {
                showLightToast("请先导入 PDF")
                return@launch
            }
            val choices = ReadingPreferences(this@MainActivity, rootContainer, "导出单篇论文", 530)
            val form = column()
            val search = form.field("选择文献", hint = "按标题搜索")
            val options = column()
            form.addView(options)
            fun filter(query: String) {
                options.removeAllViews()
                val matches = documents.filter { it.title.contains(query.trim(), ignoreCase = true) }
                matches.take(80).forEach { doc ->
                    options.addView(caption(doc.title, 15f, Glass.blue).apply {
                        setPadding(dp(10f), dp(12f), dp(10f), dp(12f))
                        minimumHeight = dp(50f)
                        setOnClickListener { choices.dismiss(); exportPdfWithAnnotations(doc) }
                    })
                }
                if (matches.isEmpty()) options.addView(caption("没有找到匹配的文献", 14f, Glass.muted))
                if (matches.size > 80) options.addView(caption("继续输入标题以缩小范围", 14f, Glass.muted))
            }
            search.doAfterTextChanged { filter(it.toString()) }
            filter("")
            choices.content(form)
            choices.show()
        }
    }

    private fun exportPdfWithAnnotations(info: PdfDocInfo) {
        showLightToast("正在导出带荧光与批注的 PDF…")
        uiScope.launch {
            try {
                inkSaveQueue.flushAll()
                val exportDir = File(filesDir, "exports").apply { mkdirs() }
                val safeName = info.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(48)
                val stamp = SimpleDateFormat("MMdd_HHmmss_SSS", Locale.US).format(Date())
                val outFile = File(exportDir, "${safeName}_批注_${stamp}.pdf")
                val (allIndexes, allStrokes) = withContext(WorkThreads.storage) {
                    db.getIndexes(info.docHash) to db.getDocumentInk(info.docHash)
                }
                withContext(WorkThreads.io) {
                    PdfEngine.exportAnnotatedPdf(applicationContext, File(info.filePath), allIndexes, allStrokes, outFile)
                }
                check(outFile.length() > 0L) { "导出文件为空" }
                rootContainer.confirmLibraryAction("已导出完整 PDF",
                    "已写入 ${allIndexes.size} 条高亮与 ${allStrokes.values.sumOf { it.size }} 笔手写。全部附件和笔记格式请使用整库备份。", "分享 / 打开") {
                    shareExportedFile(outFile)
                }
            } catch (t: Exception) {
                showLightToast("导出 PDF 失败，请检查原文件和可用空间")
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
        ReaderScanSource.active = readerScan
        ensureDailySnapshot()
        scanSettings.refreshPermissions()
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
