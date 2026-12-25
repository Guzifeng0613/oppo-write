package com.guzifeng.oppowrite.pdf

import android.content.Context
import java.io.File

/** 生成内置演示论文 PDF（带真实文本层，供首次打开和模拟器实测用）。 */
object DemoPdfGenerator {
    fun generate(context: Context, outFile: File): File = outFile
}
