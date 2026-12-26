package com.guzifeng.oppowrite.scan

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 全局读屏无障碍服务（参考 ScanSearch 的无障碍取词原理，但不依赖任何第三方库、不使用 WebView）。
 * 仅由用户主动点击「开启悬浮扫译」时触发读取当前屏幕文字，平时不后台轮询收集内容。
 */
class ScreenScanAccessibilityService : AccessibilityService() {

    companion object {
        private const val MAX_NODE_BUDGET = 1800
        private const val MAX_DEPTH = 45

        @Volatile
        var instance: ScreenScanAccessibilityService? = null
            private set

        /** 系统设置里是否已开启本应用的无障碍服务 */
        fun isEnabled(context: Context): Boolean {
            return try {
                val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
                val enabledServices = am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                val targetId = "${context.packageName}/${ScreenScanAccessibilityService::class.java.name}"
                val shortId = "${context.packageName}/.scan.ScreenScanAccessibilityService"
                enabledServices.any { info ->
                    val id = info.id
                    id.equals(targetId, ignoreCase = true) || id.equals(shortId, ignoreCase = true) ||
                        info.resolveInfo.serviceInfo.let {
                            it.packageName == context.packageName && it.name == ScreenScanAccessibilityService::class.java.name
                        }
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不在事件回调里做持久化或后台处理，仅在用户点击时主动读取一次
    }

    override fun onInterrupt() = Unit

    private class Inspection {
        var privateInput = false
        var canvas: ScanArea? = null
    }

    /** A scan is bound to one foreground application, even in split screen. */
    internal suspend fun readPage(selection: ScanArea? = null): ScanSource = withContext(Dispatchers.IO) {
        if (getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true)
            return@withContext ScanSource(emptyList(), null, "请先解锁屏幕")
        // Touching a non-focusable selection overlay can make it the accessibility "active"
        // window until ACTION_UP has been delivered. The document retains input focus.
        val visible = runCatching { windows }.getOrNull().orEmpty()
        val focused = visible.firstOrNull { it.isFocused && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        val window = (focused ?: visible.firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?: visible.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION })
            ?.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        for (other in visible) if (other !== window) other.recycle()
        if (visible.isNotEmpty() && window == null)
            return@withContext ScanSource(emptyList(), null, "请回到文档窗口后扫译")
        val root = runCatching { if (window != null) window.root else rootInActiveWindow }.getOrNull()
        val rect = Rect()
        if (window != null) window.getBoundsInScreen(rect) else root?.getBoundsInScreen(rect)
        val bounds = rect.scanArea()
        val packageId = root?.packageName?.toString().orEmpty()
        val id = window?.id ?: root?.windowId ?: -1
        fun target(area: ScanArea) = ScanTarget(packageId, id, area, bounds)
        try {
            if (rect.isEmpty || root == null && window == null)
                return@withContext ScanSource(emptyList(), null, "当前没有可读取的应用窗口")
            if (packageId == packageName) {
                val page = withContext(Dispatchers.Main) { ReaderScanSource.active?.invoke(selection) }
                return@withContext if (page != null) ScanSource(page.second, target(page.first.intersect(bounds)))
                    else ScanSource(emptyList(), null, "请在文献加载完成后或其他应用中使用扫译")
            }
            val inspection = Inspection()
            val blocks = if (root == null) emptyList() else inspect(root, inspection)
            if (inspection.privateInput) {
                return@withContext ScanSource(emptyList(), null, "含密码输入框的页面不支持扫译")
            }
            val canvas = inspection.canvas?.intersect(bounds)
            // A toolbar or page counter does not make an otherwise image-only PDF readable.
            val onlyChrome = canvas != null && canvas.width >= bounds.width * .55f &&
                canvas.height >= bounds.height * .32f && blocks.none { canvas.covers(it) && it.text.any(Char::isLetter) }
            if (onlyChrome) ScanSource(emptyList(), target(requireNotNull(canvas)))
            else ScanSource(blocks, target(bounds))
        } finally {
            root?.recycle()
            window?.recycle()
        }
    }

    fun collectScreenBlocks(statusBarHeightPx: Int = 0): List<ScreenScanCore.ScreenBlock> {
        val root = rootInActiveWindow ?: return emptyList()
        val inspection = Inspection()
        return try {
            val blocks = inspect(root, inspection, statusBarHeightPx)
            if (inspection.privateInput) emptyList() else blocks
        } finally {
            root.recycle()
        }
    }

    private fun inspect(root: AccessibilityNodeInfo, inspection: Inspection, statusBarHeightPx: Int = 0): List<ScreenScanCore.ScreenBlock> {
        val raw = ArrayList<ScreenScanCore.ScreenBlock>()
        collectNode(root, 0, intArrayOf(MAX_NODE_BUDGET), raw, inspection)
        return ScreenScanCore.normalizeBlocks(raw, statusBarHeightPx)
    }

    private fun collectNode(node: AccessibilityNodeInfo, depth: Int, budget: IntArray, out: MutableList<ScreenScanCore.ScreenBlock>, inspection: Inspection) {
        if (budget[0] <= 0 || depth > MAX_DEPTH) return
        budget[0]--
        try {
            if (!node.isVisibleToUser || node.packageName == packageName) return
            if (node.isPassword) {
                inspection.privateInput = true
                return
            }
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() <= 0 || r.height() <= 0) return

            // 收集子节点列表，同时检查是否有「含文本的直接子节点」
            val childCount = minOf(node.childCount, budget[0])
            val children = ArrayList<AccessibilityNodeInfo>()
            var textfulDirectChildren = 0
            for (i in 0 until childCount) {
                val c = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
                val hasText = try { c.isPassword || !c.text.isNullOrBlank() } catch (_: Exception) { false }
                if (hasText) textfulDirectChildren++
                children.add(c)
            }
            val childText = try { node.text?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }
            // 只有叶子文字节点（没有含文字的直接子节点）才记录其 text，避免 ViewGroup 聚合全文后与子 TextView 重复出现
            if (childText.length >= 2 && textfulDirectChildren == 0) {
                out.add(ScreenScanCore.ScreenBlock(childText, r.left, r.top, r.right, r.bottom))
            }
            if (childCount == 0 && childText.isEmpty() && !node.isEditable) {
                val current = inspection.canvas
                if (current == null || r.width().toLong() * r.height() > current.width.toLong() * current.height)
                    inspection.canvas = r.scanArea()
            }
            for (child in children) {
                try {
                    collectNode(child, depth + 1, budget, out, inspection)
                } finally {
                    try { child.recycle() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        }
    }

}
