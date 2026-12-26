package com.guzifeng.oppowrite.pdf

import android.graphics.RectF
import com.guzifeng.oppowrite.data.CharBox

/**
 * 阅读流向核心：负责跨行/跨栏自动换行文本拼接，以及预览灰线与荧光色带之间的行间无缝桥接计算。
 * 所有几何计算均为纯数值核心（另提供不依赖 RectF/CharBox 的纯 FloatArray 重载供 JVM 精确单测）。
 */
object ReadingFlowCore {

    /** 判断字符是否属于 CJK（中日韩）字符（换行拼接时 CJK 之间不加空格）。 */
    fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x2E80..0x9FFF) || (code in 0xF900..0xFAFF) || (code in 0xAC00..0xD7AF) || (code in 0x3000..0x303F) || (code in 0xFF00..0xFFEF)
    }

    private fun isLatinWordChar(ch: Char): Boolean = ch.isLetterOrDigit() && ch.code < 0x2E80

    /**
     * 把视觉行文本列表按阅读顺序自动换行拼接成一段连续可翻译文本：
     * - 英文行尾断词连字符还原："trans-" + "lation" -> "translation"；
     * - 两侧都是拉丁字母/数字时跨行补空格，避免粘连成生造词；
     * - 中文/中日韩字符之间直接无缝衔接（不加多余空格）；
     * - 已有空白压缩为单个空格。
     */
    fun joinWrappedLines(lines: List<String>): String {
        val cleanLines = lines.map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }
        if (cleanLines.isEmpty()) return ""
        val sb = StringBuilder(cleanLines.first())
        for (i in 1 until cleanLines.size) {
            val next = cleanLines[i]
            val lastCh = sb.lastOrNull()
            if (lastCh == null) { sb.append(next); continue }
            val nextCh = next.first()
            if (lastCh == '-' && nextCh.isLowerCase() && sb.length >= 2 && sb[sb.length - 2].isLetter()) {
                // 英文单词断行连字符：去掉 '-' 直接接上后半截单词
                sb.deleteCharAt(sb.length - 1)
                sb.append(next)
            } else if (lastCh == '-' && isCjk(nextCh)) {
                sb.append(next)
            } else if (isLatinWordChar(lastCh) && isLatinWordChar(nextCh)) {
                sb.append(' ').append(next)
            } else {
                sb.append(next)
            }
        }
        return sb.toString().trim()
    }

    /**
     * 纯数值行间桥接矩形计算：输入每行矩形 [l, t, r, b] 与是否允许连接到下一条的标记 connectFlags（长度 = rows.size - 1）。
     * 只在行间垂直缝隙内生成桥接矩形（不遮挡字本身），并把两端各外延 0.8pt 与上下行色带重叠以消除圆角白缝。
     */
    fun bridgeRectsPure(rows: List<FloatArray>, connectFlags: List<Boolean>): List<FloatArray> {
        if (rows.size < 2 || connectFlags.isEmpty()) return emptyList()
        val out = ArrayList<FloatArray>()
        for (i in 0 until rows.size - 1) {
            if (connectFlags.getOrElse(i) { false } != true) continue
            val a = rows[i]
            val b = rows[i + 1]
            val avgH = (((a[3] - a[1]) + (b[3] - b[1])) * 0.5f).coerceAtLeast(4f)
            val gap = b[1] - a[3]
            if (gap < -avgH * 0.35f || gap > avgH * 1.05f) continue
            // 排除跨栏远距：两行横向完全分离（下一条整体在上一行右侧很远处）
            if (b[0] - a[2] > avgH * 2.5f) continue
            // 左边界差由同栏判定与 b.left - a.right 控制，正常整行跨行换行左边界差可达半页宽，不能用 16 倍字高一刀切

            val overlapL = maxOf(a[0], b[0])
            val overlapR = minOf(a[2], b[2])
            val bl: Float
            val br: Float
            if (overlapR - overlapL >= avgH * 1.5f) {
                bl = overlapL; br = overlapR
            } else {
                // 阶梯形首尾相接：取靠内侧的一小段过渡桥，宽度约 4 倍字高
                val inner = if (a[0] < b[0]) minOf(a[2], b[2]) else maxOf(a[0], b[0])
                val w = avgH * 3.2f
                bl = (inner - w * 0.5f).coerceAtLeast(minOf(a[0], b[0]))
                br = bl + w
            }
            out.add(floatArrayOf(bl, minOf(a[3], b[1]) - 0.8f, maxOf(bl + 1f, br), maxOf(a[3], b[1]) + 0.8f))
        }
        return out
    }

    /**
     * 根据一组荧光行包络与页面字符框，计算视觉相邻且阅读流上紧邻（未跳整行、非同栏远跨栏）的行间桥接矩形。
     * 对旧数据和新划选均生效，无需改动数据库 quads 结构。
     */
    fun bridgeRectsForQuads(quads: List<RectF>, chars: List<CharBox>): List<RectF> {
        val rowBoxes = quads.map { floatArrayOf(it.left, it.top, it.right, it.bottom) }
        val charBoxes = chars.map { floatArrayOf(it.left, it.top, it.right, it.bottom, it.index.toFloat()) }
        return bridgeRectsForRowBoxes(rowBoxes, charBoxes).map { RectF(it[0], it[1], it[2], it[3]) }
    }

    /** 纯数值实现（供 JVM 单测直接验证，避开 RectF stripped stub）：chars 每项 [l, t, r, b, index] */
    fun bridgeRectsForRowBoxes(rowBoxes: List<FloatArray>, charBoxes: List<FloatArray>): List<FloatArray> {
        val ordered = rowBoxes.filter { it.size >= 4 && (it[2] - it[0]) > 0.5f && (it[3] - it[1]) > 0.5f }
        if (ordered.size < 2) return emptyList()
        val rows = ordered.map { floatArrayOf(it[0], it[1], it[2], it[3]) }
        val avgH = rows.map { (it[3] - it[1]).coerceAtLeast(4f) }.average().toFloat()
        val flags = ArrayList<Boolean>(rows.size - 1)
        for (i in 0 until rows.size - 1) {
            val a = rows[i]; val b = rows[i + 1]
            val verticalGap = b[1] - a[3]
            val isAdjacentLine = verticalGap <= avgH * 0.95f && verticalGap >= -avgH * 0.4f
            val ya = (a[1] + a[3]) * 0.5f; val yb = (b[1] + b[3]) * 0.5f
            val dyOk = (yb - ya) >= -avgH * 0.4f && (yb - ya) <= avgH * 1.85f
            // 跨栏护栏：「下一行起点严格在上一行末端右侧」才是向右跨栏/跨块；正常同栏换行折返时下一行左页边起点必然小于上行末端 X，
            // 绝不能把折返产生的水平错位误判成跨栏而拒绝连接！若页面有双栏中缝 splitX，则直接以是否跨越中缝为准。
            val splitX = detectSeamXFromFloatBoxes(charBoxes)
            val aMidX = (a[0] + a[2]) * 0.5f
            val bMidX = (b[0] + b[2]) * 0.5f
            val sameColumnFlow = if (splitX != null) {
                (aMidX < splitX) == (bMidX < splitX) && b[0] - a[2] <= avgH * 3.5f
            } else {
                b[0] - a[2] <= avgH * 1.2f
            }
            var orderClose = true
            if (charBoxes.isNotEmpty()) {
                var lastInA = -1; var firstInB = -1
                for (c in charBoxes) {
                    val cx = (c[0] + c[2]) * 0.5f; val cy = (c[1] + c[3]) * 0.5f
                    val idx = c[4].toInt()
                    if (idx >= 0) {
                        if (cy in (a[1] - 1f)..(a[3] + 1f) && cx in (a[0] - 1f)..(a[2] + 1f)) lastInA = maxOf(lastInA, idx)
                        if (cy in (b[1] - 1f)..(b[3] + 1f) && cx in (b[0] - 1f)..(b[2] + 1f) && firstInB < 0) firstInB = idx
                    }
                }
                if (lastInA >= 0 && firstInB >= 0 && firstInB - lastInA > 120) {
                    orderClose = false
                }
            }
            flags.add(isAdjacentLine && dyOk && orderClose && sameColumnFlow)
        }
        return bridgeRectsPure(rows, flags)
    }

    /** 按视觉行对 [from, to) 内的字符进行阅读顺序分组并提取行文本（供 recognizeBlock 自动换行拼接）。 */
    fun buildVisualLinesText(chars: List<CharBox>, orderedIndices: List<Int>, fallbackFrom: Int, fallbackTo: Int): List<String> {
        val idxSet = if (orderedIndices.isNotEmpty()) orderedIndices.filter { it in chars.indices }.distinct().sorted() else (fallbackFrom until fallbackTo).filter { it in chars.indices }
        if (idxSet.isEmpty()) return emptyList()
        data class LineEntry(val cy: Float, val x: Float, val ch: Char)
        val lines = ArrayList<MutableList<LineEntry>>()
        val meanYs = ArrayList<Float>()
        val orderedByPos = idxSet.sortedWith(compareBy({ (chars[it].top + chars[it].bottom) * 0.5f }, { chars[it].left }, { it }))
        for (i in orderedByPos) {
            val c = chars[i]
            val cy = (c.top + c.bottom) * 0.5f
            val h = (c.bottom - c.top).coerceAtLeast(1f)
            var target = -1
            for (r in lines.indices.reversed()) {
                val tol = maxOf(h * 0.55f, 3f)
                if (kotlin.math.abs(cy - meanYs[r]) <= tol) { target = r; break }
                if (cy - meanYs[r] > tol + 10f) break
            }
            if (target >= 0) {
                lines[target].add(LineEntry(cy, c.left, c.ch))
                val n = lines[target].size
                meanYs[target] = (meanYs[target] * (n - 1) + cy) / n
            } else {
                lines.add(mutableListOf(LineEntry(cy, c.left, c.ch)))
                meanYs.add(cy)
            }
        }
        val rowsMinX = lines.map { l -> l.minOf { it.x } }
        val rowsMaxX = lines.map { l -> l.maxOf { it.x } }
        // 用「真实栏间隙（gutter）」判定双栏：只有当存在一条所有行都不横跨、且左右两侧行分别完全位于其两侧的宽间隙时才分栏。
        // 修复旧版用选中区自身中点+短行比例导致「只划右栏时右栏段落末行短行被误判成第二栏排到最后」的语序颠倒 Bug。
        val colAssignment = IntArray(lines.size) { 0 }
        val leftGroup = lines.indices.filter { r -> lines[r].isNotEmpty() }
        if (leftGroup.size >= 2) {
            val sortedMinX = leftGroup.map { rowsMinX[it] }.sorted()
            var bestGutterW = 0f
            var bestSplit = Float.NaN
            var leftMaxX = 0f
            var rightMinX = 0f
            for (k in 0 until sortedMinX.size - 1) {
                val split = (sortedMinX[k] + sortedMinX[k + 1]) * 0.5f
                val lSide = leftGroup.filter { rowsMinX[it] < split }
                val rSide = leftGroup.filter { rowsMinX[it] >= split }
                if (lSide.isEmpty() || rSide.isEmpty()) continue
                val lMaxX = lSide.maxOf { rowsMaxX[it] }
                val rMinX = rSide.minOf { rowsMinX[it] }
                val gutter = rMinX - lMaxX
                if (gutter > bestGutterW) {
                    bestGutterW = gutter
                    bestSplit = split
                    leftMaxX = lMaxX
                    rightMinX = rMinX
                }
            }
            // 至少 12pt 净栏间隙，且左栏行确实存在、右栏行确实存在，且没有任何一行横跨该间隙
            if (!bestSplit.isNaN() && bestGutterW >= 12f && leftMaxX < rightMinX - 10f) {
                for (r in leftGroup) {
                    if (rowsMaxX[r] <= leftMaxX + 1f) colAssignment[r] = 0
                    else if (rowsMinX[r] >= rightMinX - 1f) colAssignment[r] = 1
                    else { colAssignment[0] = -99 } // 有跨栏行则放弃分列（标记特殊哨兵在下方检查）
                }
                if (colAssignment.contains(-99)) {
                    for (i in colAssignment.indices) colAssignment[i] = 0
                }
            }
        }
        return lines.indices.sortedWith(compareBy({ colAssignment[it] }, { meanYs[it] }, { rowsMinX[it] })).map { r ->
            val rowChars = lines[r].sortedBy { it.x }.map { it.ch.toString() }.joinToString("").replace(Regex("\\s+"), " ").trim()
            rowChars
        }.filter { it.isNotEmpty() }
    }

    /** 从纯数值字符框估算双栏中缝 X（无足够双栏证据时返回 null），用于区分同栏换行折返与跨栏跳转。 */
    fun detectSeamXFromFloatBoxes(charBoxes: List<FloatArray>): Float? {
        val valid = charBoxes.filter { it.size >= 4 && it[2] > it[0] && it[3] > it[1] }
        if (valid.size < 40) return null
        val minL = valid.minOf { it[0] }
        val maxR = valid.maxOf { it[2] }
        val span = maxR - minL
        if (span < 200f) return null
        for (frac in 36..64 step 2) {
            val x = minL + span * (frac * 0.01f)
            val bandHalf = span * 0.025f
            val nearCount = valid.count { val cx = (it[0] + it[2]) * 0.5f; cx in (x - bandHalf)..(x + bandHalf) }
            val leftCount = valid.count { it[2] < x - bandHalf }
            val rightCount = valid.count { it[0] > x + bandHalf }
            if (leftCount >= 20 && rightCount >= 20 && nearCount <= (leftCount + rightCount) * 0.04f) return x
        }
        return null
    }

    /**
     * 阅读流向桥接带（斜向梯形四边形，每项 8 个坐标 [x0,y0, x1,y1, x2,y2, x3,y3]）：
     * 顺着阅读习惯把上一行选区的衔接端直接连到下一行选区的起点，形成一条连续折向下一行的荧光/预览带，绝不悬空错位。
     */
    fun flowBridgePolysForRowBoxes(rows: List<FloatArray>, charBoxes: List<FloatArray>): List<FloatArray> {
        if (rows.size < 2) return emptyList()
        val clean = rows.filter { it.size >= 4 && (it[2] - it[0]) > 0.5f && (it[3] - it[1]) > 0.5f }
        if (clean.size != rows.size) return emptyList()
        val flags = bridgeFlagsInternal(clean, charBoxes)
        return flowBridgePolygonsPure(clean, flags)
    }

    /** 纯数值多边形生成（供 JVM 单测精确验证，不依赖 RectF/Path）。 */
    fun flowBridgePolygonsPure(rows: List<FloatArray>, connectFlags: List<Boolean>): List<FloatArray> {
        if (rows.size < 2 || connectFlags.isEmpty()) return emptyList()
        val out = ArrayList<FloatArray>()
        for (i in 0 until rows.size - 1) {
            if (connectFlags.getOrElse(i) { false } != true) continue
            val a = rows[i]; val b = rows[i + 1]
            val avgH = (((a[3] - a[1]) + (b[3] - b[1])) * 0.5f).coerceAtLeast(4f)
            val verticalGap = b[1] - a[3]
            if (verticalGap < -avgH * 0.4f || verticalGap > avgH * 1.05f) continue

            val overlapL = maxOf(a[0], b[0])
            val overlapR = minOf(a[2], b[2])
            val bandW = avgH * 0.88f
            val hw = bandW * 0.5f
            val ux: Float
            val lx: Float
            if (overlapR - overlapL >= bandW * 1.3f) {
                val mid = (overlapL + overlapR) * 0.5f
                ux = mid; lx = mid
            } else {
                // 跨行折返：上一行尾端（偏右）顺延衔接下一行行首（偏左）；若方向相反则连接另一内端
                if (b[0] <= a[0]) {
                    ux = a[2] - hw * 0.6f
                    lx = b[0] + hw * 0.6f
                } else {
                    ux = a[0] + hw * 0.6f
                    lx = b[2] - hw * 0.6f
                }
            }
            val yTop = minOf(a[3], b[3]) - avgH * 0.2f
            val yBot = maxOf(a[1], b[1]) + avgH * 0.2f
            if (yBot <= yTop) continue
            out.add(floatArrayOf(ux - hw, yTop, ux + hw, yTop, lx + hw, yBot, lx - hw, yBot))
        }
        return out
    }

    /** 与 bridgeRectsForRowBoxes 完全一致的 flags 计算核心。 */
    private fun bridgeFlagsInternal(rows: List<FloatArray>, charBoxes: List<FloatArray>): List<Boolean> {
        val avgH = rows.map { (it[3] - it[1]).coerceAtLeast(4f) }.average().toFloat()
        val flags = ArrayList<Boolean>(maxOf(0, rows.size - 1))
        val splitX = detectSeamXFromFloatBoxes(charBoxes)
        for (i in 0 until rows.size - 1) {
            val a = rows[i]; val b = rows[i + 1]
            val verticalGap = b[1] - a[3]
            val isAdjacentLine = verticalGap <= avgH * 0.95f && verticalGap >= -avgH * 0.4f
            val ya = (a[1] + a[3]) * 0.5f; val yb = (b[1] + b[3]) * 0.5f
            val dyOk = (yb - ya) >= -avgH * 0.4f && (yb - ya) <= avgH * 1.85f
            val aMidX = (a[0] + a[2]) * 0.5f
            val bMidX = (b[0] + b[2]) * 0.5f
            val sameColumnFlow = if (splitX != null) {
                (aMidX < splitX) == (bMidX < splitX) && b[0] - a[2] <= avgH * 3.5f
            } else {
                b[0] - a[2] <= avgH * 1.2f
            }
            var orderClose = true
            if (charBoxes.isNotEmpty()) {
                var lastInA = -1; var firstInB = -1
                for (c in charBoxes) {
                    if (c.size < 5) continue
                    val cx = (c[0] + c[2]) * 0.5f; val cy = (c[1] + c[3]) * 0.5f
                    val idx = c[4].toInt()
                    if (idx >= 0) {
                        if (cy in (a[1] - 1f)..(a[3] + 1f) && cx in (a[0] - 1f)..(a[2] + 1f)) lastInA = maxOf(lastInA, idx)
                        if (cy in (b[1] - 1f)..(b[3] + 1f) && cx in (b[0] - 1f)..(b[2] + 1f) && firstInB < 0) firstInB = idx
                    }
                }
                if (lastInA >= 0 && firstInB >= 0 && firstInB - lastInA > 120) orderClose = false
            }
            flags.add(isAdjacentLine && dyOk && orderClose && sameColumnFlow)
        }
        return flags
    }
}
