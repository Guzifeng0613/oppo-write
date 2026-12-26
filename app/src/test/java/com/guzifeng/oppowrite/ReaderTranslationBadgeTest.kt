package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.ui.TranslationBadgeLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReaderTranslationBadgeTest {

    @Test
    fun engineToggleSwitchesBetweenQwenMtAndLocalHyMt() {
        assertEquals("混元本地", TranslationBadgeLogic.engineToggleTarget("Qwen-MT"))
        assertEquals("Qwen-MT", TranslationBadgeLogic.engineToggleTarget("混元本地"))
    }

    @Test
    fun badgeLabelsShowStreamingAndHeaderTitleMatchesEngineKind() {
        assertEquals("Qwen-MT · 翻译中", TranslationBadgeLogic.badgeLabel("Qwen-MT", true))
        assertEquals("混元本地", TranslationBadgeLogic.badgeLabel("混元本地", false))
        assertEquals("在线翻译", TranslationBadgeLogic.headerTitle("Qwen-MT"))
        assertEquals("本地翻译", TranslationBadgeLogic.headerTitle("混元本地"))
    }

    @Test
    fun translationPaneKeepsNativeViewAndExtendsSettingsErrorAndRetryAffordances() {
        val f = listOf(
            File("src/main/java/com/guzifeng/oppowrite/ui/ReaderInspector.kt"),
            File("app/src/main/java/com/guzifeng/oppowrite/ui/ReaderInspector.kt")
        ).first { it.exists() }
        val src = f.readText()
        assertTrue(src.contains("fun show(original: String, translated: String, label: String)"))
        assertTrue(src.contains("fun clear()"))
        assertTrue(src.contains("fun showError("))
        assertTrue(src.contains("fun updateEngineBadge("))
        assertTrue(src.contains("R.drawable.ic_settings_2"))
        assertFalse(src.contains("WebView"))
    }

    @Test
    fun readingPreferencesExtensionsKeepGlassStylingAndDefaultTitleCompatible() {
        val f = listOf(
            File("src/main/java/com/guzifeng/oppowrite/ui/ReadingPreferences.kt"),
            File("app/src/main/java/com/guzifeng/oppowrite/ui/ReadingPreferences.kt")
        ).first { it.exists() }
        val src = f.readText()
        assertTrue(src.contains("titleText: String = \"阅读设置\""))
        assertTrue(src.contains("fun input("))
        assertTrue(src.contains("fun statusNote("))
        assertTrue(src.contains("context.surface(0x0c2e4f7a, 10)"))
        assertTrue(src.contains("Glass.blue"))
    }
}
