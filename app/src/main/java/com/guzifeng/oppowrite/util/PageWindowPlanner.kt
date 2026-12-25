package com.guzifeng.oppowrite.util

/**
 * 长文档页面按需挂载窗口规划器（纯数值逻辑，便于单测）。
 *
 * 目标：
 * 1. 不管 PDF 是 50 页还是 2000 页，主线程同一时刻只挂载可视区附近少量的 [PdfPageView]；
 * 2. 其余页用精确高度的轻量占位 FrameLayout 顶着，滚动条长度与跳转坐标始终准确；
 * 3. 正在显示笔记浮窗的页（[protectedPages]）不会被卸载。
 */
object PageWindowPlanner {
    const val AHEAD_PAGES: Int = 3
    const val BEHIND_PAGES: Int = 2
    const val KEEP_RADIUS: Int = 7

    fun normalizeCenter(centerPage: Int, pageCount: Int): Int {
        if (pageCount <= 0) return 0
        return centerPage.coerceIn(0, pageCount - 1)
    }

    /** 需要确保挂载的页范围 [loadStart, loadEndInclusive]。 */
    fun mountRange(centerPage: Int, pageCount: Int, ahead: Int = AHEAD_PAGES, behind: Int = BEHIND_PAGES): IntRange {
        if (pageCount <= 0) return IntRange.EMPTY
        val c = normalizeCenter(centerPage, pageCount)
        val s = (c - behind).coerceAtLeast(0)
        val e = (c + ahead).coerceAtMost(pageCount - 1)
        return s..e
    }

    /** 判断已挂载的页是否应当卸载（超出保留半径且不在保护集合内）。 */
    fun shouldUnload(
        page: Int,
        centerPage: Int,
        pageCount: Int,
        keepRadius: Int = KEEP_RADIUS,
        protectedPages: Set<Int> = emptySet()
    ): Boolean {
        if (page !in 0 until pageCount) return true
        if (protectedPages.contains(page)) return false
        val c = normalizeCenter(centerPage, pageCount)
        return kotlin.math.abs(page - c) > keepRadius
    }

    /** 给定当前 scrollY 与各页容器 top/bottom，计算最靠近视口中心的页码。 */
    fun findCenterPage(scrollY: Int, viewportHeight: Int, tops: IntArray, bottoms: IntArray): Int {
        val n = minOf(tops.size, bottoms.size)
        if (n == 0) return 0
        val viewCenter = scrollY + viewportHeight * 0.35f
        var bestPage = 0
        var bestDist = Float.MAX_VALUE
        for (i in 0 until n) {
            val top = tops[i]
            val bottom = bottoms[i]
            // 页面横跨阅读线（距顶部 35% 处）则直接优先命中
            if (viewCenter >= top && viewCenter <= bottom) return i
            val mid = (top + bottom) * 0.5f
            val dist = kotlin.math.abs(mid - viewCenter)
            if (dist < bestDist) {
                bestDist = dist
                bestPage = i
            }
        }
        return bestPage
    }
}
