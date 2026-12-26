package com.guzifeng.oppowrite.pdf

import android.graphics.PointF
import android.graphics.RectF
import com.guzifeng.oppowrite.data.CharBox
import com.guzifeng.oppowrite.data.MatchBlock
import com.guzifeng.oppowrite.data.PageTextModel
import kotlin.math.max
import kotlin.math.min

/** 纯 Kotlin 字符外接框（左上原点 pt），用于可单测的纯数值识别核心 */
data class PtBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
}

data class PureMatchResult(
    val fromIndex: Int,
    val toIndexExclusive: Int,
    val lineRects: List<FloatArray>,
    val orderedIndices: List<Int> = emptyList(),
    val wholeLines: Boolean = false
)

object StrokeTextCore {
    /** Immutable page geometry reused during an entire drag, including the final UP. */
    class PageLayout(val boxes: List<PtBox>, internal val characters: String? = null) {
        internal val lines by lazy(LazyThreadSafetyMode.NONE) { LineGestures.rows(this) }
        val cellSize = 24f
        val grid = HashMap<Long, MutableList<Int>>()
        val rowBandIndices = ArrayList<MutableList<Int>>()
        val bandMeanY = ArrayList<Float>()
        val bandAvgH = ArrayList<Float>()
        val splitX = detectColumnSplitX(boxes)
        init {
            for (i in boxes.indices) {
                val b = boxes[i]
                // 把字符框覆盖到的所有格子都放入索引（大框跨格也不漏）
                if (!b.left.isFinite() || !b.top.isFinite() || !b.right.isFinite() || !b.bottom.isFinite() ||
                    b.right - b.left > 10000f || b.bottom - b.top > 10000f) continue
                val gx0 = kotlin.math.floor(b.left / cellSize).toInt()
                val gx1 = kotlin.math.floor(b.right / cellSize).toInt()
                val gy0 = kotlin.math.floor(b.top / cellSize).toInt()
                val gy1 = kotlin.math.floor(b.bottom / cellSize).toInt()
                for (gx in gx0..gx1) {
                    for (gy in gy0..gy1) {
                        val key = (gx.toLong() shl 32) xor (gy.toLong() and 0xffffffffL)
                        grid.getOrPut(key) { ArrayList() }.add(i)
                    }
                }
            }

            val sortedByPos = boxes.indices.sortedWith(compareBy({ boxes[it].centerY }, { boxes[it].left }, { it }))
            for (idx in sortedByPos) {
                val b = boxes[idx]
                if (b.height <= 0.05f) continue
                val cy = b.centerY
                var target = -1
                for (rIdx in rowBandIndices.indices.reversed()) {
                    if (splitX != null && (boxes[rowBandIndices[rIdx].first()].centerX < splitX) != (b.centerX < splitX)) continue
                    val tol = maxOf(bandAvgH[rIdx] * 0.65f, b.height * 0.65f, 4.5f)
                    if (kotlin.math.abs(cy - bandMeanY[rIdx]) <= tol) { target = rIdx; break }
                    if (cy - bandMeanY[rIdx] > tol + 12f) break
                }
                if (target >= 0) {
                    val band = rowBandIndices[target]
                    band.add(idx)
                    val n = band.size
                    bandMeanY[target] = (bandMeanY[target] * (n - 1) + cy) / n
                    bandAvgH[target] = (bandAvgH[target] * (n - 1) + b.height) / n
                } else {
                    rowBandIndices.add(mutableListOf(idx))
                    bandMeanY.add(cy)
                    bandAvgH.add(b.height)
                }
            }
        }
    }

    /**
     * 纯数值笔画覆盖识别核心（空间网格哈希加速）：
     * 1. 把每个字符框按中心点所在网格 + 邻接格子建立空间索引；
     * 2. 对笔迹折线的每一段以胶囊体距离（半宽 brushHalfWidthPt + 字高容差）判定覆盖字符；
     * 3. 合并命中的连续下标区间（桥接 <= maxBridgeGap 个未命中字符的小缝隙），选出覆盖字符最多的主簇；
     * 4. 输出去除首尾空白后的 [fromIndex, toIndexExclusive) 与按视觉行合并的矩形列表。
     */
    fun recognizeCore(
        boxes: List<PtBox>,
        strokePoints: List<FloatArray>,
        brushWidthPt: Float,
        maxBridgeGap: Int = 2
    ): PureMatchResult? {
        if (boxes.isEmpty() || strokePoints.size < 2) return null

        return recognizePrepared(PageLayout(boxes), strokePoints, brushWidthPt)
    }

    internal fun recognizePrepared(layout: PageLayout, strokePoints: List<FloatArray>, brushWidthPt: Float): PureMatchResult? {
        LineGestures.select(layout, strokePoints)?.let { return it }
        val boxes = layout.boxes
        val cellSize = layout.cellSize
        val grid = layout.grid
        val halfBrush = (brushWidthPt * 0.5f).coerceAtLeast(3f)
        val candidateSet = HashSet<Int>()
        for (seg in 0 until strokePoints.size - 1) {
            val ax = strokePoints[seg][0]
            val ay = strokePoints[seg][1]
            val bx = strokePoints[seg + 1][0]
            val by = strokePoints[seg + 1][1]
            val reach = halfBrush + 14f
            val gx0 = kotlin.math.floor((min(ax, bx) - reach) / cellSize).toInt()
            val gx1 = kotlin.math.floor((max(ax, bx) + reach) / cellSize).toInt()
            val gy0 = kotlin.math.floor((min(ay, by) - reach) / cellSize).toInt()
            val gy1 = kotlin.math.floor((max(ay, by) + reach) / cellSize).toInt()
            for (gx in gx0..gx1) {
                for (gy in gy0..gy1) {
                    val key = (gx.toLong() shl 32) xor (gy.toLong() and 0xffffffffL)
                    grid[key]?.let { candidateSet.addAll(it) }
                }
            }
        }

        val directHits = ArrayList<Int>()
        for (i in candidateSet) {
            val b = boxes[i]
            val charHalfH = b.height * 0.5f
            val tol = halfBrush + charHalfH * 0.45f
            val cx = b.centerX
            val cy = b.centerY
            // 中心点到笔迹任意线段距离 <= tol，或笔迹点直接落入字符扩展框内
            var isHit = false
            for (seg in 0 until strokePoints.size - 1) {
                val ax = strokePoints[seg][0]
                val ay = strokePoints[seg][1]
                val bx = strokePoints[seg + 1][0]
                val by = strokePoints[seg + 1][1]
                if (centerHitAlongSegment(cx, cy, ax, ay, bx, by, tol)) {
                    isHit = true
                    break
                }
            }
            if (isHit) directHits.add(i)
        }

        if (directHits.isEmpty()) return null
        directHits.sort()
        val directSet = directHits.toHashSet()

        // —— 第一步：把字符按视觉行聚类（同一行内 Y 接近），方便做「行内横向跨度完整吸附」 ——
        // 行内吸附的意义：手写荧光笔划横线时笔尖天然会有几毫米抖动，若只按“中心点离笔迹垂距”判定，
        // 一行字会被切成好几个断簇、漏掉中间字。这里先按笔迹直接命中的字符确定每一行的横向覆盖范围 [minX, maxX]，
        // 再把该行中横向落在覆盖范围内的字连续纳入，保证划过的一行完整不断字。
        val rowBandIndices = layout.rowBandIndices
        val bandMeanY = layout.bandMeanY
        val bandAvgH = layout.bandAvgH
        val splitX = layout.splitX

        // 每个视觉行：收集该行内被笔迹直接命中的字符，并扩展为该行笔迹横向覆盖跨度内的连续字序列
        data class RowSpan(
            val bandIdx: Int,
            val from: Int,
            val toExclusive: Int,
            val directCount: Int,
            val centerY: Float,
            val selectedIndices: Set<Int>,
            val minHitX: Float,
            val maxHitX: Float,
            val pathLenInBand: Float = 0f
        )

        val rowSpans = ArrayList<RowSpan>()
        for (bandIdx in rowBandIndices.indices) {
            val bandChars = rowBandIndices[bandIdx]
            val bandHits = bandChars.filter { directSet.contains(it) }
            if (bandHits.isEmpty()) continue
            val bandMean = bandMeanY[bandIdx]
            val bandH = bandAvgH[bandIdx].coerceAtLeast(8f)
            // 笔迹在该行 Y 带内的横向覆盖范围（以笔尖位置为主，给极小笔头余量，避免把起点左边未划到的邻字吸进来）
            var strokeMinX = Float.MAX_VALUE
            var strokeMaxX = -Float.MAX_VALUE
            val yBand = (bandH * 0.52f + halfBrush * 0.5f).coerceAtLeast(4f)
            val yTop = bandMean - yBand
            val yBot = bandMean + yBand
            for (seg in 0 until strokePoints.size - 1) {
                val ax = strokePoints[seg][0]; val ay = strokePoints[seg][1]
                val bx = strokePoints[seg + 1][0]; val by = strokePoints[seg + 1][1]
                val segMinY = min(ay, by); val segMaxY = max(ay, by)
                if (segMaxY < yTop || segMinY > yBot) continue
                // 换行折返的斜向回勾线若从本行带上方贯穿到下方（起终点均不在本行带内），它只是路过连接段，
                // 绝不能用它的横向跨度撑大本行选区（否则回勾一下整行没划的字都被误选）
                if (kotlin.math.abs(by - ay) > bandH * 1.5f && segMinY < yTop && segMaxY > yBot) continue
                // 裁剪线段到水平带 [yTop, yBot] 内，取交叠段两端的精确 X 坐标
                val dx = bx - ax; val dy = by - ay
                val t0 = if (kotlin.math.abs(dy) < 1e-5f) 0f else ((yTop - ay) / dy).coerceIn(0f, 1f)
                val t1 = if (kotlin.math.abs(dy) < 1e-5f) 1f else ((yBot - ay) / dy).coerceIn(0f, 1f)
                val startT = minOf(t0, t1); val endT = maxOf(t0, t1)
                val xA = ax + dx * startT
                val xB = ax + dx * endT
                strokeMinX = min(strokeMinX, min(xA, xB) - halfBrush * 0.12f)
                strokeMaxX = max(strokeMaxX, max(xA, xB) + halfBrush * 0.12f)
            }
            var pathLenInBand = 0f
            for (seg in 0 until strokePoints.size - 1) {
                val ax = strokePoints[seg][0]; val ay = strokePoints[seg][1]
                val bx = strokePoints[seg + 1][0]; val by = strokePoints[seg + 1][1]
                val dx = bx - ax; val dy = by - ay
                if (kotlin.math.abs(dy) < 1e-5f) {
                    if (ay >= yTop && ay <= yBot) pathLenInBand += kotlin.math.abs(dx)
                } else {
                    val tA = ((yTop - ay) / dy).coerceIn(0f, 1f)
                    val tB = ((yBot - ay) / dy).coerceIn(0f, 1f)
                    pathLenInBand += kotlin.math.abs(tB - tA) * kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                }
            }
            val hitMinX = bandHits.minOf { boxes[it].centerX }
            val hitMaxX = bandHits.maxOf { boxes[it].centerX }
            val loBound = if (strokeMinX != Float.MAX_VALUE) min(strokeMinX, hitMinX) else hitMinX
            val hiBound = if (strokeMaxX != -Float.MAX_VALUE) max(strokeMaxX, hitMaxX) else hitMaxX
            val pad = maxOf(halfBrush * 0.3f, 1.2f)

            // 收集视觉横向覆盖范围内、且属于本视觉行 Y 带的全部字符中心（含窄字母 a、括号、下标，绝不跳字）
            val selected = LinkedHashSet<Int>()
            for (ci in bandChars) {
                val b = boxes[ci]
                val cx = b.centerX
                if (b.height > 0.05f &&
                    kotlin.math.abs(b.centerY - bandMean) <= maxOf(bandH * 0.72f, b.height * 0.72f) &&
                    cx >= loBound - pad && cx <= hiBound + pad
                ) {
                    selected.add(ci)
                }
            }
            if (selected.isEmpty()) continue
            val rowFrom = selected.minOrNull() ?: continue
            val rowToEx = (selected.maxOrNull() ?: continue) + 1
            rowSpans.add(
                RowSpan(
                    bandIdx = bandIdx,
                    from = rowFrom,
                    toExclusive = rowToEx,
                    directCount = bandHits.size,
                    centerY = bandMean,
                    selectedIndices = selected,
                    minHitX = loBound,
                    maxHitX = hiBound,
                    pathLenInBand = pathLenInBand
                )
            )
        }
        if (rowSpans.isEmpty()) return null
        // 检测页面分栏中缝（双栏 PDF）：使「左栏末行 -> 右栏首行」按先左栏后右栏的阅读顺序排列
        val spanCol: Map<Int, Int> = rowSpans.associate { sp ->
            val cx = boxes[sp.selectedIndices.first()].centerX
            sp.bandIdx to (if (splitX != null && cx > splitX) 1 else 0)
        }
        val orderedSpans = rowSpans.sortedWith(compareBy({ spanCol[it.bandIdx] ?: 0 }, { it.centerY }))

        // —— 第二步：保留笔画实际划过的所有连续相邻行（修复旧版只取 bestGroup 导致跨行后半段被丢弃的 bug）——
        // 行内横向跨度已按各自行带精确求交，斜跨多行也不会把未划区域拉通；过滤掉距离主线很远且命中极少的孤立噪点行。
        val sortedSpans = orderedSpans
        val anchorHits = sortedSpans.maxOf { it.directCount }
        val keptSpans = ArrayList<RowSpan>()
        for (sp in sortedSpans) {
            val isIsolatedNoise = sp.selectedIndices.size < 3 && sp.directCount <= maxOf(1, (anchorHits * 0.12f).toInt()) &&
                sortedSpans.any { other -> other !== sp && kotlin.math.abs(other.centerY - sp.centerY) > bandAvgH[sp.bandIdx] * 4.5f }
            // 斜向跨行/跨栏连线中途擦过无关行：若该行的带内笔迹停留长度很短（< 3.2 倍字高）且非整页首尾起止行，视为路过噪点剔除
            val isPassThrough = sp.pathLenInBand < bandAvgH[sp.bandIdx] * 3.2f && sp.directCount < 6 &&
                sortedSpans.size >= 2 && sp.bandIdx != sortedSpans.first().bandIdx && sp.bandIdx != sortedSpans.last().bandIdx
            // 阅读流换行校准：只要本行被同栏两条主划动行上下夹在中间，就属于用户跨行阅读的必经中间行，必须整行保留，
            // 绝不能因为斜向跨行时笔迹在该行停留距离短就把中间行删掉导致荧光断行
            val colList = sortedSpans.filter { (spanCol[it.bandIdx] ?: 0) == (spanCol[sp.bandIdx] ?: 0) }
            val strongMin = maxOf(3, (anchorHits * 0.3f).toInt())
            val hasStrongAbove = colList.any { it.centerY < sp.centerY - bandAvgH[sp.bandIdx] * 0.6f && it.directCount >= strongMin }
            val hasStrongBelow = colList.any { it.centerY > sp.centerY + bandAvgH[sp.bandIdx] * 0.6f && it.directCount >= strongMin }
            val betweenMainLines = hasStrongAbove && hasStrongBelow
            if (!isIsolatedNoise && (!isPassThrough || betweenMainLines)) keptSpans.add(sp)
        }
        if (keptSpans.isEmpty()) return null

        val allSelected = java.util.TreeSet<Int>()
        for (sp in keptSpans) allSelected.addAll(sp.selectedIndices)
        val rawFrom = allSelected.first()
        val rawToEx = allSelected.last() + 1
        if (rawFrom < 0 || rawToEx <= rawFrom) return null
        val from = rawFrom
        val to = rawToEx

        // 按视觉行（从上到下）每行生成 1 条连续包络矩形（保持 lineRects 数量为视觉行数，行间桥接由绘制层无缝连接）
        val rowGroups = LinkedHashMap<Int, MutableList<Int>>()
        for (sp in keptSpans) {
            val list = rowGroups.getOrPut(sp.bandIdx) { ArrayList() }
            for (idx in sp.selectedIndices) if (!list.contains(idx)) list.add(idx)
        }
        val lineRects = ArrayList<FloatArray>()
        for (list in rowGroups.values) {
            val orderedRow = list.sortedBy { boxes[it].left }
            val l = orderedRow.minOf { boxes[it].left }
            val r = orderedRow.maxOf { boxes[it].right }
            val t = orderedRow.minOf { boxes[it].top }
            val b = orderedRow.maxOf { boxes[it].bottom }
            if (r > l && b > t) lineRects.add(floatArrayOf(l, t, r, b))
        }
        if (lineRects.isEmpty()) return null
        return PureMatchResult(from, to, lineRects, ArrayList(allSelected))
    }


    /**
     * 纯数值分栏中缝检测：若页面水平中部存在贯穿多条视觉行的少字窄缝，返回中缝 X 坐标；否则返回 null（单栏）。
     */
    fun detectColumnSplitX(boxes: List<PtBox>): Float? =
        ReadingFlowCore.detectSeam(boxes, { it.left }, { it.right }, { it.centerY })

    /** 将 [from, to) 字符按视觉行合并矩形，并裁剪到用户笔画实际划过的水平范围，防止整行溢出。 */
    fun mergeLineRectsPt(boxes: List<PtBox>, from: Int, to: Int, strokePoints: List<FloatArray>, halfBrush: Float): List<FloatArray> {
        val f = from.coerceIn(0, boxes.size)
        val t = to.coerceIn(f, boxes.size)
        if (f >= t) return emptyList()

        val rows = ArrayList<MutableList<Int>>()
        var curRow = ArrayList<Int>()
        curRow.add(f)
        var lastY = boxes[f].centerY
        var lastH = boxes[f].height
        for (i in f + 1 until t) {
            val cy = boxes[i].centerY
            if (kotlin.math.abs(cy - lastY) <= min(lastH, boxes[i].height) * 0.65f) {
                curRow.add(i)
            } else {
                rows.add(curRow)
                curRow = ArrayList()
                curRow.add(i)
            }
            lastY = cy
            lastH = boxes[i].height
        }
        if (curRow.isNotEmpty()) rows.add(curRow)

        val out = ArrayList<FloatArray>()
        for (row in rows) {
            // 本行内，用户笔迹在该行 y 附近覆盖到的最小 x 与最大 x
            var minStrokeX = Float.MAX_VALUE
            var maxStrokeX = -Float.MAX_VALUE
            val rowCenterY = row.map { boxes[it].centerY }.average().toFloat()
            val rowHalfH = row.map { boxes[it].height }.maxOrNull() ?: 10f
            val yBand = rowHalfH * 0.9f + halfBrush

            for (p in strokePoints) {
                if (kotlin.math.abs(p[1] - rowCenterY) <= yBand) {
                    minStrokeX = min(minStrokeX, p[0] - halfBrush * 0.6f)
                    maxStrokeX = max(maxStrokeX, p[0] + halfBrush * 0.6f)
                }
            }
            for (seg in 0 until strokePoints.size - 1) {
                val ax = strokePoints[seg][0]
                val ay = strokePoints[seg][1]
                val bx = strokePoints[seg + 1][0]
                val by = strokePoints[seg + 1][1]
                // 线段与该行水平带的交叠区间
                val minSegY = min(ay, by)
                val maxSegY = max(ay, by)
                if (maxSegY >= rowCenterY - yBand && minSegY <= rowCenterY + yBand) {
                    val steps = 12
                    for (s in 0..steps) {
                        val tx = ax + (bx - ax) * (s.toFloat() / steps)
                        val ty = ay + (by - ay) * (s.toFloat() / steps)
                        if (kotlin.math.abs(ty - rowCenterY) <= yBand) {
                            minStrokeX = min(minStrokeX, tx - halfBrush * 0.5f)
                            maxStrokeX = max(maxStrokeX, tx + halfBrush * 0.5f)
                        }
                    }
                }
            }

            // 保留与笔迹水平覆盖有交集的字符（避免合并桥接进来的远端字符膨胀矩形）
            val kept = row.filter { idx ->
                val b = boxes[idx]
                if (minStrokeX == Float.MAX_VALUE) true
                else b.right >= minStrokeX - 2f && b.left <= maxStrokeX + 2f
            }
            if (kept.isEmpty()) continue
            val l = kept.minOf { boxes[it].left }
            val r = kept.maxOf { boxes[it].right }
            val top = kept.minOf { boxes[it].top }
            val bot = kept.maxOf { boxes[it].bottom }
            if (r > l && bot > top) out.add(floatArrayOf(l, top, r, bot))
        }
        return out
    }

    /** 字符中心必须落在线段两端之间（仅留 4% 端点余量防吸附邻字），且垂向距离 <= tol。 */
    private fun centerHitAlongSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float, tol: Float): Boolean {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-4f) return (px - ax) * (px - ax) + (py - ay) * (py - ay) <= tol * tol
        val len = kotlin.math.sqrt(lenSq)
        val proj = (px - ax) * dx + (py - ay) * dy
        val t = proj / lenSq
        if (t < -0.04f || t > 1.04f) return false
        val cx = ax + t * dx
        val cy = ay + t * dy
        val perpSq = (px - cx) * (px - cx) + (py - cy) * (py - cy)
        return perpSq <= tol * tol
    }

    private fun pointToSegmentDistSq(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6f) return (px - ax) * (px - ax) + (py - ay) * (py - ay)
        val t = ((px - ax) * dx + (py - ay) * dy) / lenSq
        val tc = t.coerceIn(0f, 1f)
        val cx = ax + tc * dx
        val cy = ay + tc * dy
        return (px - cx) * (px - cx) + (py - cy) * (py - cy)
    }

    /** 纯字符字符串的首尾空白修剪（便于单测验证下标精确性）。 */
    fun trimWhitespaceRange(text: String, from: Int, to: Int): Pair<Int, Int> {
        var s = from.coerceIn(0, text.length)
        var e = to.coerceIn(s, text.length)
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        return s to e
    }
}

object StrokeTextRecognizer {
    /** 把同一笔迹识别为选区：高亮矩形直接使用视觉行连续包络（同行内不漏窄字母 a），引用文字同步补齐乱序流中漏在区间外的选中字。 */
    fun prepare(pageText: PageTextModel) = StrokeTextCore.PageLayout(
        pageText.chars.map { PtBox(it.left, it.top, it.right, it.bottom) }, pageText.text
    )

    fun recognizeBlock(pageText: PageTextModel, strokePointsPt: List<PointF>, strokeWidthPt: Float,
                       layout: StrokeTextCore.PageLayout = prepare(pageText)): MatchBlock? {
        if (strokePointsPt.size < 2 || pageText.chars.isEmpty()) return null
        val pts = strokePointsPt.map { floatArrayOf(it.x, it.y) }
        val core = StrokeTextCore.recognizePrepared(layout, pts, strokeWidthPt) ?: return null
        val (s, e) = StrokeTextCore.trimWhitespaceRange(pageText.text, core.fromIndex, core.toIndexExclusive)
        if (s >= e) return null

        // 按视觉行阅读顺序组织选中文字并做自动换行拼接（英文断词去连字符、拉丁词间补空格、中文无缝衔接）
        val visualLines = ReadingFlowCore.buildVisualLinesText(pageText.chars, core.orderedIndices, s, e, layout.splitX)
        val quoted: String = if (visualLines.isNotEmpty()) {
            ReadingFlowCore.joinWrappedLines(visualLines)
        } else {
            pageText.textOfRange(s, e)
        }
        if (quoted.isBlank()) return null

        val rects: List<RectF> = core.lineRects
            .filter { it.size >= 4 && it[2] > it[0] && it[3] > it[1] }
            .map { RectF(it[0], it[1], it[2], it[3]) }
        val prefix = pageText.text.take(s).takeLast(24)
        val suffix = pageText.text.drop(e).take(24)
        return MatchBlock(
            fromIndex = s,
            toIndexExclusive = e,
            quotedText = quoted,
            rectsPt = rects,
            prefix = prefix,
            suffix = suffix,
            wholeLines = core.wholeLines
        )
    }
}
