package com.guzifeng.oppowrite.pdf

import android.graphics.PointF
import com.guzifeng.oppowrite.data.MatchBlock
import com.guzifeng.oppowrite.data.PageTextModel

/** 手写笔迹覆盖文字块识别（由 feat/pdf-engine 实现）。 */
object StrokeTextRecognizer {
    fun recognizeBlock(pageText: PageTextModel, strokePointsPt: List<PointF>, strokeWidthPt: Float): MatchBlock? = null
}
