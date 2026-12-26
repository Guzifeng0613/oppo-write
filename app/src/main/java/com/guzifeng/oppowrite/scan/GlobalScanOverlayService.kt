package com.guzifeng.oppowrite.scan

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.guzifeng.oppowrite.MainActivity
import com.guzifeng.oppowrite.translate.TranslationManager
import com.guzifeng.oppowrite.translate.hymt.HyMtModelNotFoundException
import com.guzifeng.oppowrite.translate.hymt.HyMtIncompatibleModelException
import com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtMissingKeyException
import com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode
import com.guzifeng.oppowrite.ui.Glass
import com.guzifeng.oppowrite.ui.frost
import com.guzifeng.oppowrite.ui.surface
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/**
 * 全局扫译悬浮窗前台服务（参考 ScanSearch 的悬浮窗交互，纯原生 View 实现，无 WebView）。
 * 交互：
 * - 点按悬浮球「译」：一键读取当前屏幕可见文本，按单/双栏阅读顺序合并后翻译；
 * - 长按悬浮球「译」或点卡片「选块」：列出屏幕文字块供勾选，只翻译选中的段落；
 * - 译文卡片：可拖动、支持流式显示、切换 Qwen-MT/混元本地重译、展开原文对照、一键复制译文、收起隐藏。
 */
class GlobalScanOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.guzifeng.oppowrite.scan.action.START"
        const val ACTION_STOP = "com.guzifeng.oppowrite.scan.action.STOP"
        const val CHANNEL_ID = "global_scan_translate"
        private const val NOTIF_ID = 4107

        const val EXTRA_OPEN_TRANSLATION_SETTINGS = "open_qwenmt_settings"
        const val EXTRA_OPEN_LOCAL_MODEL = "open_hymt_model"
        private val isRunning = MutableStateFlow(false)
        val running = isRunning.asStateFlow()

        fun startOverlay(context: Context) {
            val i = Intent(context, GlobalScanOverlayService::class.java).setAction(ACTION_START)
            context.startForegroundService(i)
        }

        fun stopOverlay(context: Context) {
            context.stopService(Intent(context, GlobalScanOverlayService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wm: WindowManager
    private var ballView: View? = null
    private var cardView: LinearLayout? = null
    private var panelView: View? = null
    private var cardControls: OverlayControls? = null
    private var pickerControls: OverlayControls? = null

    private var engineBadgeTv: TextView? = null
    private var statusTv: TextView? = null
    private var resultTv: TextView? = null
    private var originTv: TextView? = null
    private var copyBtn: TextView? = null
    private var keyBtn: TextView? = null
    private var originSectionVisible = false

    private var lastSourceText: String = ""
    private var lastTranslatedText: String = ""
    private var translateJob: kotlinx.coroutines.Job? = null

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun smallBtn(label: String, accent: Boolean = false, onClick: (View) -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(4f), 0, dp(4f), 0)
            setSingleLine()
            setTextColor(if (accent) Color.WHITE else Glass.ink)
            background = surface(if (accent) Glass.blue else Glass.soft, 8)
            isClickable = true
            setOnClickListener { onClick(it) }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Settings.canDrawOverlays(this) ||
            !ScreenScanAccessibilityService.isEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startInForeground()
            showFloatingBall()
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "全局悬浮扫译", NotificationManager.IMPORTANCE_LOW)
        )
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = android.app.Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("InkIndex 全局扫译运行中")
            .setContentText("切到任意应用，点悬浮球「译」翻译屏幕，长按选择段落")
            .setSmallIcon(applicationInfo.icon)
            .setContentIntent(openPi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun baseLp(w: Int, h: Int, gravity: Int = Gravity.TOP or Gravity.START): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { this.gravity = gravity }

    private fun screenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun ballSize() = dp(getSharedPreferences("scan_window", MODE_PRIVATE)
        .getInt("ball", 50).coerceIn(40, 84).toFloat())

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBall() {
        if (ballView != null) { clampBallToScreen(); return }
        val size = ballSize()
        val ball = TextView(this).apply {
            text = "译"
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = surface(Glass.blue, 48, Glass.soft)
            elevation = dp(6f).toFloat()
            contentDescription = "点按翻译本屏，长按选择段落"
            setOnClickListener { scanScreen(selectBlocks = false) }
            setOnLongClickListener { scanScreen(selectBlocks = true); true }
        }
        val lp = baseLp(size, size).apply {
            val (sw, _) = screenSize()
            x = sw - size - dp(18f)
            y = dp(220f)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longPressed = false
        val longPress = Runnable {
            if (ballView === ball && !moved) longPressed = ball.performLongClick()
        }

        ball.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = lp.x; startY = lp.y
                    moved = false; longPressed = false
                    v.removeCallbacks(longPress)
                    v.postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).roundToInt()
                    val dy = (ev.rawY - downY).roundToInt()
                    if (!moved && (kotlin.math.abs(dx) > dp(7f) || kotlin.math.abs(dy) > dp(7f))) {
                        moved = true
                        v.removeCallbacks(longPress)
                    }
                    if (moved) {
                        val (sw, sh) = screenSize()
                        lp.x = (startX + dx).coerceIn(0, (sw - size).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(0, (sh - size).coerceAtLeast(0))
                        try { wm.updateViewLayout(ball, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    if (ev.actionMasked == MotionEvent.ACTION_UP && !moved && !longPressed) v.performClick()
                    true
                }
                else -> false
            }
        }
        wm.addView(ball, lp)
        ballView = ball
        isRunning.value = true
    }

    private fun ensureResultCard() {
        if (cardView != null) {
            cardView?.visibility = View.VISIBLE
            return
        }
        val (sw, sh) = screenSize()
        val cardWidth = minOf((sw * 0.88f).toInt(), dp(640f))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            frost(16, overlay = true)
            setPadding(dp(12f), 0, dp(12f), dp(10f))
        }

        // 顶部可拖动标题栏
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "全局扫译"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.rgb(15, 23, 42))
            setPadding(0, 0, dp(8f), 0)
        }
        engineBadgeTv = TextView(this).apply {
            text = currentEngineBadge()
            textSize = 11f
            setTextColor(Glass.blue)
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            background = surface(Glass.soft, 8)
            isClickable = true
            setOnClickListener { toggleEngineAndRetranslate() }
        }
        header.addView(titleTv)
        header.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            titleTv.visibility = if (v.width >= dp(370f)) View.VISIBLE else View.GONE
        }
        engineBadgeTv?.apply { setSingleLine(); maxWidth = dp(96f); ellipsize = android.text.TextUtils.TruncateAt.END }
        header.addView(engineBadgeTv)
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val areaBtn = smallBtn("框选") { scanScreen(selectBlocks = false, rectangle = true) }
        val pickerBtn = smallBtn("选块") { scanScreen(selectBlocks = true) }
        val originBtn = smallBtn("原文") { toggleOriginView() }
        val closeBtn = smallBtn("收起") {
            cardView?.visibility = View.GONE
            scanJob?.cancel()
            translateJob?.cancel()
            removePanel()
        }
        for (button in listOf(areaBtn, pickerBtn, originBtn, closeBtn)) {
            header.addView(button, LinearLayout.LayoutParams(dp(43f), dp(34f)).apply { marginStart = dp(4f) })
        }
        header.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val available = (v.width - dp(190f) - if (titleTv.visibility == View.VISIBLE) dp(75f) else 0)
                .coerceIn(dp(66f), dp(112f))
            engineBadgeTv?.let { if (it.maxWidth != available) it.maxWidth = available }
        }
        root.addView(header)

        statusTv = TextView(this).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 12f
            setTextColor(Color.rgb(100, 116, 139))
            setPadding(0, dp(6f), 0, dp(4f))
        }
        root.addView(statusTv)

        originTv = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(100, 116, 139))
            setBackgroundColor(Color.rgb(248, 250, 252))
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            visibility = View.GONE
            setOnClickListener { }
        }

        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
        }
        resultTv = TextView(this).apply {
            text = ""
            textSize = 15.5f
            setLineSpacing(dp(3f).toFloat(), 1.12f)
            setTextColor(Color.rgb(15, 23, 42))
        }
        sv.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(originTv)
            addView(resultTv)
        })
        root.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        copyBtn = smallBtn("复制译文", accent = true) {
            if (lastTranslatedText.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("translation", lastTranslatedText))
                statusTv?.text = "译文已复制到剪贴板"
                (it as? TextView)?.text = "已复制"
                it.postDelayed({ (it as? TextView)?.text = "复制译文" }, 1500)
            }
        }
        val rescanBtn = smallBtn("重扫本屏") { scanScreen(selectBlocks = false) }
        val retransBtn = smallBtn("重翻") { if (lastSourceText.isNotBlank()) runTranslate(lastSourceText) }
        keyBtn = smallBtn("去填 API Key", accent = true) { openKeySettingsInApp() }.apply { visibility = View.GONE }
        bottomRow.addView(copyBtn, LinearLayout.LayoutParams(0, dp(38f), 1.35f))
        bottomRow.addView(retransBtn, LinearLayout.LayoutParams(0, dp(38f), 1f).apply { marginStart = dp(6f) })
        bottomRow.addView(rescanBtn, LinearLayout.LayoutParams(0, dp(38f), 1.35f).apply { marginStart = dp(6f) })
        root.addView(bottomRow)
        root.addView(keyBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36f)).apply { topMargin = dp(6f) })

        val lp = baseLp(cardWidth, minOf(dp(580f), (sh * .58f).toInt()))
        cardControls = OverlayControls(wm, root, lp, "card", ::screenSize).apply { install(bottomRow, header) }
        try {
            wm.addView(root, lp)
            cardView = root
        } catch (e: Exception) {
            cardView = null
        }
    }

    private fun currentEngineBadge(): String =
        if (QwenMtConfig.getEngineMode(this) == TranslationEngineMode.QWEN_MT) {
            QwenMtConfig.engineBadgeLabel(QwenMtConfig.getModel(this))
        } else "混元本地"

    private fun toggleEngineAndRetranslate() {
        val next = if (QwenMtConfig.getEngineMode(this) == TranslationEngineMode.QWEN_MT) TranslationEngineMode.HYMT_LOCAL
        else TranslationEngineMode.QWEN_MT
        QwenMtConfig.setEngineMode(this, next)
        engineBadgeTv?.text = currentEngineBadge()
        statusTv?.text = "已切换为 ${if (next == TranslationEngineMode.QWEN_MT) "Qwen-MT 在线" else "混元本地"}"
        if (lastSourceText.isNotBlank()) runTranslate(lastSourceText)
    }

    private fun toggleOriginView() {
        originSectionVisible = !originSectionVisible
        originTv?.visibility = if (originSectionVisible) View.VISIBLE else View.GONE
    }

    private var scanJob: kotlinx.coroutines.Job? = null

    private fun openBlockPickerWithBlocks(raw: List<ScreenScanCore.ScreenBlock>) {
        val blocks = ScreenScanCore.orderReadingFlow(raw, screenSize().first)
        if (blocks.isEmpty()) {
            ensureResultCard()
            statusTv?.text = "当前屏幕未读取到可选文字块"
            resultTv?.text = "部分自绘界面不开放无障碍文字节点。可以尝试在目标 App 内先上下滑动一下页面再重扫；若是本阅读器的 PDF，可直接用划词翻译。"
            cardView?.visibility = View.VISIBLE
            return
        }

        removePanel()
        val (sw, sh) = screenSize()
        val cardW = minOf((sw * 0.9f).toInt(), dp(560f))
        val cardH = (sh * 0.78f).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            frost(16, overlay = true)
            setPadding(dp(14f), 0, dp(14f), dp(12f))
        }
        box.addView(TextView(this).apply {
            text = "勾选要翻译的段落（已按阅读顺序排列）"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.rgb(15, 23, 42))
            setPadding(0, 0, 0, dp(8f))
        })

        val checks = ArrayList<Pair<CheckBox, ScreenScanCore.ScreenBlock>>()
        val listLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val countTv = TextView(this).apply {
            textSize = 12f; setTextColor(Color.rgb(79, 70, 229))
            text = "已选 ${blocks.size} 块"
        }
        topBar.addView(countTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun updateCount() {
            val c = checks.count { it.first.isChecked }
            countTv.text = "已选 $c / ${checks.size} 块"
        }
        topBar.addView(smallBtn("全选") {
            checks.forEach { it.first.isChecked = true }; updateCount()
        }, LinearLayout.LayoutParams(dp(60f), dp(30f)).apply { marginEnd = dp(6f) })
        topBar.addView(smallBtn("反选") {
            checks.forEach { it.first.isChecked = !it.first.isChecked }; updateCount()
        }, LinearLayout.LayoutParams(dp(60f), dp(30f)))
        box.addView(topBar)

        blocks.forEach { b ->
            val cb = CheckBox(this).apply {
                isChecked = true
                text = b.text.take(220)
                textSize = 13f
                setTextColor(Color.rgb(30, 41, 59))
                setOnCheckedChangeListener { _, _ -> updateCount() }
            }
            listLayout.addView(cb)
            checks.add(cb to b)
        }
        val sv = ScrollView(this).apply { addView(listLayout) }
        box.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(8f); bottomMargin = dp(8f)
        })

        val bottomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottomRow.addView(smallBtn("取消") {
            removePanel()
            cardView?.visibility = View.GONE
        }, LinearLayout.LayoutParams(0, dp(40f), 1f).apply { marginEnd = dp(8f) })
        bottomRow.addView(smallBtn("翻译选中", accent = true) {
            val selected = checks.filter { it.first.isChecked }.map { it.second }
            removePanel()
            val text = ScreenScanCore.joinSelection(selected)
            ensureResultCard()
            cardView?.visibility = View.VISIBLE
            if (text.isBlank()) {
                statusTv?.text = "未选择文字"
                resultTv?.text = "请先勾选至少一个段落再点翻译。"
            } else {
                runTranslate(text)
            }
        }, LinearLayout.LayoutParams(0, dp(40f), 1f))
        box.addView(bottomRow)

        val lp = baseLp(cardW, cardH)
        pickerControls = OverlayControls(wm, box, lp, "picker", ::screenSize).apply { install(bottomRow) }
        try {
            wm.addView(box, lp)
            panelView = box
            cardView?.visibility = View.GONE
        } catch (_: Exception) {
            panelView = null
            statusTv?.text = "无法显示段落选择，请检查悬浮窗权限。"
        }
    }

    private fun removePanel() {
        panelView?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        panelView = null
        pickerControls = null
    }

    private fun ensureAccessibilityReady(): Boolean {
        if (!ScreenScanAccessibilityService.isEnabled(this)) {
            ensureResultCard()
            cardView?.visibility = View.VISIBLE
            statusTv?.text = "需要开启无障碍权限才能读取屏幕文字"
            resultTv?.text = "请在系统无障碍设置中开启「全局扫译（InkIndex）」，然后回来再点悬浮球。"
            keyBtn?.text = "去开无障碍"
            keyBtn?.setOnClickListener { openAccessibilitySettings() }
            keyBtn?.visibility = View.VISIBLE
            return false
        }
        return true
    }


    private val recognizer = lazy { LocalScreenOcr(applicationContext) }
    private val ocr get() = recognizer.value
    private var areaPicker: AreaScanOverlay? = null
    private var areaWindow: WindowManager? = null

    private fun scanScreen(selectBlocks: Boolean, rectangle: Boolean = false) {
        scanJob?.cancel()
        translateJob?.cancel()
        removePanel()
        removeAreaPicker()
        ensureResultCard()
        if (cardView == null) return
        clampBallToScreen()
        lastSourceText = ""
        lastTranslatedText = ""
        originTv?.text = ""
        resultTv?.text = ""
        engineBadgeTv?.text = currentEngineBadge()
        keyBtn?.visibility = View.GONE
        keyBtn?.text = "去填 API Key"
        if (!ensureAccessibilityReady()) return
        val service = ScreenScanAccessibilityService.instance
        if (service == null) {
            statusTv?.text = "无障碍服务正在连接，请稍后重试"
            return
        }
        statusTv?.text = "正在读取当前窗口…"
        scanJob = serviceScope.launch {
            try {
                val page = service.readPage()
                val target = page.target
                when {
                    page.message != null -> statusTv?.text = page.message
                    target == null -> statusTv?.text = "未找到可读取的窗口"
                    rectangle || page.blocks.isEmpty() -> openAreaPicker(target)
                    selectBlocks -> openBlockPickerWithBlocks(page.blocks)
                    else -> runTranslate(ScreenScanCore.mergeToTranslationText(page.blocks, screenSize().first))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                statusTv?.text = "无法读取当前窗口，请切回文档后重试"
            }
        }
    }

    private fun openAreaPicker(target: ScanTarget) {
        if (Build.VERSION.SDK_INT < 30) {
            statusTv?.text = "此页未提供文字，框选 OCR 需要 Android 11 或更高版本"
            return
        }
        if (!getSharedPreferences("scan_window", MODE_PRIVATE).getBoolean("ocr", true)) {
            statusTv?.text = "此页未提供文字，请在全局扫译设置中开启框选 OCR"
            return
        }
        // A full-screen TYPE_APPLICATION_OVERLAY removes the document from the accessibility
        // window list. Use the bound service's overlay token so the original remains inspectable.
        val reader = ScreenScanAccessibilityService.instance ?: run {
            statusTv?.text = "无障碍服务未连接，请重试"
            return
        }
        val manager = reader.getSystemService(WINDOW_SERVICE) as WindowManager
        val overlay = AreaScanOverlay(reader, target, ::recognizeArea, { text ->
            removeAreaPicker()
            ensureResultCard()
            runTranslate(text)
        }, {
            scanJob?.cancel()
            removeAreaPicker()
        })
        val lp = baseLp(-1, -1, Gravity.TOP or Gravity.LEFT).apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        try {
            manager.addView(overlay, lp)
            areaWindow = manager
            areaPicker = overlay
            cardView?.visibility = View.GONE
            ballView?.visibility = View.INVISIBLE
            serviceScope.launch(Dispatchers.Default) { runCatching { ocr.prepare() } }
        } catch (_: RuntimeException) {
            statusTv?.text = "无法显示框选工具，请检查悬浮窗权限"
        }
    }

    private fun removeAreaPicker() {
        areaPicker?.let { runCatching { areaWindow?.removeView(it) } }
        areaPicker = null
        areaWindow = null
        ballView?.visibility = View.VISIBLE
    }

    private fun recognizeArea(area: ScanArea) {
        val overlay = areaPicker ?: return
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            try {
                val reader = ScreenScanAccessibilityService.instance ?: error("请检查无障碍服务")
                // The application may have changed while the stylus was moving. Never capture another window.
                val current = reader.readPage(area)
                val target = checkNotNull(current.target) { current.message ?: "窗口已切换，请重新扫译" }
                check(target == overlay.target) { "窗口已变化，请退出后重新扫译" }
                val direct = current.blocks.filter { area.covers(it) || area.overlapsText(it) }
                if (direct.isNotEmpty()) {
                    overlay.showWords(ScreenScanCore.orderReadingFlow(direct, screenSize().first), "文字层")
                    return@launch
                }
                // Give the display compositor time to remove the selection outline on display capture.
                if (Build.VERSION.SDK_INT < 34 || target.windowId < 0) {
                    repeat(2) { kotlinx.coroutines.android.awaitFrame() }
                }
                val start = android.os.SystemClock.elapsedRealtime()
                val bitmap = AreaCapture.capture(reader, target, area)
                val captureMs = android.os.SystemClock.elapsedRealtime() - start
                try {
                    overlay.progress()
                    val result = withContext(Dispatchers.Default) { ocr.recognize(bitmap, area) }
                    if (areaPicker !== overlay) return@launch
                    overlay.showWords(result.words, "截图 $captureMs ms  ·  识别 ${result.ms} ms")
                } finally {
                    bitmap.recycle()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (areaPicker === overlay) {
                    val detail = e.message?.takeIf { s -> s.length < 80 && s.any { it in '一'..'龥' } }
                    overlay.reset(detail ?: "无法识别选区，请检查截图权限或重新框选")
                }
            }
        }
    }

    private fun clampBallToScreen() {
        val b = ballView ?: return
        val lp = b.layoutParams as? WindowManager.LayoutParams ?: return
        val (sw, sh) = screenSize()
        val bw = ballSize()
        val bh = bw
        lp.width = bw
        lp.height = bh
        lp.x = lp.x.coerceIn(0, (sw - bw).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (sh - bh).coerceAtLeast(0))
        try { wm.updateViewLayout(b, lp) } catch (_: Exception) {}
    }

    private fun runTranslate(text: String) {
        lastSourceText = text
        originTv?.text = text
        translateJob?.cancel()
        keyBtn?.visibility = View.GONE
        keyBtn?.text = "去填 API Key"
        keyBtn?.setOnClickListener { openKeySettingsInApp() }
        resultTv?.text = ""
        lastTranslatedText = ""
        val engLabel = currentEngineBadge()
        engineBadgeTv?.text = engLabel
        statusTv?.text = "正在使用 $engLabel 翻译…"

        translateJob = serviceScope.launch {
            try {
                val (engineLabel, out) = TranslationManager.translateSmart(
                    applicationContext,
                    text,
                    hint = QwenMtContextStore.PageContextHint(),
                    cacheResult = false,
                    onStatus = { msg -> launch { statusTv?.text = msg } },
                    onPartial = { partial ->
                        launch {
                            lastTranslatedText = partial
                            resultTv?.text = partial
                        }
                    }
                )
                if (!isActive) return@launch
                lastTranslatedText = out
                engineBadgeTv?.text = engineLabel
                resultTv?.text = out
                statusTv?.text = "翻译完成 · 点顶部引擎标签可切换重译"
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // 正常抢占取消
            } catch (t: Throwable) {
                if (isActive) {
                    if (t is QwenMtMissingKeyException) {
                        statusTv?.text = "Qwen-MT 尚未配置 API Key"
                        resultTv?.text = "点「去填 API Key」配置百炼密钥，或点顶部引擎标签切回混元本地翻译。"
                        keyBtn?.text = "去填 API Key"
                        keyBtn?.setOnClickListener { openKeySettingsInApp() }
                        keyBtn?.visibility = View.VISIBLE
                    } else if (t is HyMtModelNotFoundException || t is HyMtIncompatibleModelException) {
                        statusTv?.text = "混元本地模型尚未就绪"
                        resultTv?.text = HyMtLocalEngine.friendlyError(t)
                        keyBtn?.text = "下载或导入混元模型"
                        keyBtn?.setOnClickListener { openKeySettingsInApp(EXTRA_OPEN_LOCAL_MODEL) }
                        keyBtn?.visibility = View.VISIBLE
                    } else {
                        statusTv?.text = "翻译失败"
                        resultTv?.text = t.message ?: "未知错误，请检查网络或本地模型状态后重试。"
                    }
                }
            }
        }
    }

    private fun openKeySettingsInApp(shortcut: String = EXTRA_OPEN_TRANSLATION_SETTINGS) {
        try {
            val i = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(shortcut, true)
            }
            startActivity(i)
            cardView?.visibility = View.GONE
        } catch (_: Exception) {
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (areaPicker != null) {
            scanJob?.cancel()
            removeAreaPicker()
        }
        clampBallToScreen()
        cardControls?.reflow()
        pickerControls?.reflow()
    }

    override fun onDestroy() {
        scanJob?.cancel()
        translateJob?.cancel()
        serviceScope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion {
            if (recognizer.isInitialized()) ocr.close()
        }
        serviceScope.cancel()
        removeAreaPicker()
        removePanel()
        cardView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        cardView = null
        cardControls = null
        ballView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        ballView = null
        isRunning.value = false
        super.onDestroy()
    }
}
