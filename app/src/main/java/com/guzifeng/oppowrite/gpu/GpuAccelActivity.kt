package com.guzifeng.oppowrite.gpu

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 硬件加速与驱动中心（参考 Oronix「图形与驱动」交互理念独立实现）：
 *  - 自动识别 SoC 与 Adreno GPU（OPPO Pad 5 Pro：Adreno 840 → A8xx）
 *  - 内置 A8xx / Banners-AIO / Standard 核心驱动，离线点一下即安装
 *  - 在线商店拉取最新构建与历史版本，点击下载并强制 SHA-256 校验
 *  - 支持多版本并存、一键启用切换、独立子进程安全自检与熔断隔离
 *  - 提供阅读器自身 GPU 加速开关（笔迹/荧光硬件层、144Hz 高刷、相邻页预渲染）
 */
class GpuAccelActivity : Activity() {

    private lateinit var uiScope: CoroutineScope
    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    private val COLOR_PRIMARY = Color.rgb(79, 70, 229)
    private val COLOR_INK = Color.rgb(15, 23, 42)
    private val COLOR_MUTED = Color.rgb(100, 116, 139)
    private val COLOR_BG = Color.rgb(241, 245, 249)
    private val COLOR_BORDER = Color.rgb(226, 232, 240)
    private val COLOR_GREEN = Color.rgb(5, 150, 105)
    private val COLOR_ORANGE = Color.rgb(217, 119, 6)
    private val COLOR_RED = Color.rgb(220, 38, 38)

    private lateinit var deviceCardColumn: LinearLayout
    private lateinit var switchCardColumn: LinearLayout
    private lateinit var bundledListColumn: LinearLayout
    private lateinit var onlineListColumn: LinearLayout
    private lateinit var releaseChipsRow: LinearLayout
    private lateinit var onlineStatusText: TextView
    private lateinit var recommendTopButton: Button
    private lateinit var statusBanner: TextView
    private var busyFlow: Boolean = false
    private var resultDialog: AlertDialog? = null

    private var profile: GpuDeviceProfile? = null
    private var onlineCatalog: DriverCatalogLogic.OnlineCatalog? = null
    private var selectedOnlineTag: String = ""
    private var catalogLoading: Boolean = false

    private val installingKeys = mutableSetOf<String>()
    private val probingKeys = mutableSetOf<String>()
    private val cardProgressBars = HashMap<String, ProgressBar>()
    private val cardProgressTexts = HashMap<String, TextView>()

    companion object {
        private const val REQ_PICK_DRIVER = 7101
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val handler = CoroutineExceptionHandler { _, throwable ->
            runOnUiThread {
                busyFlow = false
                recommendTopButton.isEnabled = true
                recommendTopButton.text = "一键安装并加速"
                setBanner("操作出现异常已终止：${throwable.message ?: throwable.javaClass.simpleName}", false)
                showResultDialog(false, "操作未完成", listOf("发生异常：${throwable.message ?: "未知异常"}", "阅读器主进程未受影响，当前仍使用系统原厂图形驱动。"))
            }
        }
        uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main + handler)
        window.statusBarColor = COLOR_PRIMARY
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
        }
        setContentView(root)

        // 顶部栏
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(10f), dp(8f), dp(12f), dp(8f))
        }
        root.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56f)))
        root.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)))

        topBar.addView(makeBtn("‹ 返回", primary = false) { finish() })
        topBar.addView(TextView(this).apply {
            text = "⚡ 硬件加速与驱动"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(COLOR_INK)
            setPadding(dp(12f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        recommendTopButton = makeBtn("一键安装并加速", primary = true) { runOneTapRecommend() }
        topBar.addView(recommendTopButton)

        statusBanner = TextView(this).apply {
            text = "就绪：可直接离线安装内置驱动，或点右上角一键安装并自检加速效果"
            textSize = 13f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(COLOR_INK)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = rounded(Color.rgb(224, 231, 255), 0f)
        }
        root.addView(statusBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(28f))
        }
        scroll.addView(content)

        // 卡片 1：本机状态
        deviceCardColumn = cardColumn()
        content.addView(deviceCardColumn, cardLp())

        // 卡片 2：阅读器加速开关
        switchCardColumn = cardColumn()
        content.addView(switchCardColumn, cardLp())

        // 卡片 3：内置离线驱动包
        val bundledCard = cardColumn()
        bundledCard.addView(sectionTitle("内置离线驱动（点一下安装）"))
        bundledCard.addView(subText("无需联网即可安装，自动校验完整性并做硬件自检。"))
        bundledListColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bundledCard.addView(bundledListColumn)
        content.addView(bundledCard, cardLp())

        // 卡片 4：在线驱动商店 + 本地导入
        val onlineCard = cardColumn()
        val onlineHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        onlineHeader.addView(TextView(this).apply {
            text = "在线驱动商店（最新构建 / 历史版本）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(COLOR_INK)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        onlineHeader.addView(makeBtn("刷新列表", primary = false) { loadOnlineCatalog(force = true) })
        onlineCard.addView(onlineHeader)
        onlineCard.addView(subText("在线下载 Mesa Turnip 公开构建驱动，下载后自动校验完整性。"))

        val importRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, dp(6f)) }
        importRow.addView(makeBtn("📁 本地导入驱动包 (.zip / .so)", primary = false) { pickLocalDriverFile() })
        onlineCard.addView(importRow)

        onlineStatusText = TextView(this).apply {
            text = "在线列表尚未加载（上方内置包无需联网可直接安装）。点击「刷新列表」获取今日最新构建。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(4f), 0, dp(6f))
        }
        onlineCard.addView(onlineStatusText)

        val chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        releaseChipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chipsScroll.addView(releaseChipsRow)
        onlineCard.addView(chipsScroll)

        onlineListColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        onlineCard.addView(onlineListColumn)
        content.addView(onlineCard, cardLp())

        // 卡片 5：极简说明入口（原理详情点开才看，主界面干净）
        val noteCard = cardColumn()
        noteCard.addView(TextView(this).apply {
            text = "驱动与加速原理说明 ›"
            textSize = 13f
            setTextColor(COLOR_PRIMARY)
            setPadding(0, dp(2f), 0, dp(2f))
            setOnClickListener {
                AlertDialog.Builder(this@GpuAccelActivity)
                    .setTitle("驱动与加速说明")
                    .setMessage("1. 阅读器界面、PDF 与笔迹由系统原厂驱动硬件加速，高刷与预渲染开关可降低延迟、加快翻页。\n\n2. 本页安装的 Turnip 为开源 Vulkan 驱动，保存在应用私有目录内，不修改系统分区；启用后生成 ICD 配置供应用内 Vulkan 组件调用。\n\n3. 「自检」在独立子进程中真实加载驱动并初始化 GPU 设备，失败或超时只会隔离该驱动并自动回退原厂，不影响你的论文和阅读。")
                    .setPositiveButton("知道了", null)
                    .show()
            }
        })
        content.addView(noteCard, cardLp())

        profile = GpuDeviceProbe.probe(this)
        renderDeviceCard()
        renderSwitchCard()
        refreshBundledList()
        loadOnlineCatalog(force = false)
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    /* ==================== 视图构件辅助 ==================== */

    private fun cardColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
        background = rounded(Color.WHITE, 12f, COLOR_BORDER, 1f)
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
    }

    private fun cardLp(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(12f)
    }

    private fun rounded(fill: Int, radiusDp: Float, strokeColor: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * density
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    private fun makeBtn(text: String, primary: Boolean, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 13f
        isAllCaps = false
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(if (primary) Color.WHITE else COLOR_PRIMARY)
        background = rounded(if (primary) COLOR_PRIMARY else Color.rgb(238, 242, 255), 8f)
        setPadding(dp(12f), 0, dp(12f), 0)
        minHeight = dp(38f)
        minimumHeight = dp(38f)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)).apply { rightMargin = dp(8f) }
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(COLOR_INK)
        setPadding(0, 0, 0, dp(4f))
    }

    private fun subText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(COLOR_MUTED)
        setPadding(0, 0, 0, dp(8f))
    }

    private fun badge(text: String, bgColor: Int, textColor: Int = Color.WHITE): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(textColor)
        background = rounded(bgColor, 5f)
        setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(5f)
            topMargin = dp(2f)
        }
        layoutParams = lp
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /* ==================== 卡片 1：本机硬件状态 ==================== */

    private fun renderDeviceCard() {
        val p = profile ?: return
        deviceCardColumn.removeAllViews()
        val active = GpuDriverStore.getActiveDriver(this)
        val currentHz = RenderAccelPrefs.currentRefreshRate(this)

        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(TextView(this).apply {
            text = "本机硬件与加速状态"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(COLOR_INK)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (p.recommendedVariant.isNotEmpty()) {
            titleRow.addView(badge("推荐变体：${p.recommendedVariant}", COLOR_ORANGE))
        }
        deviceCardColumn.addView(titleRow)

        deviceCardColumn.addView(subText("设备型号：${p.deviceModel}　SoC：${p.socModel}"))
        deviceCardColumn.addView(subText("GPU 渲染器：${p.gpuRenderer}　（${p.gpuVendor}）"))
        val vkText = if (p.sysVulkanOk) "${p.sysVulkanDeviceName} · Vulkan ${p.sysVulkanApiVersion}" else "系统 Vulkan 探针未返回（可查看 EGL 渲染器）"
        deviceCardColumn.addView(subText("系统原厂 Vulkan 驱动：$vkText"))
        deviceCardColumn.addView(subText("CPU 架构：${p.abis.joinToString()}　内存页：${p.pageSizeBytes / 1024} KB　当前屏幕刷新率：${"%.1f".format(currentHz)} Hz"))
        deviceCardColumn.addView(subText("变体匹配：${p.recommendReason}"))

        val activeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        activeRow.addView(TextView(this).apply {
            text = if (active != null) "当前启用自定义驱动：${active.asset.variant} · ${active.asset.tag}" else "当前自定义 ICD：未启用（阅读器使用系统原厂官方驱动）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (active != null) COLOR_PRIMARY else COLOR_GREEN)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (active != null) {
            activeRow.addView(makeBtn("切回原厂驱动", primary = false) {
                GpuDriverStore.setActiveKey(this, "")
                toast("已切回系统原厂驱动")
                renderDeviceCard()
                refreshAllLists()
            })
        }
        deviceCardColumn.addView(activeRow)
    }

    /* ==================== 卡片 2：阅读器自身加速开关 ==================== */

    private fun renderSwitchCard() {
        switchCardColumn.removeAllViews()
        switchCardColumn.addView(sectionTitle("阅读器 GPU 加速开关（点开关立即生效）"))

        addSwitchRow(
            title = "荧光与笔迹离屏纹理层",
            desc = "纹理缓存加速（超长页面建议关闭防卡顿）",
            initial = RenderAccelPrefs.isOverlayGpuLayerEnabled(this)
        ) { enabled ->
            RenderAccelPrefs.setOverlayGpuLayerEnabled(this, enabled)
            toast(if (enabled) "已开启笔迹与荧光 GPU 硬件层加速" else "已切回普通图层模式")
        }

        addSwitchRow(
            title = "高刷新率跟手",
            desc = "开启屏幕最高刷新率，降低手写延迟",
            initial = RenderAccelPrefs.isHighRefreshEnabled(this)
        ) { enabled ->
            RenderAccelPrefs.setHighRefreshEnabled(this, enabled)
            val hz = RenderAccelPrefs.applyRefreshRate(this)
            toast(if (enabled) "已开启高刷跟手模式，当前刷新率 ${"%.0f".format(hz)} Hz" else "已关闭高刷锁定")
            renderDeviceCard()
        }

        addSwitchRow(
            title = "相邻页预渲染",
            desc = "提前渲染相邻页，翻页秒开",
            initial = RenderAccelPrefs.isPrefetchEnabled(this)
        ) { enabled ->
            RenderAccelPrefs.setPrefetchEnabled(this, enabled)
            toast(if (enabled) "已开启相邻页预渲染" else "已关闭预取，仅渲染当前页")
        }
    }

    private fun addSwitchRow(title: String, desc: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f), 0, dp(6f))
        }
        val tvCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvCol.addView(TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(COLOR_INK)
            setTypeface(Typeface.DEFAULT_BOLD)
        })
        tvCol.addView(TextView(this).apply {
            text = desc
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(COLOR_MUTED)
        })
        row.addView(tvCol)
        val sw = Switch(this).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(sw)
        switchCardColumn.addView(row)
    }

    /* ==================== 卡片 3 & 4：驱动卡片列表 ==================== */

    private fun refreshAllLists() {
        renderDeviceCard()
        refreshBundledList()
        refreshOnlineList()
    }

    private fun refreshBundledList() {
        val p = profile ?: GpuDeviceProbe.probe(this)
        val bundled = DriverCatalogLogic.orderAssetsByRecommendation(
            GpuDriverStore.listBundledAssets(this), p.recommendedVariant, onlineCatalog?.variants ?: emptyMap()
        )
        bundledListColumn.removeAllViews()
        cardProgressBars.clear()
        cardProgressTexts.clear()
        for (asset in bundled) {
            bundledListColumn.addView(buildAssetCard(asset, p))
        }
    }

    private fun refreshOnlineList() {
        val cat = onlineCatalog ?: return
        val p = profile ?: GpuDeviceProbe.probe(this)
        releaseChipsRow.removeAllViews()
        for (rel in cat.releases) {
            val selected = rel.tag == selectedOnlineTag
            val btn = makeBtn(rel.tag + (if (rel == cat.releases.first()) " (最新)" else ""), primary = selected) {
                selectedOnlineTag = rel.tag
                refreshOnlineList()
            }
            btn.textSize = 11.5f
            releaseChipsRow.addView(btn)
        }
        onlineListColumn.removeAllViews()
        val assets = cat.assetsForRelease(selectedOnlineTag).let {
            DriverCatalogLogic.orderAssetsByRecommendation(it, p.recommendedVariant, cat.variants)
        }
        for (a in assets) {
            onlineListColumn.addView(buildAssetCard(a, p))
        }
    }

    private fun buildAssetCard(asset: DriverAsset, p: GpuDeviceProfile): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(248, 250, 252), 9f, COLOR_BORDER, 1f)
            setPadding(dp(11f), dp(9f), dp(11f), dp(9f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) }
        }

        val installedList = GpuDriverStore.listInstalled(this).filter { it.key == asset.key }
        val installed = installedList.firstOrNull()
        val isActive = installed != null && GpuDriverStore.getActiveKey(this) == installed.key
        val isRec = asset.variant.isNotEmpty() && asset.variant == p.recommendedVariant
        val blocked = installed != null && GpuDriverStore.isBlockedSha(this, installed.realSha256)

        // 标题 + 徽章行
        val badgesCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(TextView(this).apply {
            text = asset.variant
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(COLOR_INK)
        })
        badgesCol.addView(titleRow)

        val badgesFlow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (isRec) badgesFlow.addView(badge("★ 你的设备专属推荐", COLOR_ORANGE))
        if (asset.isBundled) badgesFlow.addView(badge("内置离线包", Color.rgb(71, 85, 105)))
        if (installed != null) badgesFlow.addView(badge("已安装", COLOR_GREEN))
        if (isActive) badgesFlow.addView(badge("当前已启用", COLOR_PRIMARY))
        if (installed?.probeVerified == true) badgesFlow.addView(badge("✓ 已通过硬件自检", COLOR_GREEN))
        if (blocked) badgesFlow.addView(badge("已熔断隔离", COLOR_RED))
        titleRow.addView(badgesFlow)
        box.addView(badgesCol)

        val infoParts = ArrayList<String>()
        infoParts.add("版本 ${asset.tag}")
        infoParts.add(DriverCatalogLogic.formatSize(asset.size))
        if (installed != null) infoParts.add("本地 SHA-256: ${installed.realSha256.take(12)}…") else if (asset.sha256.isNotEmpty()) infoParts.add("SHA-256: ${asset.sha256.take(12)}…")
        box.addView(subText(infoParts.joinToString("  ·  ")))
        if (asset.description.isNotBlank()) box.addView(subText(asset.description))

        // 已安装探针摘要或自检失败原因
        if (installed != null && installed.probeSummary.isNotBlank()) {
            box.addView(TextView(this).apply {
                text = installed.probeSummary
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(if (installed.probeVerified) COLOR_GREEN else COLOR_MUTED)
                setPadding(0, 0, 0, dp(6f))
            })
        }

        // 进度条
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        val progressText = TextView(this).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(COLOR_PRIMARY)
            visibility = View.GONE
            setPadding(0, dp(2f), 0, dp(4f))
        }
        // 卡片重建时若正在安装，保留进度展示
        if (asset.key in installingKeys) {
            progressBar.visibility = View.VISIBLE
            progressBar.progress = 20
            progressText.visibility = View.VISIBLE
            progressText.text = "正在安装处理中，请稍候…"
        }
        cardProgressBars[asset.key] = progressBar
        cardProgressTexts[asset.key] = progressText

        // 按钮行（可横向滚动防窄屏挤压）
        val btnScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnScroll.addView(btnRow)

        val busy = asset.key in installingKeys || asset.key in probingKeys

        if (installed == null) {
            btnRow.addView(makeBtn(if (asset.isBundled) "安装（离线秒装）" else "下载并安装", primary = true) {
                if (!busy) startInstallAsset(asset)
            }.apply { isEnabled = !busy })
        } else {
            btnRow.addView(makeBtn(if (isActive) "✓ 当前已启用" else "启用", primary = !isActive) {
                if (!busy) enableDriver(installed)
            }.apply { isEnabled = !busy })

            btnRow.addView(makeBtn(if (probingKeys.contains(installed.key)) "自检中…" else "自检驱动", primary = false) {
                if (!busy) runProbeFor(installed)
            }.apply { isEnabled = !busy })

            if (blocked) {
                btnRow.addView(makeBtn("重置保护", primary = false) {
                    GpuDriverStore.resetBreakerForSha(this, installed.realSha256)
                    toast("已解除该驱动的熔断标记，可重新自检")
                    refreshAllLists()
                })
            }
            btnRow.addView(makeBtn("卸载", primary = false) {
                confirmDeleteDriver(installed)
            }.apply { isEnabled = !busy })
        }

        box.addView(progressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4f)))
        box.addView(progressText)
        box.addView(btnScroll)
        return box
    }

    /* ==================== 安装 / 启用 / 卸载 / 自检 动作 ==================== */

    private fun setBanner(text: String, success: Boolean?) {
        if (!::statusBanner.isInitialized) return
        statusBanner.text = text
        when (success) {
            null -> { // 进行中：靛蓝底
                statusBanner.background = rounded(Color.rgb(224, 231, 255), 0f)
                statusBanner.setTextColor(Color.rgb(49, 46, 129))
            }
            true -> { // 成功：绿色底
                statusBanner.background = rounded(Color.rgb(209, 250, 229), 0f)
                statusBanner.setTextColor(Color.rgb(6, 95, 70))
            }
            false -> { // 失败：红色底
                statusBanner.background = rounded(Color.rgb(254, 226, 226), 0f)
                statusBanner.setTextColor(Color.rgb(153, 27, 27))
            }
        }
    }

    private fun showResultDialog(success: Boolean, title: String, lines: List<String>, negativeText: String? = null, onNegative: (() -> Unit)? = null) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            runCatching { resultDialog?.dismiss() }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22f), dp(8f), dp(22f), dp(4f))
            }
            val statusTv = TextView(this).apply {
                text = if (success) "✓ 成功" else "✕ 未完成 / 未通过"
                textSize = 15f
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(if (success) COLOR_GREEN else COLOR_RED)
                setPadding(0, 0, 0, dp(10f))
            }
            container.addView(statusTv)
            for (line in lines) {
                container.addView(TextView(this).apply {
                    text = line
                    textSize = 13.5f
                    setTextColor(COLOR_INK)
                    setLineSpacing(0f, 1.25f)
                    setPadding(0, dp(3f), 0, dp(3f))
                })
            }
            val builder = AlertDialog.Builder(this)
                .setTitle(title)
                .setView(container)
                .setPositiveButton("知道了", null)
            if (negativeText != null) {
                builder.setNegativeButton(negativeText) { _, _ -> onNegative?.invoke() }
            }
            resultDialog = builder.show()
        }
    }

    /** 把底层异常翻译为清晰中文提示，绝不直接展示 stack size 等晦涩系统报错串。 */
    private fun friendlyDriverError(t: Throwable): String {
        if (t is StackOverflowError) return "安装组件内部异常（调用栈溢出），请升级到 v1.2.1 及以上版本。"
        if (t is OutOfMemoryError) return "可用内存不足导致安装中断，请清理后台应用后重试。"
        val raw = t.message.orEmpty()
        return when {
            raw.contains("stack size", ignoreCase = true) -> "安装线程栈异常，请重启应用后重试。"
            raw.contains("Unable to resolve host", ignoreCase = true) || raw.contains("UnknownHostException", ignoreCase = true) ->
                "网络域名解析失败（当前网络无法连接下载服务器），请切换网络后重试。"
            raw.contains("timeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
                "网络连接超时，请检查网络后重试，或直接安装上方内置离线包。"
            raw.isNotBlank() -> raw
            else -> t.javaClass.simpleName
        }
    }

    private fun startInstallAsset(asset: DriverAsset, autoEnableAfterInstall: Boolean = true, fromOneTap: Boolean = false, preAcceleratedHz: Float? = null) {
        if (!installingKeys.add(asset.key)) {
            showResultDialog(false, "正在安装中", listOf("驱动 ${asset.variant} 正在安装或自检，请勿重复点击，稍等片刻即可看到结果弹窗。"))
            return
        }
        busyFlow = true
        recommendTopButton.isEnabled = false
        recommendTopButton.text = "正在配置…"
        setBanner(if (asset.isBundled) "正在安装 ${asset.variant}（内置离线包）…" else "正在下载安装 ${asset.variant}（${asset.tag}）…", null)
        refreshAllLists()
        uiScope.launch {
            var installedItem: InstalledDriver? = null
            var installError: String? = null
            try {
                val item = GpuDriverStore.installOnlineWithProgress(this@GpuAccelActivity, asset, object : GpuDriverStore.ProgressListener {
                    override suspend fun onStage(stage: String, percent: Int) {
                        withContext(Dispatchers.Main) {
                            updateProgressUi(asset.key, stage, percent)
                            setBanner("${asset.variant}：$stage（$percent%）", null)
                        }
                    }
                })
                installedItem = item
                updateProgressUi(asset.key, "文件安装完成", 100)
                setBanner("✓ 驱动文件安装成功（SHA-256 校验通过），正在启用并自检…", true)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                installError = friendlyDriverError(t)
            }

            val newItem = installedItem
            if (newItem == null || installError != null) {
                installingKeys.remove(asset.key)
                busyFlow = false
                recommendTopButton.isEnabled = true
                recommendTopButton.text = "一键安装并加速"
                refreshAllLists()
                val msg = installError ?: "安装未返回结果"
                setBanner("安装失败：$msg", false)
                val netHint = if (asset.isBundled)
                    "该包为内置离线包，安装过程不依赖网络，可直接重新点击安装。"
                else
                    "在线包未完成下载或校验，可检查网络后重试，或换用上方内置离线包。"
                showResultDialog(false, "驱动安装失败", listOf(
                    "驱动：${asset.variant}（${asset.tag}）",
                    "失败原因：$msg",
                    netHint,
                    "你的阅读器与系统原厂驱动未受影响，可继续正常使用。"
                ))
                return@launch
            }

            // 安装成功：清除旧的熔断标记以便重新检测，随后启用并自检
            GpuDriverStore.resetBreakerForSha(this@GpuAccelActivity, newItem.realSha256)
            if (!autoEnableAfterInstall) {
                installingKeys.remove(asset.key)
                busyFlow = false
                recommendTopButton.isEnabled = true
                recommendTopButton.text = "一键安装并加速"
                refreshAllLists()
                setBanner("✓ ${newItem.asset.variant} 安装成功（SHA-256 校验通过），可在卡片上点击「启用」", true)
                showResultDialog(true, "驱动安装成功", listOf(
                    "驱动名称：${newItem.asset.variant}（${newItem.asset.tag}）",
                    "驱动文件：${newItem.metaDriverName.ifBlank { "Mesa Turnip" }} ${newItem.metaDriverVersion}",
                    "完整性校验：SHA-256 与 ELF 格式校验全部通过 ✓",
                    "存放位置：应用私有目录（未修改系统分区）",
                    "当前状态：已安装，尚未启用（点卡片上的「启用」即可启用并自检）"
                ))
                return@launch
            }

            installingKeys.remove(asset.key)
            enableAndProbeFlow(newItem, preAcceleratedHz)
        }
    }

    private fun updateProgressUi(key: String, stage: String, pct: Int) {
        if (!isFinishing) {
            cardProgressBars[key]?.apply {
                visibility = View.VISIBLE
                progress = pct.coerceIn(0, 100)
            }
            cardProgressTexts[key]?.apply {
                visibility = View.VISIBLE
                text = "$stage（$pct%）"
            }
        }
    }

    private fun enableDriver(installed: InstalledDriver) {
        if (busyFlow) {
            showResultDialog(false, "正在处理中", listOf("当前已有安装或自检任务进行中，请稍候。"))
            return
        }
        if (GpuDriverStore.isBlockedSha(this, installed.realSha256)) {
            AlertDialog.Builder(this)
                .setTitle("该驱动此前触发了熔断保护")
                .setMessage("上次自检时该驱动加载异常或超时。要解除保护并重新尝试自检吗？")
                .setPositiveButton("重置并重新自检") { _, _ ->
                    GpuDriverStore.resetBreakerForSha(this, installed.realSha256)
                    enableAndProbeFlow(installed)
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        enableAndProbeFlow(installed)
    }

    private fun enableDriverInternal(installed: InstalledDriver, runProbeAfter: Boolean) {
        GpuDriverStore.setActiveKey(this, installed.key)
        refreshAllLists()
        if (runProbeAfter) runProbeFor(installed, enableIfOk = false)
    }

    private fun p_sysVkText(): String {
        val v = profile?.sysVulkanApiVersion.orEmpty()
        return if (v.isNotBlank()) "Vulkan $v" else ""
    }

    /** 启用驱动并执行子进程自检：全程顶部常驻横幅更新 + 完成必弹结果对话框（不依赖 Toast）。 */
    private fun enableAndProbeFlow(installed: InstalledDriver, preAcceleratedHz: Float? = null) {
        busyFlow = true
        probingKeys.add(installed.key)
        recommendTopButton.isEnabled = false
        recommendTopButton.text = "自检中…"
        GpuDriverStore.resetBreakerForSha(this@GpuAccelActivity, installed.realSha256)
        GpuDriverStore.setActiveKey(this, installed.key)
        refreshAllLists()
        setBanner("已启用 ${installed.asset.variant}，正在独立子进程中做 Vulkan 硬件自检（约需几秒）…", null)

        uiScope.launch {
            var outcome: DriverProbeOutcome? = null
            var thrown: Throwable? = null
            try {
                outcome = withContext(Dispatchers.IO) {
                    withTimeoutOrNull(26_000L) {
                        try {
                            GpuDriverProbeRunner.probeIsolated(this@GpuAccelActivity, installed)
                        } catch (t: Throwable) {
                            DriverProbeOutcome(false, false, "自检过程发生异常", "子进程自检抛异常：${t.message ?: t.javaClass.simpleName}")
                        }
                    }
                }
                if (outcome == null) {
                    outcome = DriverProbeOutcome(false, false, "自检超时未返回", "超过 26 秒未收到自检子进程返回结果，已终止等待。请尝试切回原厂驱动或更换其他驱动变体。")
                }
            } catch (t: Throwable) {
                thrown = t
            }

            probingKeys.remove(installed.key)
            busyFlow = false
            recommendTopButton.isEnabled = true
            recommendTopButton.text = "一键安装并加速"

            val o = outcome ?: DriverProbeOutcome(false, false, "自检异常终止", thrown?.message ?: "未知异常")
            val hz = try { RenderAccelPrefs.applyRefreshRate(this@GpuAccelActivity) } catch (_: Throwable) { RenderAccelPrefs.currentRefreshRate(this@GpuAccelActivity) }
            refreshAllLists()
            renderSwitchCard()

            // 读取自检落盘后的最新驱动状态
            val latest = GpuDriverStore.listInstalled(this@GpuAccelActivity).firstOrNull { it.key == installed.key } ?: installed
            val activeNow = GpuDriverStore.getActiveKey(this@GpuAccelActivity) == installed.key

            if (o.verified && activeNow) {
                profile = try { GpuDeviceProbe.probe(this@GpuAccelActivity, forceRefresh = true) } catch (_: Throwable) { profile }
                renderDeviceCard()
                val gpuName = latest.probeDeviceName.ifBlank { profile?.sysVulkanDeviceName ?: "Adreno GPU" }
                val vkVer = latest.probeApiVersion.ifBlank { profile?.sysVulkanApiVersion ?: "" }
                setBanner("✓ 驱动安装成功并通过自检：${installed.asset.variant} · $gpuName", true)
                val sysVk = if (p_sysVkText().isNotBlank()) p_sysVkText() else "系统原厂"
                showResultDialog(true, "驱动安装成功，已通过硬件自检", listOf(
                    "驱动版本：${installed.metaDriverVersion.ifBlank { installed.metaDriverName.ifBlank { "Mesa Turnip" } }}",
                    "GPU 设备：$gpuName",
                    "自定义 Vulkan API：${if (vkVer.isNotBlank()) "Vulkan $vkVer" else "已就绪"}",
                    "系统原厂 Vulkan API：$sysVk",
                    "真机自检：实例创建 + 物理设备识别 + VkDevice 创建成功 ✓",
                    "当前加速状态：",
                    "  • 屏幕刷新率：${"%.1f".format(hz)} Hz（高刷跟手：${if (RenderAccelPrefs.isHighRefreshEnabled(this@GpuAccelActivity)) "开" else "关"}）",
                    "  • 相邻页预渲染：${if (RenderAccelPrefs.isPrefetchEnabled(this@GpuAccelActivity)) "已开启" else "已关闭"}",
                    "  • 自定义 Vulkan 驱动：已安装并验证可用 ✓",
                    "说明：自定义 Vulkan 驱动已就绪并启用；阅读界面与手写笔迹由系统 GPU 硬件渲染加速（Android 系统底层界面合成固定由原厂驱动完成）。"
                ))
            } else {
                // 自检未通过：自动回退系统原厂驱动，确保阅读与手写安全不卡顿
                if (GpuDriverStore.getActiveKey(this@GpuAccelActivity) == installed.key) {
                    GpuDriverStore.setActiveKey(this@GpuAccelActivity, "")
                }
                refreshAllLists()
                renderSwitchCard()
                val reason = o.detail.ifBlank { o.title }
                setBanner("驱动文件已装好，但硬件自检未通过（已自动切回系统原厂驱动保护）", false)
                showResultDialog(false, "驱动已安装，但自检未通过", listOf(
                    "安装结果：✓ 驱动包 ${installed.asset.variant} 已成功下载/解压安装到私有目录，SHA-256 校验通过（安装本身没有问题）。",
                    "自检结果：✕ 在子进程中加载该驱动时未通过。",
                    "自检详情：${o.title}。",
                    "原因说明：$reason",
                    "当前保护措施：已自动切回系统原厂驱动，阅读器的 PDF 显示、手写笔迹与翻页仍由原厂官方驱动正常 GPU 加速，不受任何影响。",
                    "下一步建议：可换内置的其它变体（如 Banners-AIO 或 Standard）点击安装重试，或继续使用原厂驱动。"
                ), negativeText = "立即重试", onNegative = {
                    if (!busyFlow) enableAndProbeFlow(latest)
                })
            }
        }
    }

    private fun runProbeFor(installed: InstalledDriver, enableIfOk: Boolean = false) {
        if (probingKeys.contains(installed.key)) return
        if (enableIfOk) {
            enableAndProbeFlow(installed)
            return
        }
        probingKeys.add(installed.key)
        setBanner("正在对 ${installed.asset.variant} 做独立子进程自检…", null)
        refreshAllLists()
        uiScope.launch {
            var outcome: DriverProbeOutcome? = null
            var err: String? = null
            try {
                outcome = withContext(Dispatchers.IO) {
                    withTimeoutOrNull(26_000L) {
                        GpuDriverProbeRunner.probeIsolated(this@GpuAccelActivity, installed)
                    }
                }
            } catch (t: Throwable) {
                err = t.message ?: t.javaClass.simpleName
            }
            probingKeys.remove(installed.key)
            refreshAllLists()
            if (outcome != null) {
                val o = outcome
                if (o.blockedByBreaker && GpuDriverStore.getActiveKey(this@GpuAccelActivity) == installed.key) {
                    GpuDriverStore.setActiveKey(this@GpuAccelActivity, "")
                    refreshAllLists()
                }
                val hz = RenderAccelPrefs.currentRefreshRate(this@GpuAccelActivity)
                if (o.verified) {
                    setBanner("✓ ${installed.asset.variant} 自检通过：Vulkan 可用 · 当前刷新率 ${"%.1f".format(hz)} Hz", true)
                    showResultDialog(true, "硬件自检通过", listOf(
                        "驱动：${installed.asset.variant}",
                        "自检结论：${o.title}",
                        "详细信息：${o.detail}",
                        "当前屏幕刷新率：${"%.1f".format(hz)} Hz"
                    ))
                } else {
                    setBanner("自检未通过：${o.title}（已保护回退）", false)
                    showResultDialog(false, "硬件自检未通过", listOf(
                        "驱动：${installed.asset.variant}",
                        "结论：${o.title}",
                        "详情：${o.detail}",
                        "保护措施：已自动隔离或切回原厂驱动，阅读器可继续正常使用。"
                    ))
                }
            } else {
                val msg = err ?: "自检超过 26 秒未返回结果"
                setBanner("自检失败/超时：$msg", false)
                showResultDialog(false, "硬件自检未完成", listOf("驱动：${installed.asset.variant}", "原因：$msg", "未影响阅读器主进程。"))
            }
        }
    }

    private fun confirmDeleteDriver(installed: InstalledDriver) {
        AlertDialog.Builder(this)
            .setTitle("卸载驱动 ${installed.asset.variant}？")
            .setMessage("将从应用私有目录删除这个驱动版本。如果它正在被启用，会自动切回系统原厂驱动。")
            .setPositiveButton("卸载") { _, _ ->
                GpuDriverStore.deleteInstalled(this, installed.key)
                toast("已卸载 ${installed.asset.variant}")
                refreshAllLists()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /* ==================== 顶部「一键极速推荐配置」 ==================== */

    private fun runOneTapRecommend() {
        if (busyFlow) {
            showResultDialog(false, "正在处理中", listOf("上一次安装或自检尚未结束，请稍候查看顶部状态条与弹窗。"))
            return
        }
        val p = profile ?: GpuDeviceProbe.probe(this)
        // 开启对阅读器有实益且不引起超长页卡顿的加速项（不强开离屏 GPU 层）
        RenderAccelPrefs.setHighRefreshEnabled(this, true)
        RenderAccelPrefs.setPrefetchEnabled(this, true)
        val hz = RenderAccelPrefs.applyRefreshRate(this)
        renderSwitchCard()

        val recVariant = p.recommendedVariant.ifEmpty { "A8xx" }
        val bundled = GpuDriverStore.listBundledAssets(this)
        val target = bundled.firstOrNull { it.variant == recVariant }
            ?: bundled.firstOrNull { it.variant == "A8xx" }
            ?: bundled.firstOrNull()

        if (target == null) {
            setBanner("已开启高刷与预渲染加速（屏幕 ${"%.1f".format(hz)} Hz），未找到内置驱动包", true)
            showResultDialog(true, "阅读器加速已开启", listOf("内置离线驱动包未找到，但以下加速已生效：", "屏幕当前刷新率：${"%.1f".format(hz)} Hz", "高刷跟手：已开启", "相邻页预渲染：已开启", "阅读器硬件加速（Android 原生 GPU 渲染）：已开启"))
            return
        }
        setBanner("正在为你配置推荐驱动 ${target.variant}（开启高刷 + 安装驱动 + 硬件自检）…", null)
        startInstallAsset(target, autoEnableAfterInstall = true, fromOneTap = true, preAcceleratedHz = hz)
    }

    /* ==================== 在线目录与本地导入 ==================== */

    private fun loadOnlineCatalog(force: Boolean) {
        if (catalogLoading) return
        catalogLoading = true
        onlineStatusText.text = "正在拉取在线驱动目录（直连或镜像自动切换）…"
        uiScope.launch {
            try {
                val (cat, online) = withContext(Dispatchers.IO) {
                    GpuDriverStore.fetchOnlineCatalog(this@GpuAccelActivity, force)
                }
                onlineCatalog = cat
                GpuDeviceProbe.probe(this@GpuAccelActivity, forceRefresh = true).let {
                    profile = it
                    renderDeviceCard()
                    refreshBundledList()
                }
                val latestTag = cat.releases.firstOrNull()?.tag ?: ""
                if (selectedOnlineTag.isEmpty() || cat.releases.none { it.tag == selectedOnlineTag }) {
                    selectedOnlineTag = latestTag
                }
                onlineStatusText.text = if (online) {
                    "已连接驱动目录，共获取 ${cat.releases.size} 个版本。当前选择最新构建：$selectedOnlineTag（点下方版本标签可切换历史版本）"
                } else {
                    "当前网络未连上在线目录，已展示本地缓存的驱动列表。内置离线包不受影响可直接安装。"
                }
                refreshOnlineList()
            } catch (e: Exception) {
                onlineStatusText.text = "在线目录暂时无法连接（${e.message ?: "网络超时"}）。这不影响上方内置驱动包的离线一键安装，稍后可点「刷新列表」重试。"
            } finally {
                catalogLoading = false
            }
        }
    }

    private fun pickLocalDriverFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQ_PICK_DRIVER)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_DRIVER && resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null) {
                val name = queryDisplayName(uri) ?: "local_driver_${System.currentTimeMillis()}"
                uiScope.launch {
                    try {
                        val item = GpuDriverStore.importLocalUri(this@GpuAccelActivity, uri, name, object : GpuDriverStore.ProgressListener {
                            override suspend fun onStage(stage: String, percent: Int) {}
                        })
                        refreshAllLists()
                        setBanner("✓ 本地驱动导入成功：${item.asset.variant}", true)
                        showResultDialog(true, "本地驱动导入成功", listOf("已安装为：${item.asset.variant}", "SHA-256：${item.realSha256.take(16)}…", "可点「启用」按钮启用并做硬件自检。"))
                    } catch (e: Exception) {
                        setBanner("本地驱动导入失败：${e.message}", false)
                        showResultDialog(false, "本地驱动导入失败", listOf("原因：${e.message ?: "文件格式不兼容"}", "请确认选择的是有效的 Turnip 驱动 .zip 包或 .so 文件。"))
                    }
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
