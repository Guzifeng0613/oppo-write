package com.guzifeng.oppowrite.ui

import android.content.Context
import android.widget.FrameLayout
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.ToolMode

/** 单页 PDF 组合视图（由主 agent 集成，子 agent 禁止修改）。 */
class PdfPageView(context: Context) : FrameLayout(context)
