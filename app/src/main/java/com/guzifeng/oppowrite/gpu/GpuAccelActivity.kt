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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 硬件加速与驱动中心（参考 Oronix「图形与驱动」交互理念独立实现）：
 *  - 自动识别 SoC 与 Adreno GPU（OPPO Pad 5 Pro：Adreno 840 → A8xx）
 *  - 内置 A8xx / Banners-AIO / Standard 核心驱动，离线点一下即安装
 *  - 在线商店拉取最新构建与历史版本，点击下载并强制 SHA-256 校验
 *  - 支持多版本并存、一键启用切换、独立子进程安全自检与熔断隔离
 *  - 提供阅读器自身 GPU 加速开关（笔迹/荧光硬件层、144Hz 高刷、相邻页预渲染）
 */
class GpuAccelActivity : Activity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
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
        recommendTopButton = makeBtn("一键极速推荐配置", primary = true) { runOneTapRecommend() }
        topBar.addView(recommendTopButton)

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
        bundledCard.addView(sectionTitle("骁龙 GPU 驱动 · 内置离线包（点一下直接安装）"))
        bundledCard.addView(subText("已把适配骁龙 8 至尊版（Adreno 840）等芯片的核心驱动包放进 APK：A8xx（你的专属推荐）、Banners-AIO（全系合并）、Standard（6/7 系通用）。不联网也能点一下秒装，自动核对官方 SHA-256。"))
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
        onlineCard.addView(subText("驱动来源：Mesa Turnip 公开构建（The412Banner/Banners-Turnip），索引目录与 Oronix 相同（oronix-packages/drivers.json）。下载强制官方 SHA-256 校验，镜像篡改无法通过校验。"))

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

        // 卡片 5：说明
        val noteCard = cardColumn()
        noteCard.addView(sectionTitle("关于硬件驱动与加速的说明"))
        noteCard.addView(subText("1. 你的阅读器界面、PDF 与笔迹本身由 Android 系统图形栈使用厂商预装的官方 Adreno 驱动加速（在下方开关中可进一步开启 GPU 硬件层与 144Hz 高刷跟手）。"))
        noteCard.addView(subText("2. 本页安装的 Turnip 驱动包为开源 Mesa Vulkan 驱动（MIT 许可），保存在应用私有目录内，不修改系统分区；启用后会生成标准 Vulkan ICD 配置（icd.json），供应用内 Vulkan 渲染/计算组件优先调用。"))
        noteCard.addView(subText("3. 点「自检」会在一次性独立子进程（:gpuprobe）中真实加载该驱动并创建 Vulkan 实例、读出 GPU 设备名；若驱动导致崩溃或超时，只会终止子进程并触发熔断隔离，绝不影响你的论文与阅读器。"))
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
            title = "笔迹与荧光 GPU 硬件加速层",
            desc = "开启后荧光标记层与手写笔迹层交由 GPU 硬件纹理缓存渲染，滚动大页 PDF 更顺滑",
            initial = RenderAccelPrefs.isOverlayGpuLayerEnabled(this)
        ) { enabled ->
            RenderAccelPrefs.setOverlayGpuLayerEnabled(this, enabled)
            toast(if (enabled) "已开启笔迹与荧光 GPU 硬件层加速" else "已切回普通图层模式")
        }

        addSwitchRow(
            title = "高刷新率跟手模式（最高 144Hz）",
            desc = "OPPO Pad 5 Pro 支持最高 144Hz 屏幕刷新率，开启后可降低手写笔轨迹显示延迟",
            initial = RenderAccelPrefs.isHighRefreshEnabled(this)
        ) { enabled ->
            RenderAccelPrefs.setHighRefreshEnabled(this, enabled)
            val hz = RenderAccelPrefs.applyRefreshRate(this)
            toast(if (enabled) "已开启高刷跟手模式，当前刷新率 ${"%.0f".format(hz)} Hz" else "已关闭高刷锁定")
            renderDeviceCard()
        }

        addSwitchRow(
            title = "相邻页预渲染缓存",
            desc = "提前渲染前后相邻页 PDF 位图到内存缓存，翻页秒开不等待",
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

    private fun startInstallAsset(asset: DriverAsset, autoEnableAfterInstall: Boolean = true) {
        if (!installingKeys.add(asset.key)) return
        refreshAllLists()
        toast(if (asset.isBundled) "开始安装 ${asset.variant}（内置离线包）…" else "开始下载安装 ${asset.variant}（${asset.tag}）…")
        uiScope.launch {
            try {
                val item = GpuDriverStore.installOnlineWithProgress(this@GpuAccelActivity, asset, object : GpuDriverStore.ProgressListener {
                    override suspend fun onStage(stage: String, percent: Int) {
                        withContext(Dispatchers.Main) { updateProgressUi(asset.key, stage, percent) }
                    }
                })
                updateProgressUi(asset.key, "安装完成", 100)
                toast("驱动 ${item.asset.variant} 安装成功！SHA-256 与 ELF 校验通过")
                if (autoEnableAfterInstall) {
                    enableDriverInternal(item, runProbeAfter = true)
                } else {
                    refreshAllLists()
                }
            } catch (e: Exception) {
                toast("安装未完成：${e.message ?: "未知错误"}")
                refreshAllLists()
            } finally {
                installingKeys.remove(asset.key)
                refreshAllLists()
            }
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
        // 熔断状态检查：未解除熔断时先弹窗提示，允许用户选择只启用存档或先自检
        if (GpuDriverStore.isBlockedSha(this, installed.realSha256)) {
            AlertDialog.Builder(this)
                .setTitle("该驱动处于熔断保护状态")
                .setMessage("它此前在本机自检加载时发生过异常。建议先切回原厂驱动，或选择其他变体。仍要尝试先重置保护再自检吗？")
                .setPositiveButton("重置并自检") { _, _ ->
                    GpuDriverStore.resetBreakerForSha(this, installed.realSha256)
                    runProbeFor(installed, enableIfOk = true)
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        enableDriverInternal(installed, runProbeAfter = true)
    }

    private fun enableDriverInternal(installed: InstalledDriver, runProbeAfter: Boolean) {
        GpuDriverStore.setActiveKey(this, installed.key)
        toast("已启用驱动 ${installed.asset.variant}，正在后台自检兼容性…")
        refreshAllLists()
        if (runProbeAfter) {
            runProbeFor(installed, enableIfOk = false)
        }
    }

    private fun runProbeFor(installed: InstalledDriver, enableIfOk: Boolean = false) {
        probingKeys.add(installed.key)
        refreshAllLists()
        uiScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    GpuDriverProbeRunner.probeIsolated(this@GpuAccelActivity, installed)
                }
                if (outcome.verified) {
                    if (enableIfOk) GpuDriverStore.setActiveKey(this@GpuAccelActivity, installed.key)
                    toast(outcome.title)
                } else if (outcome.blockedByBreaker) {
                    // 自检崩溃已触发熔断：若当前正激活该自定义驱动，自动回退原厂，保障安全
                    if (GpuDriverStore.getActiveKey(this@GpuAccelActivity) == installed.key) {
                        GpuDriverStore.setActiveKey(this@GpuAccelActivity, "")
                    }
                    toast("自检异常已熔断隔离，阅读器已自动使用原厂驱动")
                } else {
                    // 若真机自检返回不兼容，且当前激活的是该驱动，提示但允许用户选择是否保留
                    toast(outcome.title)
                }
                AlertDialog.Builder(this@GpuAccelActivity)
                    .setTitle(outcome.title)
                    .setMessage(outcome.detail)
                    .setPositiveButton("知道了", null)
                    .show()
            } finally {
                probingKeys.remove(installed.key)
                refreshAllLists()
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
        val p = profile ?: GpuDeviceProbe.probe(this)
        RenderAccelPrefs.setOverlayGpuLayerEnabled(this, true)
        RenderAccelPrefs.setHighRefreshEnabled(this, true)
        RenderAccelPrefs.setPrefetchEnabled(this, true)
        RenderAccelPrefs.applyRefreshRate(this)
        renderSwitchCard()

        val recVariant = p.recommendedVariant.ifEmpty { "A8xx" }
        val bundled = GpuDriverStore.listBundledAssets(this)
        val target = bundled.firstOrNull { it.variant == recVariant }
            ?: bundled.firstOrNull { it.variant == "A8xx" }
            ?: bundled.firstOrNull()

        if (target == null) {
            toast("已开启全部阅读器加速开关（内置驱动包未找到）")
            return
        }
        // 若对应推荐内置驱动已安装，直接启用；否则离线秒装并自动启用自检
        val existing = GpuDriverStore.listInstalled(this).firstOrNull { it.key == target.key }
        if (existing != null) {
            GpuDriverStore.resetBreakerForSha(this, existing.realSha256)
            enableDriverInternal(existing, runProbeAfter = true)
        } else {
            startInstallAsset(target, autoEnableAfterInstall = true)
        }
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
                        toast("本地驱动包导入成功（已安装为 ${item.asset.variant}）")
                        refreshAllLists()
                    } catch (e: Exception) {
                        toast("导入失败：${e.message ?: "文件格式不兼容"}")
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
