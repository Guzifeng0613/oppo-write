package com.guzifeng.oppowrite

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Verifies that all previously built features are integrated on top of the native UI-main architecture. */
class UiMainFeatureParityTest {
    private val mainSrc: String by lazy {
        listOf(
            File("src/main/java/com/guzifeng/oppowrite/MainActivity.kt"),
            File("app/src/main/java/com/guzifeng/oppowrite/MainActivity.kt")
        ).first { it.exists() }.readText()
    }

    private fun between(startToken: String, endToken: String): String {
        val s = mainSrc.indexOf(startToken)
        assertTrue("missing token: $startToken", s >= 0)
        val e = mainSrc.indexOf(endToken, s + startToken.length)
        assertTrue("missing end token after $startToken : $endToken", e > s)
        return mainSrc.substring(s, e)
    }

    @Test
    fun uiMainNativeScaffoldIsPreservedAndUsesSmartTranslatorIntoInspectorPane() {
        assertTrue(mainSrc.contains("ReaderWorkspace(this"))
        assertTrue(mainSrc.contains("LibraryShelf(this"))
        assertTrue(mainSrc.contains("workspace.showInspector()"))
        assertTrue(mainSrc.contains("inspector.showTab(1)"))
        val block = between("private fun launchTranslation(text: String) {", "private fun currentEngineBadgeLabel")
        assertTrue(block.contains("TranslationManager.translateSmart("))
        assertTrue(block.contains("onPartial ="))
        assertTrue(block.contains("inspector.translation"))
        assertTrue(block.contains("QwenMtMissingKeyException"))
        assertTrue(block.contains("pendingTranslateAfterModel = text"))
        assertFalse(block.contains("Toast.makeText"))
        val ctor = between("inspector = ReaderInspector(this,", "workspace = ReaderWorkspace(")
        assertTrue(ctor.contains("translationCallbacks ="))
    }

    @Test
    fun newSettingsPanelsReuseUiMainGlassPreferencesAndHaveNoWebViewOrOldJianyeClasses() {
        assertFalse(mainSrc.contains("android.webkit"))
        assertFalse(mainSrc.contains("WebView"))
        assertFalse(mainSrc.contains("ReaderTopBarView"))
        assertFalse(mainSrc.contains("ReaderRailView"))
        assertFalse(mainSrc.contains("ReaderMetaStore"))

        val qBlock = between("private fun showQwenMtSettingsDialog(", "private fun showTermManagerPanel(")
        assertTrue(qBlock.contains("ReadingPreferences(this, rootContainer, \"翻译设置\")"))
        assertTrue(qBlock.contains("panel.input(\"API Key\""))
        assertTrue(qBlock.contains("panel.toggle(\"术语干预\""))
        assertTrue(qBlock.contains("panel.toggle(\"本地混元也启用术语/语境增强\""))

        val testBtn = between("panel.action(\"测试连接\"", "trackGlassDialog(panel)")
        assertTrue(testBtn.contains("baseUrl = useUrl"))
        assertTrue(testBtn.contains("apiKey = useKey"))
        assertTrue(testBtn.contains("statusTv.text = \"状态：正在连接"))
        assertFalse(testBtn.contains("cfg.setEngineMode"))
    }

    @Test
    fun globalScanCrossPageContextAndLifecycleAreWired() {
        val gBlock = between("private fun showGlobalScanSettingsDialog(", "private fun handleIncomingIntent")
        assertTrue(gBlock.contains("ReadingPreferences(this, rootContainer, \"全局扫译\")"))
        assertTrue(gBlock.contains("GlobalScanOverlayService.startOverlay"))
        assertTrue(gBlock.contains("GlobalScanOverlayService.stopOverlay"))
        assertTrue(gBlock.contains("Settings.ACTION_ACCESSIBILITY_SETTINGS"))
        assertTrue(gBlock.contains("Settings.canDrawOverlays"))

        assertTrue(mainSrc.contains("pv.crossPageCoordinator = crossPageCoordinator"))
        assertTrue(mainSrc.contains("private fun commitCrossPageHighlights("))
        assertTrue(mainSrc.contains("ReadingFlowCore.joinWrappedLines"))
        assertTrue(mainSrc.contains("QwenMtContextStore.pageContextProvider ="))
        assertTrue(mainSrc.contains("extractPrecedingContext"))

        val od = between("override fun onDestroy()", "private fun ")
        assertTrue(od.contains("dismissTrackedDialogs()"))
        assertTrue(mainSrc.contains("override fun onNewIntent(intent: Intent)"))
        assertTrue(mainSrc.contains("open_qwenmt_settings"))
    }
}
