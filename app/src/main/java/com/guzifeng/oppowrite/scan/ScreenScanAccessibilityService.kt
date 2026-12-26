package com.guzifeng.oppowrite.scan

import android.accessibilityservice.AccessibilityService
import android.content.Context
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

    /** 实时抓取当前前台所有应用窗口中的可见文本块（排除本应用悬浮窗，防止把自己扫进去） */
    fun collectScreenBlocks(statusBarHeightPx: Int = 0): List<ScreenScanCore.ScreenBlock> {
        val roots = ArrayList<AccessibilityNodeInfo>()
        runCatching { rootInActiveWindow }.getOrNull()?.let { roots.add(it) }
        try {
            windows?.forEach { w ->
                if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                    val r = w.root
                    if (r != null) roots.add(r)
                }
            }
        } catch (_: Exception) {
        }
        val raw = ArrayList<ScreenScanCore.ScreenBlock>()
        val visitedRoots = HashSet<String>()
        val budget = IntArray(1) { MAX_NODE_BUDGET }
        val rect = Rect()
        for (root in roots) {
            try {
                root.getBoundsInScreen(rect)
                if (rect.width() <= 0 || rect.height() <= 0) continue
                val pkg = root.packageName?.toString()
                if (pkg == packageName) continue
                val sig = "${rect.left},${rect.top},${rect.right},${rect.bottom}"
                if (sig !in visitedRoots) {
                    visitedRoots.add(sig)
                    collectNode(root, 0, budget, raw)
                }
            } catch (_: Exception) {
            } finally {
                try { root.recycle() } catch (_: Exception) {}
            }
        }
        return ScreenScanCore.normalizeBlocks(raw, statusBarHeightPx)
    }

    private fun collectNode(node: AccessibilityNodeInfo, depth: Int, budget: IntArray, out: MutableList<ScreenScanCore.ScreenBlock>) {
        if (budget[0] <= 0 || depth > MAX_DEPTH) return
        budget[0]--
        try {
            if (!node.isVisibleToUser || node.isPassword || node.packageName == packageName) return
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
            for (child in children) {
                try {
                    collectNode(child, depth + 1, budget, out)
                } finally {
                    try { child.recycle() } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        }
    }

}
