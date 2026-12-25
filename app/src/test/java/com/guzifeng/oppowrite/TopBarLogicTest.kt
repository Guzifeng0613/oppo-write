package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.data.ToolMode
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TopBarLogicTest {
    @Test
    fun topBarSourceHasRequiredMacStructure() {
        val candidates = listOf(
            File("app/src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderTopBarView.kt"),
            File("src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderTopBarView.kt")
        )
        val f = candidates.firstOrNull { it.exists() } ?: return
        val src = f.readText()
        assertTrue(src.contains("LIGHT_RED") && src.contains("LIGHT_YELLOW") && src.contains("LIGHT_GREEN"))
        assertTrue(src.contains("onLightClose") && src.contains("onLightMinimize") && src.contains("onLightFullscreen"))
        assertTrue(src.contains("钢笔") && src.contains("荧光笔") && src.contains("翻译") && src.contains("设置"))
        assertTrue(src.contains("选择"))
        assertTrue(!src.contains("☰ 文献"))
        assertTrue(ToolMode.entries.contains(ToolMode.HIGHLIGHT))
    }
}
