package com.guzifeng.oppowrite.scan

import com.guzifeng.oppowrite.pdf.ReadingFlowCore

/**
 * 全局无障碍屏幕文本块整理与阅读顺序拼接纯数值核心（不依赖 Android View/RectF，便于 JVM 单测）。
 */
object ScreenScanCore {

    data class ScreenBlock(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val centerY: Int get() = (top + bottom) / 2
    }

    private val noiseExactLabels = setOf(
        "确定", "取消", "关闭", "返回", "更多", "分享", "收藏", "转发", "点赞", "评论", "发送",
        "知道了", "好的", "好的呢", "下一步", "完成", "ok", "OK", "cancel", "Cancel", "More", "more", "Read more", "展开", "收起"
    )

    /** 清洗文本、剔除纯图标/按钮噪音与父子重复节点，再按文本与区域重叠去重 */
    fun normalizeBlocks(raw: List<ScreenBlock>, statusBarHeightPx: Int = 0): List<ScreenBlock> {
        val step1 = raw.mapNotNull { b ->
            val t = b.text.replace(Regex("\\s+"), " ").trim()
            if (t.length < 2) return@mapNotNull null
            if (t.none { it.code > 127 || it.isLetterOrDigit() }) return@mapNotNull null
            if (t in noiseExactLabels && b.width < 420 && b.height < 160) return@mapNotNull null
            // 状态栏时间/信号区域（若给定高度且块完全位于其中，且文本极短）过滤
            if (statusBarHeightPx > 0 && b.bottom <= statusBarHeightPx && t.length <= 8) return@mapNotNull null
            b.copy(text = t)
        }
        // 区域重叠时优先保留更小的文本节点。
        val sorted = step1.sortedBy { it.width.toLong() * it.height }
        val kept = ArrayList<ScreenBlock>()
        for (b in sorted) {
            val dup = kept.any { k ->
                val sameText = k.text == b.text
                val overlap = intersectArea(k, b).toDouble() / (minOf(k.width * k.height, b.width * b.height).coerceAtLeast(1))
                sameText && (overlap > 0.55 || containsRect(k, b) || containsRect(b, k))
            }
            if (!dup) kept.add(b)
        }
        // 二次防线：若父容器文本包含子块文本且区域包住更高密度的子块，剔除冗余父容器，避免一段文字翻两遍
        val nonContainer = kept.filterNot { outer ->
            val containedChildren = kept.count { inner -> inner !== outer && containsRect(outer, inner) && outer.height >= inner.height * 2 }
            val hasTextOverlap = kept.any { inner ->
                inner !== outer && containsRect(outer, inner) &&
                    outer.text.replace(" ", "").contains(inner.text.replace(" ", "")) && inner.text.length >= 4
            }
            containedChildren >= 2 && hasTextOverlap
        }
        return nonContainer
    }

    private fun intersectArea(a: ScreenBlock, b: ScreenBlock): Long {
        val w = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0).toLong()
        val h = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0).toLong()
        return w * h
    }

    private fun containsRect(outer: ScreenBlock, inner: ScreenBlock): Boolean =
        outer.left <= inner.left + 4 && outer.right >= inner.right - 4 &&
            outer.top <= inner.top + 4 && outer.bottom >= inner.bottom - 4

    /**
     * 判断是否存在双栏版式并给出中缝 X 坐标：
     * 若屏幕中央存在一条大部分文字块都不跨越的垂直空白带，且左右两侧各有足够文本块，则视为双栏。
     */
    fun detectColumnSplitX(blocks: List<ScreenBlock>, screenWidth: Int): Int? {
        if (screenWidth <= 0 || blocks.size < 6) return null
        val candidates = (0.38 to 0.62).let { (lo, hi) ->
            (35..65).map { it * screenWidth / 100 }.filter { it in (screenWidth * lo).toInt()..(screenWidth * hi).toInt() }
        }
        for (split in candidates) {
            val band = (screenWidth * 0.045).toInt().coerceAtLeast(24)
            val crossing = blocks.count { it.left < split - band / 2 && it.right > split + band / 2 }
            if (crossing.toDouble() / blocks.size > 0.08) continue
            val leftCount = blocks.count { it.right <= split + band / 2 }
            val rightCount = blocks.count { it.left >= split - band / 2 }
            if (leftCount >= 3 && rightCount >= 3 && leftCount + rightCount >= (blocks.size * 0.85).toInt()) {
                return split
            }
        }
        return null
    }

    /** 按阅读习惯排序：双栏先左栏自上而下，再右栏自上而下；单栏按行聚类后从左到右 */
    fun orderReadingFlow(blocks: List<ScreenBlock>, screenWidth: Int, leftEdge: Int = 0): List<ScreenBlock> {
        val local = if (leftEdge == 0) blocks else blocks.map { it.copy(left = it.left - leftEdge, right = it.right - leftEdge) }
        val split = detectColumnSplitX(local, screenWidth)?.plus(leftEdge)
        if (split != null) {
            val band = (screenWidth * 0.045).toInt().coerceAtLeast(24)
            val (left, rest) = blocks.partition { it.right <= split + band / 2 }
            val (right, middle) = rest.partition { it.left >= split - band / 2 }
            return orderRows(left) + orderRows(middle) + orderRows(right)
        }
        return orderRows(blocks)
    }

    // 以行首为锚点，避免逐对判断「同一行」产生不满足传递性的排序。
    private fun orderRows(blocks: List<ScreenBlock>): List<ScreenBlock> {
        val sorted = blocks.sortedBy { it.top }
        val result = ArrayList<ScreenBlock>(blocks.size)
        var start = 0
        while (start < sorted.size) {
            val first = sorted[start]
            var end = start + 1
            while (end < sorted.size) {
                val next = sorted[end]
                val tolerance = maxOf(8, (minOf(first.height, next.height) * 0.55).toInt())
                if (next.top - first.top > tolerance) break
                end++
            }
            result.addAll(sorted.subList(start, end).sortedBy { it.left })
            start = end
        }
        return result
    }

    fun joinSelection(ordered: List<ScreenBlock>): String =
        ReadingFlowCore.joinWrappedLines(ordered.map { it.text })

    /** 合并成适合翻译的连续段落（复用跨行换行拼接：英文断词还原、拉丁补空格、中文无缝连接） */
    fun mergeToTranslationText(blocks: List<ScreenBlock>, screenWidth: Int): String {
        return joinSelection(orderReadingFlow(blocks, screenWidth))
    }
}
