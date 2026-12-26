package com.guzifeng.oppowrite.scan

import android.annotation.SuppressLint
import android.app.AlertDialog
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
import android.graphics.drawable.GradientDrawable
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
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtMissingKeyException
import com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

        @Volatile
        var runningInstance: GlobalScanOverlayService? = null
            private set

        fun isRunning(context: Context): Boolean = runningInstance != null

        fun startOverlay(context: Context) {
            val i = Intent(context, GlobalScanOverlayService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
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
    private var lastDetectedBlocks: List<ScreenScanCore.ScreenBlock> = emptyList()

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun roundBg(color: Int, radiusDp: Float, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1f), strokeColor)
        }

    private fun smallBtn(label: String, accent: Boolean = false, onClick: (View) -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10f), 0, dp(10f), 0)
            setTextColor(if (accent) Color.WHITE else Color.rgb(51, 65, 85))
            background = roundBg(
                if (accent) Color.rgb(79, 70, 229) else Color.rgb(241, 245, 249),
                8f
            )
            isClickable = true
            setOnClickListener { onClick(it) }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startInForeground()
        showFloatingBall()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (ballView == null) showFloatingBall()
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "全局悬浮扫译", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("InkIndex 全局扫译运行中")
                .setContentText("切到任意应用，点悬浮球「译」翻译屏幕，长按选择段落")
                .setSmallIcon(applicationInfo.icon)
                .setContentIntent(openPi)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(this)
                .setContentTitle("InkIndex 全局扫译运行中")
                .setSmallIcon(applicationInfo.icon)
                .setContentIntent(openPi)
                .build()
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun baseLp(w: Int, h: Int, gravity: Int = Gravity.TOP or Gravity.START): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply { this.gravity = gravity }

    private fun screenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBall() {
        if (ballView != null) return
        val size = dp(50f)
        val ball = TextView(this).apply {
            text = "译"
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundBg(Color.rgb(79, 70, 229), 25f, Color.rgb(199, 210, 254))
            elevation = dp(6f).toFloat()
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

        ball.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    startX = lp.x; startY = lp.y
                    moved = false; longPressed = false
                    v.postDelayed({
                        if (!moved && ballView != null) {
                            longPressed = true
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            openBlockPicker()
                        }
                    }, 520)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).roundToInt()
                    val dy = (ev.rawY - downY).roundToInt()
                    if (!moved && (kotlin.math.abs(dx) > dp(7f) || kotlin.math.abs(dy) > dp(7f))) moved = true
                    if (moved) {
                        val (sw, sh) = screenSize()
                        lp.x = (startX + dx).coerceIn(0, sw - size)
                        lp.y = (startY + dy).coerceIn(0, sh - size)
                        try { wm.updateViewLayout(ball, lp) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && !longPressed) {
                        // 点按悬浮球 = 直接抓取全屏文字并翻译
                        scanAndTranslateAll()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        try {
            wm.addView(ball, lp)
            ballView = ball
        } catch (e: Exception) {
            // 权限被撤回或窗口 token 失效时安全停服，避免前台服务直接崩溃
            stopSelf()
        }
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
            background = roundBg(Color.argb(250, 255, 255, 255), 16f, Color.rgb(226, 232, 240))
            elevation = dp(12f).toFloat()
            setPadding(dp(14f), dp(10f), dp(14f), dp(12f))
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
            setTextColor(Color.rgb(79, 70, 229))
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            background = roundBg(Color.rgb(238, 242, 255), 8f)
            isClickable = true
            setOnClickListener { toggleEngineAndRetranslate() }
        }
        header.addView(titleTv)
        header.addView(engineBadgeTv)
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val pickerBtn = smallBtn("选块") { openBlockPicker() }
        val originBtn = smallBtn("原文") { toggleOriginView() }
        val closeBtn = smallBtn("收起") {
            cardView?.visibility = View.GONE
            translateJob?.cancel()
        }
        header.addView(pickerBtn, LinearLayout.LayoutParams(dp(52f), dp(30f)).apply { marginStart = dp(6f) })
        header.addView(originBtn, LinearLayout.LayoutParams(dp(52f), dp(30f)).apply { marginStart = dp(6f) })
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(52f), dp(30f)).apply { marginStart = dp(6f) })

        @SuppressLint("ClickableViewAccessibility")
        var dX = 0f; var dY = 0f; var sX = 0; var sY = 0
        header.setOnTouchListener { _, ev ->
            val lp = cardView?.layoutParams as? WindowManager.LayoutParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dX = ev.rawX; dY = ev.rawY; sX = lp.x; sY = lp.y; true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (sX + (ev.rawX - dX).roundToInt()).coerceIn(-cardWidth + dp(80f), sw - dp(80f))
                    lp.y = (sY + (ev.rawY - dY).roundToInt()).coerceIn(0, sh - dp(60f))
                    try { cardView?.let { wm.updateViewLayout(it, lp) } } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }
        root.addView(header)

        statusTv = TextView(this).apply {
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
        root.addView(originTv)

        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
        }
        resultTv = TextView(this).apply {
            text = ""
            textSize = 15.5f
            setLineSpacing(dp(3f).toFloat(), 1.12f)
            setTextColor(Color.rgb(15, 23, 42))
        }
        sv.addView(resultTv)
        val maxCardBodyH = (sh * 0.36f).toInt()
        root.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxCardBodyH))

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
        val rescanBtn = smallBtn("重扫本屏") { scanAndTranslateAll() }
        val retransBtn = smallBtn("重翻") { if (lastSourceText.isNotBlank()) runTranslate(lastSourceText) }
        keyBtn = smallBtn("去填 API Key", accent = true) { openKeySettingsInApp() }.apply { visibility = View.GONE }
        bottomRow.addView(copyBtn, LinearLayout.LayoutParams(dp(92f), dp(36f)))
        bottomRow.addView(retransBtn, LinearLayout.LayoutParams(dp(64f), dp(36f)).apply { marginStart = dp(8f) })
        bottomRow.addView(rescanBtn, LinearLayout.LayoutParams(dp(86f), dp(36f)).apply { marginStart = dp(8f) })
        bottomRow.addView(keyBtn, LinearLayout.LayoutParams(dp(120f), dp(36f)).apply { marginStart = dp(8f) })
        root.addView(bottomRow)

        val lp = baseLp(cardWidth, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            x = 0
            y = (sh * 0.46f).toInt()
        }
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

    private fun openBlockPicker() {
        ensureResultCard()
        cardView?.visibility = View.VISIBLE
        if (!ensureAccessibilityReady()) return
        statusTv?.text = "正在后台解析屏幕文字块…"
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            val raw = withContext(Dispatchers.IO) { fetchScreenBlocks() }
            if (scanJob?.isCancelled == true) return@launch
            openBlockPickerWithBlocks(raw)
        }
    }

    private fun openBlockPickerWithBlocks(raw: List<ScreenScanCore.ScreenBlock>) {
        val blocks = ScreenScanCore.orderReadingFlow(raw, screenSize().first)
        lastDetectedBlocks = blocks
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
            background = roundBg(Color.rgb(255, 255, 255), 16f, Color.rgb(226, 232, 240))
            elevation = dp(14f).toFloat()
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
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
        bottomRow.addView(smallBtn("取消") { removePanel() }, LinearLayout.LayoutParams(0, dp(40f), 1f).apply { marginEnd = dp(8f) })
        bottomRow.addView(smallBtn("翻译选中", accent = true) {
            val selected = checks.filter { it.first.isChecked }.map { it.second }
            removePanel()
            val text = ScreenScanCore.mergeToTranslationText(selected, sw)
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

        val lp = baseLp(cardW, cardH, Gravity.CENTER).apply { x = 0; y = 0 }
        try {
            wm.addView(box, lp)
            panelView = box
        } catch (_: Exception) {
            panelView = null
        }
    }

    private fun removePanel() {
        panelView?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        panelView = null
    }

    private fun ensureAccessibilityReady(): Boolean {
        if (!ScreenScanAccessibilityService.isEnabled(this)) {
            ensureResultCard()
            cardView?.visibility = View.VISIBLE
            statusTv?.text = "需要开启无障碍权限才能读取屏幕文字"
            resultTv?.text = "点击下方按钮跳到系统无障碍设置，找到「简页」或「墨迹论文 InkIndex」并开启，然后回来再点悬浮球。"
            keyBtn?.text = "去开无障碍"
            keyBtn?.setOnClickListener { openAccessibilitySettings() }
            keyBtn?.visibility = View.VISIBLE
            return false
        }
        return true
    }

    private fun fetchScreenBlocks(): List<ScreenScanCore.ScreenBlock> {
        val svc = ScreenScanAccessibilityService.instance
            ?: return emptyList()
        val sh = screenSize().second
        val sbHeight = if (Build.VERSION.SDK_INT >= 23) {
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) resources.getDimensionPixelSize(id) else 0
        } else 0
        return svc.collectScreenBlocks(sbHeight).filter { it.top < sh }
    }

    private fun scanAndTranslateAll() {
        removePanel()
        ensureResultCard()
        clampBallToScreen()
        cardView?.visibility = View.VISIBLE
        keyBtn?.visibility = View.GONE
        keyBtn?.text = "去填 API Key"

        if (!ensureAccessibilityReady()) return
        statusTv?.text = "正在后台读取当前屏幕文字…"
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            val blocks = withContext(Dispatchers.IO) { fetchScreenBlocks() }
            if (scanJob?.isCancelled == true) return@launch
            val (sw, _) = screenSize()
            val merged = ScreenScanCore.mergeToTranslationText(blocks, sw)
            if (merged.isBlank()) {
                statusTv?.text = "未读取到可翻译的屏幕文字（无障碍节点为空）"
                resultTv?.text = "当前应用可能没有向无障碍开放文字（例如自绘 PDF 画布）。\n· 可在该 App 内先上下滑动一下再点悬浮球重试；\n· 在本阅读器内阅读 PDF 时，直接用划词翻译识别最准。"
                return@launch
            }
            lastSourceText = merged
            originTv?.text = merged
            statusTv?.text = "已识别 ${blocks.size} 个文本块，共 ${merged.length} 字，开始翻译…"
            runTranslate(merged)
        }
    }

    private fun clampBallToScreen() {
        val b = ballView ?: return
        val lp = b.layoutParams as? WindowManager.LayoutParams ?: return
        val (sw, sh) = screenSize()
        val bw = lp.width.coerceAtLeast(dp(48f))
        val bh = lp.height.coerceAtLeast(dp(48f))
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
                    onStatus = { msg -> runOnUiThreadSafe { statusTv?.text = msg } },
                    onPartial = { partial ->
                        lastTranslatedText = partial
                        runOnUiThreadSafe { resultTv?.text = partial }
                    }
                )
                lastTranslatedText = out
                runOnUiThreadSafe {
                    engineBadgeTv?.text = engineLabel
                    resultTv?.text = out
                    statusTv?.text = "翻译完成 · 点顶部引擎标签可切换重译"
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // 正常抢占取消
            } catch (t: Throwable) {
                runOnUiThreadSafe {
                    if (t is QwenMtMissingKeyException) {
                        statusTv?.text = "Qwen-MT 尚未配置 API Key"
                        resultTv?.text = "点击右下角「去填 API Key」，填入百炼 sk- 密钥即可在线翻译；也可以点顶部引擎标签一键切回混元本地离线翻译。"
                        keyBtn?.text = "去填 API Key"
                        keyBtn?.setOnClickListener { openKeySettingsInApp() }
                        keyBtn?.visibility = View.VISIBLE
                    } else {
                        statusTv?.text = "翻译失败"
                        resultTv?.text = t.message ?: "未知错误，请检查网络或本地模型状态后重试。"
                    }
                }
            }
        }
    }

    private fun runOnUiThreadSafe(block: () -> Unit) {
        try {
            android.os.Handler(mainLooper).post { if (cardView != null) block() }
        } catch (_: Exception) {
        }
    }

    private fun openKeySettingsInApp() {
        try {
            val i = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("open_qwenmt_settings", true)
            }
            startActivity(i)
        } catch (_: Exception) {
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        scanJob?.cancel()
        translateJob?.cancel()
        serviceScope.cancel()
        removePanel()
        cardView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        cardView = null
        ballView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        ballView = null
        if (runningInstance === this) runningInstance = null
        super.onDestroy()
    }
}
