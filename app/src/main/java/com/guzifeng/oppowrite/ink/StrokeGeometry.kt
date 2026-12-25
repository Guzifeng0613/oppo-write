package com.guzifeng.oppowrite.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 纯 Kotlin 二维点：JVM 单测无需依赖 android.graphics.PointF。 */
data class Pt2(val x: Float, val y: Float)

/**
 * 圆珠笔、橡皮与形状识别共用的纯数值几何核心。
 * 所有输入坐标单位与调用方一致（InkPadView 中统一为页面 pt）。
 */
object StrokeGeometry {
    fun distance(a: Pt2, b: Pt2): Float = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat()

    fun pointSegmentDistance(p: Pt2, a: Pt2, b: Pt2): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 <= 1e-8f) return distance(p, a)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
        return distance(p, Pt2(a.x + t * dx, a.y + t * dy))
    }

    fun polylineLength(points: List<Pt2>, closed: Boolean = false): Float {
        if (points.size < 2) return 0f
        var sum = 0f
        for (i in 0 until points.size - 1) sum += distance(points[i], points[i + 1])
        if (closed) sum += distance(points.last(), points.first())
        return sum
    }

    private fun cross(a: Pt2, b: Pt2, c: Pt2): Float =
        (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

    private fun onSegment(a: Pt2, b: Pt2, p: Pt2): Boolean =
        p.x >= min(a.x, b.x) - 1e-5f && p.x <= max(a.x, b.x) + 1e-5f &&
            p.y >= min(a.y, b.y) - 1e-5f && p.y <= max(a.y, b.y) + 1e-5f

    fun segmentsIntersect(a: Pt2, b: Pt2, c: Pt2, d: Pt2): Boolean {
        val d1 = cross(a, b, c)
        val d2 = cross(a, b, d)
        val d3 = cross(c, d, a)
        val d4 = cross(c, d, b)
        if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
            ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))
        ) return true
        if (abs(d1) <= 1e-5f && onSegment(a, b, c)) return true
        if (abs(d2) <= 1e-5f && onSegment(a, b, d)) return true
        if (abs(d3) <= 1e-5f && onSegment(c, d, a)) return true
        if (abs(d4) <= 1e-5f && onSegment(c, d, b)) return true
        return false
    }

    fun segmentSegmentDistance(a: Pt2, b: Pt2, c: Pt2, d: Pt2): Float {
        if (segmentsIntersect(a, b, c, d)) return 0f
        return min(
            min(pointSegmentDistance(a, c, d), pointSegmentDistance(b, c, d)),
            min(pointSegmentDistance(c, a, b), pointSegmentDistance(d, a, b))
        )
    }

    /** 判断笔迹（线段集合或单点）是否与从 [eraserFrom] 到 [eraserTo] 的橡皮圆胶囊相交。 */
    fun isStrokeErased(
        strokePoints: List<Pt2>,
        eraserFrom: Pt2,
        eraserTo: Pt2,
        radiusPt: Float,
        includeHalfStrokeWidthPt: Float = 0f
    ): Boolean {
        if (strokePoints.isEmpty()) return false
        val limit = (radiusPt + includeHalfStrokeWidthPt).coerceAtLeast(0f)
        if (strokePoints.size == 1) {
            return pointSegmentDistance(strokePoints[0], eraserFrom, eraserTo) <= limit
        }
        for (i in 0 until strokePoints.size - 1) {
            if (segmentSegmentDistance(strokePoints[i], strokePoints[i + 1], eraserFrom, eraserTo) <= limit) {
                return true
            }
        }
        return false
    }

    /** 非递归 Ramer-Douglas-Peucker 抽稀，保留首尾点。 */
    fun simplifyRdp(points: List<Pt2>, epsilon: Float): List<Pt2> {
        if (points.size <= 2) return points.toList()
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val eps = epsilon.coerceAtLeast(0f)
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (start, end) = stack.removeLast()
            if (end <= start + 1) continue
            var maxDist = -1f
            var farthest = -1
            for (i in (start + 1) until end) {
                val d = pointSegmentDistance(points[i], points[start], points[end])
                if (d > maxDist) {
                    maxDist = d
                    farthest = i
                }
            }
            if (farthest > start && maxDist > eps) {
                keep[farthest] = true
                stack.addLast(start to farthest)
                stack.addLast(farthest to end)
            }
        }
        return points.filterIndexed { index, _ -> keep[index] }
    }

    /**
     * 直线拟合：跨度必须大于 [minSpanPt]，点到首尾弦的 RMS 与最大偏差足够小，且轨迹不来回折返。
     * 返回首尾两点构成的精确直线；非直线返回 null。
     */
    fun fitStraightLine(
        points: List<Pt2>,
        minSpanPt: Float = 30f,
        maxRmsRatio: Float = 0.035f,
        maxDeviationRatio: Float = 0.09f
    ): List<Pt2>? {
        if (points.size < 2) return null
        val first = points.first()
        val last = points.last()
        val chord = distance(first, last)
        if (chord <= minSpanPt || !chord.isFinite()) return null
        var sumSq = 0.0
        var maxDev = 0f
        for (p in points) {
            val d = pointSegmentDistance(p, first, last)
            sumSq += d.toDouble() * d.toDouble()
            if (d > maxDev) maxDev = d
        }
        val rms = sqrt(sumSq / points.size).toFloat()
        val lengthRatio = polylineLength(points) / chord
        if (rms > chord * maxRmsRatio || maxDev > chord * maxDeviationRatio || lengthRatio > 1.15f) {
            return null
        }
        return listOf(first, last)
    }

    /** 最小二乘（Kasa，去均值数值稳定版）拟合圆，返回 Triple(cx, cy, radius)。 */
    fun fitCircleLeastSquares(points: List<Pt2>): Triple<Float, Float, Float>? {
        if (points.size < 6) return null
        var meanX = 0.0
        var meanY = 0.0
        for (p in points) {
            meanX += p.x
            meanY += p.y
        }
        meanX /= points.size
        meanY /= points.size
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        var sxz = 0.0
        var syz = 0.0
        for (p in points) {
            val x = p.x - meanX
            val y = p.y - meanY
            val z = x * x + y * y
            sxx += x * x
            syy += y * y
            sxy += x * y
            sxz += x * z
            syz += y * z
        }
        val a11 = 2.0 * sxx
        val a12 = 2.0 * sxy
        val a22 = 2.0 * syy
        val det = a11 * a22 - a12 * a12
        if (abs(det) < 1e-6) return null
        val localCx = (sxz * a22 - syz * a12) / det
        val localCy = (a11 * syz - a12 * sxz) / det
        val cx = localCx + meanX
        val cy = localCy + meanY
        if (!cx.isFinite() || !cy.isFinite()) return null
        var sumR = 0.0
        for (p in points) sumR += hypot((p.x - cx).toDouble(), (p.y - cy).toDouble())
        val radius = (sumR / points.size).toFloat()
        if (!radius.isFinite() || radius <= 0f) return null
        return Triple(cx.toFloat(), cy.toFloat(), radius)
    }

    /** 闭合圆识别：闭环程度、角度覆盖、长短轴比例与最小二乘半径残差共同约束。 */
    fun fitCircle(points: List<Pt2>, minDiameterPt: Float = 20f): Triple<Float, Float, Float>? {
        if (points.size < 12) return null
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in points) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        val width = maxX - minX
        val height = maxY - minY
        if (min(width, height) < minDiameterPt || width <= 0f || height <= 0f) return null
        val aspect = min(width, height) / max(width, height)
        if (aspect < 0.78f) return null

        val fit = fitCircleLeastSquares(points) ?: return null
        val (cx, cy, radius) = fit
        if (radius * 2f < minDiameterPt) return null
        val gap = distance(points.first(), points.last())
        if (gap / (2f * radius) > 0.22f) return null

        var signedSweep = 0.0
        var previousAngle = atan2((points[0].y - cy).toDouble(), (points[0].x - cx).toDouble())
        var radialSqSum = 0.0
        var radialAbsSum = 0.0
        var maxRadialRel = 0f
        for ((index, p) in points.withIndex()) {
            val angle = atan2((p.y - cy).toDouble(), (p.x - cx).toDouble())
            if (index > 0) {
                var delta = angle - previousAngle
                while (delta > PI) delta -= 2.0 * PI
                while (delta < -PI) delta += 2.0 * PI
                signedSweep += delta
            }
            previousAngle = angle
            val rel = abs(hypot((p.x - cx).toDouble(), (p.y - cy).toDouble()) - radius) / radius
            radialSqSum += rel * rel
            radialAbsSum += rel
            if (rel.toFloat() > maxRadialRel) maxRadialRel = rel.toFloat()
        }
        val rmsRel = sqrt(radialSqSum / points.size)
        val meanRel = radialAbsSum / points.size
        if (abs(signedSweep) < 4.7) return null
        if (rmsRel > 0.10 || meanRel > 0.08 || maxRadialRel > 0.28f) return null
        return Triple(cx, cy, radius)
    }

    /** 72 段闭合圆采样点（73 点，末点回到起点，便于直接作为封闭折线绘制）。 */
    fun buildCirclePoints(centerX: Float, centerY: Float, radius: Float, segments: Int = 72): List<Pt2> {
        val n = segments.coerceAtLeast(8)
        return (0..n).map { i ->
            val angle = 2.0 * PI * i / n
            Pt2((centerX + radius * cos(angle)).toFloat(), (centerY + radius * sin(angle)).toFloat())
        }
    }
}
