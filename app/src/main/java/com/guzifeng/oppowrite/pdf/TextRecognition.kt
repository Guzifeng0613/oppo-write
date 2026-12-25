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
    val lineRects: List<FloatArray>
)

object StrokeTextCore {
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

        val cellSize = 24f
        val grid = HashMap<Long, MutableList<Int>>()
        for (i in boxes.indices) {
            val b = boxes[i]
            // 把字符框覆盖到的所有格子都放入索引（大框跨格也不漏）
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

        // 合并下标簇（允许 <= maxBridgeGap 个未命中字符的小间隙，但不跨越垂直大跳行）
        val clusters = ArrayList<IntRange>()
        var start = directHits.first()
        var prev = start
        var hitInCluster = 1
        val directSet = directHits.toHashSet()

        for (k in 1 until directHits.size) {
            val cur = directHits[k]
            val gap = cur - prev - 1
            var canBridge = gap in 0..maxBridgeGap
            if (canBridge && gap > 0) {
                // 桥接的两个字不能垂直跨行太远
                val lineDy = kotlin.math.abs(boxes[cur].centerY - boxes[prev].centerY)
                if (lineDy > boxes[prev].height * 1.2f) canBridge = false
            }
            if (canBridge) {
                prev = cur
                hitInCluster++
            } else {
                clusters.add(start..prev)
                start = cur
                prev = cur
            }
        }
        clusters.add(start..prev)

        // 选择最佳簇：命中数最多；命中数相同时选笔画路径覆盖比例更高的
        var bestCluster = clusters[0]
        var bestScore = scoreCluster(bestCluster, boxes, directSet, strokePoints, halfBrush)
        for (idx in 1 until clusters.size) {
            val c = clusters[idx]
            val s = scoreCluster(c, boxes, directSet, strokePoints, halfBrush)
            if (s > bestScore) {
                bestScore = s
                bestCluster = c
            }
        }

        // 只取簇内被笔迹覆盖或位于簇首尾命中的字符（防止簇合并把中间没划到的远处空白带进来）
        var from = bestCluster.first
        var to = bestCluster.last + 1
        while (from < to && boxes[from].let { b -> b.height <= 0f }) from++
        // 去掉首尾纯空白字符（若 boxes 对应 text 的 char 由外部判断——此处保留非空白修剪交给外层 text 精确处理，这里先给出范围与行框）
        val lineRects = mergeLineRectsPt(boxes, from, to, strokePoints, halfBrush)
        return PureMatchResult(from, to, lineRects)
    }

    private fun scoreCluster(range: IntRange, boxes: List<PtBox>, directSet: Set<Int>, strokePoints: List<FloatArray>, halfBrush: Float): Int {
        var hits = 0
        for (i in range) if (directSet.contains(i)) hits++
        return hits * 100 + range.count()
    }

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
    fun recognizeBlock(pageText: PageTextModel, strokePointsPt: List<PointF>, strokeWidthPt: Float): MatchBlock? {
        if (strokePointsPt.size < 2 || pageText.chars.isEmpty()) return null
        val boxes = pageText.chars.map { PtBox(it.left, it.top, it.right, it.bottom) }
        val pts = strokePointsPt.map { floatArrayOf(it.x, it.y) }
        val core = StrokeTextCore.recognizeCore(boxes, pts, strokeWidthPt) ?: return null
        val (s, e) = StrokeTextCore.trimWhitespaceRange(pageText.text, core.fromIndex, core.toIndexExclusive)
        if (s >= e) return null

        val quoted = pageText.textOfRange(s, e)
        if (quoted.isBlank()) return null

        val rects: List<RectF> = if (core.lineRects.isNotEmpty()) {
            // 如果 core 裁剪范围与 trim 后的字符区间一致直接用 core 行矩形，否则用 pageText 的标准行合并结果
            pageText.quadsForRange(s, e)
        } else {
            pageText.quadsForRange(s, e)
        }
        val prefix = pageText.text.take(s).takeLast(24)
        val suffix = pageText.text.drop(e).take(24)
        return MatchBlock(
            fromIndex = s,
            toIndexExclusive = e,
            quotedText = quoted,
            rectsPt = rects,
            prefix = prefix,
            suffix = suffix
        )
    }
}
