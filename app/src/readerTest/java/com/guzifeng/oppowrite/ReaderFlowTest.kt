package com.guzifeng.oppowrite

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.HighlightColors
import com.guzifeng.oppowrite.data.PaperField
import com.guzifeng.oppowrite.data.trashItems
import com.guzifeng.oppowrite.data.cached
import com.guzifeng.oppowrite.data.cache
import com.guzifeng.oppowrite.data.searchContents
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import com.guzifeng.oppowrite.data.PdfDocInfo
import com.guzifeng.oppowrite.gpu.RenderAccelPrefs
import com.guzifeng.oppowrite.scan.GlobalScanOverlayService
import com.guzifeng.oppowrite.translate.hymt.HyMtLocalEngine
import com.guzifeng.oppowrite.ui.PdfPageView
import com.guzifeng.oppowrite.ui.ReaderWorkspace
import com.guzifeng.oppowrite.ui.popup.ColorBarPopup
import com.guzifeng.oppowrite.ui.popup.InkNoteCanvas
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], qualifiers = "zh-rCN-w1280dp-h900dp-land-mdpi",
    shadows = [ReaderPdfShadow::class, PageShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderFlowTest {
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val app get() = RuntimeEnvironment.getApplication()
    private val db get() = IndexDatabase.get(app)
    private val root get() = activity.window.decorView as ViewGroup
    private val workspace get() = root.descendants.filterIsInstance<ReaderWorkspace>().single()
    private val scroll get() = workspace.viewport.getChildAt(0) as ScrollView
    private val page get() = root.descendants.filterIsInstance<PdfPageView>().first { it.pageIndex == 0 }
    private val info get() = field(activity, "currentDocInfo") as PdfDocInfo?

    private fun field(obj: Any, name: String) = obj.javaClass.getDeclaredField(name).apply {
        isAccessible = true
    }.get(obj)

    private fun popup(field: String): ViewGroup {
        val popup = field(activity, field) ?: error("Missing $field")
        return (field(popup, "popup") as PopupWindow).contentView as ViewGroup
    }

    @Before fun isolateDb() {
        // A Robolectric test has its own Android application and private directory.
        IndexDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
    }

    @After fun close() {
        if (::controller.isInitialized && !activity.isDestroyed) controller.pause().stop().destroy()
        idle(100)
    }

    private fun idle(ms: Long = 150) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    }

    private fun await(message: String, ready: () -> Boolean) {
        repeat(240) {
            idle(40)
            if (ready()) return
            Thread.sleep(25)
        }
        error("$message. Last toast: ${ShadowToast.getTextOfLatestToast()}")
    }

    private fun start(intent: Intent = Intent()) {
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        if (intent.action != Intent.ACTION_VIEW) click("演示论文")
        await("open and render PDF") {
            info != null && page.hasPageText() && field(page, "renderedBitmap") != null
        }
        idle(350)
    }

    private fun click(label: String, container: ViewGroup = root) {
        val view = container.descendants.firstOrNull { v ->
            v.isShown && (v.contentDescription == label || (v is TextView && v.text.toString() == label)) &&
                generateSequence(v) { it.parent as? View }.any { it.isClickable }
        } ?: error("Missing $label")
        val button = generateSequence(view) { it.parent as? View }.first { it.isClickable }
        if (button is android.widget.ListView) {
            val pos = button.getPositionForView(view)
            assertTrue(button.performItemClick(button.getChildAt(pos - button.firstVisiblePosition), pos, button.getItemIdAtPosition(pos)))
        } else assertTrue(button.performClick())
        idle(300)
    }

    private fun stroke(view: View, x: Float, y: Float, end: Float, tool: Int = MotionEvent.TOOL_TYPE_STYLUS,
                       endY: Float = y, cancel: Boolean = false) {
        val down = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        for (i in 0..16) {
            val coords = MotionEvent.PointerCoords().apply {
                this.x = x + (end - x) * i / 16
                this.y = y + (endY - y) * i / 16
                pressure = 1f
                touchMajor = 4f
            }
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                16 -> if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(down, down + i * 12L, action, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            try { assertTrue("unhandled event $action", view.dispatchTouchEvent(event)) }
            finally { event.recycle() }
        }
        idle(30)
    }

    @Test fun downwardStrokeCommitsGreyWhileReturnStrokeOffersAColour() {
        start()
        val text = listOf("Read the important", "result here next", "across all lines", "Another paragraph")
        var next = 0
        val chars = text.flatMapIndexed { row, line ->
            line.mapIndexed { i, ch ->
                val x = 80f + i * 8f
                val y = 210f + row * 20f
                com.guzifeng.oppowrite.data.CharBox(next++, ch, x, y, x + 8, y + 12)
            }
        }
        page.setPageText(com.guzifeng.oppowrite.data.PageTextModel(595f, 842f, chars, text.joinToString("")))
        val s = page.getScalePxPerPt()
        fun down(cancel: Boolean = false) = stroke(page, 113*s, 216*s, 112*s, endY = 256*s, cancel = cancel)
        down(true)
        assertTrue(page.getHighlightsOnPage().isEmpty())
        down()
        await("grey line selection saved") { db.getIndexes(info!!.docHash).size == 1 }
        val marked = db.getIndexes(info!!.docHash).single()
        assertEquals(3, marked.quads.size)
        assertEquals(0xffaaaaaa.toInt(), marked.color)
        assertEquals(text.take(3).joinToString(" "), marked.quotedText)
        assertFalse(hasPendingSelection())
        assertNull(field(activity, "colorBarPopup"))
        down()
        assertEquals(marked.indexId, page.getHighlightsOnPage().single().indexId)
        stroke(page, 188*s, 216*s, 105*s, endY = 236*s)
        assertTrue(hasPendingSelection())
        val palette = popup("colorBarPopup")
        click(ColorBarPopup.COLOR_NAMES[0], palette)
        await("return stroke keeps both words") {
            db.getIndexes(info!!.docHash).any { it.quotedText == "important result" && it.quads.size == 2 }
        }
    }

    private fun selectText() {
        val model = field(page, "pageText") as com.guzifeng.oppowrite.data.PageTextModel
        val phrase = "The dominant sequence"
        val start = model.text.indexOf(phrase)
        assertTrue(start >= 0)
        val rect = model.quadsForRange(start, start + phrase.length).first()
        val s = page.getScalePxPerPt()
        stroke(page, rect.left * s, rect.centerY() * s, rect.right * s)
    }

    private fun hasPendingSelection(view: PdfPageView = page): Boolean {
        val overlay = requireNotNull(field(view, "overlayView"))
        return (field(overlay, "previewList") as List<*>).isNotEmpty()
    }

    private fun highlight(color: Int = 1) {
        selectText()
        assertTrue(page.getHighlightsOnPage().isEmpty())
        assertTrue(db.getIndexes(info!!.docHash).isEmpty())
        assertTrue(hasPendingSelection())
        val palette = popup("colorBarPopup")
        if (color == 0 && workspace.docked) screenshot("selection")
        val labels = palette.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue("翻译" in labels && "笔记" !in labels && "高亮" !in labels)
        click(ColorBarPopup.COLOR_NAMES[color], palette)
        assertFalse(hasPendingSelection())
        val saved = page.getHighlightsOnPage().single()
        assertTrue(saved.quotedText, saved.quotedText.contains("dominant sequence"))
        assertEquals(ColorBarPopup.PALETTE[color], saved.color)
        assertEquals(0, (workspace.inspector as com.guzifeng.oppowrite.ui.ReaderInspector).editor.childCount)
    }

    private fun tapHighlight() {
        val rect = page.getHighlightsOnPage().single().quads.first()
        val s = page.getScalePxPerPt()
        stroke(page, rect.centerX() * s, rect.centerY() * s, rect.centerX() * s)
        idle(350)
    }

    @Config(instrumentedPackages = ["androidx.core.content"], shadows = [ReaderFileProviderShadow::class])
    @Test fun highlightInkImmediateExportAndErase() {
        start()
        highlight()
        click("红色圆珠笔")
        stroke(page, 80f, 125f, 245f)
        assertEquals(1, page.inkPadView.strokes.size)
        click("撤销页面手写")
        assertTrue(page.inkPadView.strokes.isEmpty())
        click("重做页面手写")
        assertEquals(1, page.inkPadView.strokes.size)
        click("清空本页手写")
        assertTrue(page.inkPadView.strokes.isEmpty())
        assertEquals(1, page.getHighlightsOnPage().size)
        click("撤销页面手写")
        assertEquals(1, page.inkPadView.strokes.size)
        screenshot("ink-page")
        assertFalse(workspace.descendants.any { it.contentDescription == "导出批注 PDF" })
        click("阅读设置")
        assertFalse(dialog().descendants.filterIsInstance<TextView>().any { it.text.toString().startsWith("导出") })
        ShadowDialog.getLatestDialog().dismiss()
        click("文献库")
        click("文库设置")
        click("导出单篇论文", dialog())
        await("paper chooser") { ShadowDialog.getLatestDialog()?.isShowing == true }
        click(info!!.title, dialog())
        await("export") { ShadowDialog.getLatestDialog()?.isShowing == true &&
            dialog().descendants.filterIsInstance<TextView>().any { it.text.toString() == "已导出完整 PDF" } }
        val output = File(app.filesDir, "exports").listFiles()!!.single()
        PDDocument.load(output).use { pdf ->
            val items = pdf.getPage(0).annotations
            assertTrue(items.filterIsInstance<PDAnnotationTextMarkup>().single().quadPoints.size >= 8)
            val ink = items.single { it.subtype == "Ink" } as PDAnnotationMarkup
            assertNotNull(ink.normalAppearanceStream)
            assertTrue(ink.inkList.single().size > 2)
            assertEquals(2.2f, ink.borderStyle.width, .01f)
            assertEquals(220 / 255f, ink.color.components.first(), .01f)
            assertEquals(80f / page.getScalePxPerPt(), ink.inkList[0][0], 1f)
        }
        click("分享 / 打开", dialog())
        idle(350)
        val chooser = shadowOf(activity).nextStartedActivity ?: error("share: ${ShadowToast.getTextOfLatestToast()}")
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val share = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals("application/pdf", share.type)
        val uri = share.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.fileprovider", uri.authority)
        assertEquals(listOf("exports", output.name), uri.pathSegments)
        click("返回阅读")
        click("橡皮擦")
        stroke(page, 110f, 125f, 215f)
        assertTrue(page.inkPadView.strokes.isEmpty())
        click("撤销页面手写")
        assertEquals(1, page.inkPadView.strokes.size)
        click("重做页面手写")
        assertTrue(page.inkPadView.strokes.isEmpty())
        val hash = info!!.docHash
        controller.pause().stop().destroy()
        start()
        assertEquals(hash, info!!.docHash)
        assertTrue(page.inkPadView.strokes.isEmpty())
        assertEquals(ColorBarPopup.PALETTE[1], page.getHighlightsOnPage().single().color)
    }

    private fun doubleTapZoom() {
        val zoom = workspace.descendants.filterIsInstance<TextView>().single { it.contentDescription == "双击适应宽度" }
        assertTrue(zoom.isShown)
        val now = SystemClock.uptimeMillis()
        for (down in listOf(now, now + 120)) {
            for (phase in 0..1) {
                val event = MotionEvent.obtain(down, down + 20L * phase, phase, 20f, 24f, 0)
                zoom.dispatchTouchEvent(event)
                event.recycle()
            }
            if (down == now) assertFalse(zoom.text == "100%")
        }
        idle(400)
        assertEquals("100%", zoom.text.toString())
    }

    @Test fun bothPreviewsRenderInkAndHighlightsAndTrackUndo() {
        start()
        highlight(2)
        click("红色圆珠笔")
        stroke(page, 80f, 125f, 345f)
        click("页面")
        click("预览")
        fun preview(label: String) = root.descendants.filterIsInstance<ImageView>().firstOrNull {
            it.isShown && it.contentDescription == label && it.drawable != null && it.width > 0
        }
        val labels = listOf("第 1 页缩略图", "当前页预览")
        await("both page images") { labels.all { preview(it) != null } }
        fun checkInk(expectInk: Boolean) {
            for (label in labels) {
                val image = checkNotNull(preview(label))
                val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                image.draw(android.graphics.Canvas(bitmap))
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val red = pixels.count { Color.red(it) > Color.green(it) + 45 && Color.blue(it) < Color.red(it) - 35 }
                val green = pixels.count { Color.green(it) > Color.red(it) + 9 && Color.green(it) > Color.blue(it) + 9 }
                assertTrue("$label has green highlight pixels ($green)", green >= 4)
                assertEquals("$label red handwriting pixels ($red)", expectInk, red >= 5)
            }
        }
        screenshot("annotated-previews")
        checkInk(true)
        click("撤销页面手写")
        checkInk(false)
        click("重做页面手写")
        checkInk(true)
    }

    @Test fun panelChangesAndResizeKeepReadingAnchor() {
        start()
        val width = workspace.viewport.width
        assertTrue(workspace.docked)
        click("目录与页面")
        assertTrue(workspace.viewport.width > width)
        click("目录与页面")
        click("页面")
        await("thumbnail") { (workspace.navigation as ViewGroup).descendants.filterIsInstance<ImageView>().any { it.drawable != null && it.height > 100 } }
        click("目录")
        click("预览")
        assertTrue((workspace.inspector as ViewGroup).descendants.filterIsInstance<ImageView>()
            .any { it.contentDescription == "当前页预览" && it.drawable != null })
        click("笔记")
        click("放大")
        assertTrue(page.width > width)
        assertFalse(workspace.title.isClickable || (workspace.title.parent as View).isClickable)
        doubleTapZoom()
        assertTrue(page.width <= width)
        scroll.scrollTo(0, 260)
        idle()
        val before = scroll.scrollY / page.getScalePxPerPt()
        workspace.layoutParams = FrameLayout.LayoutParams(660, 860)
        idle(500)
        assertFalse(workspace.docked)
        assertEquals(before, scroll.scrollY / page.getScalePxPerPt(), 2f)
        val portraitWidth = workspace.viewport.width
        click("笔记、翻译与预览")
        assertTrue(workspace.drawerOpen)
        assertEquals(portraitWidth, workspace.viewport.width)
        stroke(workspace, 325f, 410f, 620f, MotionEvent.TOOL_TYPE_FINGER)
        idle(300)
        assertFalse(workspace.drawerOpen)
        click("目录与页面")
        click("2. Related Work")
        idle(600)
        assertFalse(workspace.drawerOpen)
        assertTrue(scroll.scrollY >= page.height)
    }

    private fun screenshot(name: String, target: View = root) {
        idle(350)
        val out = File("build/reports/reader", "$name.png")
        out.parentFile!!.mkdirs()
        val bmp = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        target.draw(canvas)
        if (name == "selection") {
            val palette = popup("colorBarPopup")
            val xy = IntArray(2).also(palette::getLocationOnScreen)
            canvas.translate(xy[0].toFloat(), xy[1].toFloat())
            palette.draw(canvas)
        }
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun chooseExtra(index: Int) {
        click("图片与其他格式")
        val menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        assertTrue(menu.menu.performIdentifierAction(menu.menu.getItem(index).itemId, 0))
        menu.dismiss()
        idle()
    }

    private fun editor() = root.descendants.filterIsInstance<EditText>().single { it.isShown }

    @Test fun inkBoardPreservesProportionsAndSupportsEraser() {
        start()
        highlight()
        tapHighlight()
        click("手写")
        val board = root.descendants.filterIsInstance<InkNoteCanvas>().single()
        stroke(board, 25f, 44f, 156f)
        val first = board.getStrokes().single()
        assertEquals(board.width.toFloat() / board.height, first.refAspect, .001f)
        stroke(board, 30f, 44f, 170f, MotionEvent.TOOL_TYPE_ERASER)
        assertFalse(board.hasInk())
        stroke(board, 25f, 42f, 156f)
        val noteEditor = (workspace.inspector as com.guzifeng.oppowrite.ui.ReaderInspector).editor
        click("橡皮擦", noteEditor)
        assertTrue(board.isEraser)
        stroke(board, 30f, 42f, 170f)
        assertFalse(board.hasInk())
        click("撤销", noteEditor)
        assertTrue(board.hasInk())
        click("重做", noteEditor)
        assertFalse(board.hasInk())
        click("蓝色", noteEditor)
        assertFalse(board.isEraser)
        stroke(board, 25f, 60f, 156f)
        click("清空", noteEditor)
        assertFalse(board.hasInk())
        click("富文本", noteEditor)
        click("手写", noteEditor)
        click("撤销", noteEditor)
        assertTrue(board.hasInk())
        screenshot("ink-tools")
        click("重做", noteEditor)
        assertFalse(board.hasInk())
        click("撤销", noteEditor)
        click("完成并保存")
        await("ink saved after erasing") {
            db.getIndexes(info!!.docHash).singleOrNull()?.inkStrokes?.singleOrNull()?.color == InkNoteCanvas.COLOR_BLUE
        }
    }

    @Test fun coldSettingsAreVisibleBeforeTheHostIsMeasured() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val preferences = com.guzifeng.oppowrite.ui.ReadingPreferences(activity, View(activity))
        preferences.show()
        try {
            val decor = preferences.window!!.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(840, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            assertTrue("heightless host collapsed settings", decor.measuredHeight > 40)
        } finally {
            preferences.dismiss()
        }
    }

    @Test fun richAndInkNotesSurviveReopenAndDelete() {
        start()
        highlight(0)
        tapHighlight()
        val id = info!!.docHash
        assertTrue(editor().hint.contains("富文本"))
        editor().apply {
            setText("注意力机制让序列中不同位置直接建立联系。")
            setSelection(0, 5)
        }
        click("加粗")
        screenshot("reading")
        click("手写")
        click("蓝色")
        val canvas = root.descendants.filterIsInstance<InkNoteCanvas>().single()
        assertTrue(canvas.height >= 100)
        stroke(canvas, 25f, 46f, 156f)
        assertTrue(canvas.hasInk())
        click("撤销")
        assertFalse(canvas.hasInk())
        stroke(canvas, 32f, 90f, 177f)
        chooseExtra(1)
        editor().setText("纯文本记录")
        chooseExtra(2)
        editor().setText("**并行** 计算")
        click("预览", (workspace.inspector as com.guzifeng.oppowrite.ui.ReaderInspector).editor)
        val preview = root.descendants.filterIsInstance<TextView>().first {
            it.isShown && it.text.toString() == "**并行** 计算"
        }.text as android.text.Spanned
        assertTrue(preview.getSpans(2, 4, android.text.style.StyleSpan::class.java)
            .any { it.style == android.graphics.Typeface.BOLD })
        chooseExtra(0)
        val bytes = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
                .compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val uri = Uri.parse("content://test/note.png")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { bytes.inputStream() }
        click("添加图片")
        val request = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).callOnActivityResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        await("attach image") { db.getIndexes(id).singleOrNull()?.imagePaths?.size == 1 }
        click("富文本")
        click("完成并保存")
        controller.pause().stop().destroy()
        start()
        val note = db.getIndexes(id).single()
        assertEquals("纯文本记录", note.noteText)
        assertTrue(note.richText().contains("注意力机制"))
        assertTrue(note.noteRichHtml.contains("<b>"))
        assertEquals("**并行** 计算", note.noteMarkdown)
        assertArrayEquals(bytes, File(note.imagePaths.single()).readBytes())
        assertEquals(InkNoteCanvas.COLOR_BLUE, note.inkStrokes.single().color)
        assertTrue(note.inkStrokes.single().isNormalized)
        assertTrue(note.inkStrokes.single().refAspect > 0f)
        assertEquals(id, info!!.docHash)
        screenshot("landscape")
        click(note.quotedText)
        assertTrue(editor().text.contains("注意力机制"))
        click("删除")
        click("移至回收站", dialog())
        await("remove note and highlight") { db.getIndexes(id).isEmpty() }
        assertTrue(page.getHighlightsOnPage().isEmpty())
    }

    @Test @Config(qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
    fun compactWindowStillShowsToolsAndZoteroPicker() {
        start()
        assertFalse(workspace.docked)
        assertTrue(page.width <= workspace.viewport.width)
        click("圆珠笔")
        for (control in listOf("荧光笔", "圆珠笔", "橡皮擦", "划词翻译", "撤销页面手写", "重做页面手写", "清空本页手写")) {
            val button = root.descendants.single { it.isShown && it.contentDescription == control }
            assertTrue(control, button.width - button.paddingLeft - button.paddingRight >= 20)
        }
        screenshot("phone-tools")
        click("放大")
        assertTrue(page.width > workspace.viewport.width)
        stroke(page, 60f, 160f, 170f)
        val original = page.inkPadView.strokes.single().points.first().x
        doubleTapZoom()
        assertTrue(page.width <= workspace.viewport.width)
        assertEquals(original, page.inkPadView.strokes.single().points.first().x, .001f)
        click("撤销页面手写")
        assertTrue(page.inkPadView.strokes.isEmpty())
        click("重做页面手写")
        assertEquals(1, page.inkPadView.strokes.size)
        click("文献库")
        await("compact library") {
            root.descendants.any { it.isShown && it.contentDescription == "《${info!!.title}》的条目信息" }
        }
        screenshot("phone-library")
        click("导入 Zotero")
        screenshot("phone-zotero", dialog())
    }

    @Test @Config(qualifiers = "zh-rCN-w840dp-h1200dp-port-mdpi")
    fun portraitKeepsWidthAndSavesDrawerDraft() {
        start()
        assertFalse(workspace.docked)
        val before = page.width
        assertTrue(before > 800)
        screenshot("portrait")
        highlight(0)
        tapHighlight()
        assertTrue(workspace.drawerOpen)
        assertEquals(before, page.width)
        editor().setText("这一段需要复读。")
        screenshot("portrait-notes")
        click("收起侧栏")
        assertFalse(workspace.drawerOpen)
        val hash = info!!.docHash
        await("save draft on drawer close") { db.getIndexes(hash).singleOrNull()?.richText()?.contains("需要复读") == true }
        assertEquals(before, page.width)
    }

    @Test fun translateSelectionReadsLocalCacheWithoutCreatingHighlight() {
        start()
        selectText()
        assertTrue(hasPendingSelection())
        click("取消选区", popup("colorBarPopup"))
        assertFalse(hasPendingSelection())
        assertTrue(page.getHighlightsOnPage().isEmpty())
        selectText()
        click("翻译", popup("colorBarPopup"))
        assertFalse(hasPendingSelection())
        val text = field(activity, "activeTranslateText") as String
        assertTrue(text.contains("dominant"))
        assertTrue(db.getIndexes(info!!.docHash).isEmpty())
        await("model setup or device support message") {
            ShadowDialog.getLatestDialog()?.isShowing == true ||
                root.descendants.filterIsInstance<TextView>().any {
                    it.isShown && (it.text.contains("架构") || it.text.contains("支持") || it.text.contains("权重"))
                }
        }
        ShadowDialog.getLatestDialog()?.dismiss()
        val key = "v2:hymt:${HyMtLocalEngine.targetLangCode() ?: "auto"}:$text"
        db.putCachedTranslation(key, text, "本地缓存译文", "混元本地")
        click("划词翻译")
        selectText()
        await("cached translation") { root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "本地缓存译文" } }
        click("复制译文")
        assertEquals("本地缓存译文", app.getSystemService(android.content.ClipboardManager::class.java)
            .primaryClip!!.getItemAt(0).text.toString())
        assertTrue(db.getIndexes(info!!.docHash).isEmpty())
    }

    @Test fun cachedBookmarksHeadingsAndTextSurviveReopenWithoutRecalculation() {
        start()
        val demo = info!!
        fun hasTitle(title: String) = (workspace.navigation as ViewGroup).descendants
            .filterIsInstance<TextView>().any { it.isShown && it.text.toString() == title }
        fun reopen(doc: PdfDocInfo) {
            val before = field(activity, "pdfDoc")
            click("文献库")
            val shelf = root.descendants.filterIsInstance<com.guzifeng.oppowrite.ui.LibraryShelf>().single()
            await("document row") {
                shelf.descendants.any { it.isShown && it.contentDescription == "《${doc.title}》的条目信息" }
            }
            click(doc.title, shelf)
            await("cached document") {
                info?.docHash == doc.docHash && field(activity, "pdfDoc") !== before && field(activity, "shelfOpen") == false
            }
        }
        await("persist original outline and text") {
            db.cached(demo.docHash, "outline:1")?.contains("Abstract") == true &&
                db.cached(demo.docHash, "text:3") != null
        }
        assertTrue(demo.docHash in db.searchContents("Transformer"))
        db.cache(demo.docHash, "outline:1", """[["Cached chapter",0,0,0]]""")
        db.cache(demo.docHash, "text:3", "saved page text")
        reopen(demo)
        await("use cached bookmarks, no reparsing") { hasTitle("Cached chapter") }
        assertEquals("saved page text", db.cached(demo.docHash, "text:3"))
        val fluid = File(app.cacheDir, "without-bookmarks.pdf")
        PDDocument.load(File(demo.filePath)).use { pdf ->
            pdf.documentCatalog.documentOutline = null
            pdf.documentInformation.title = "Second document"
            pdf.save(fluid)
        }
        val uri = Uri.parse("content://test/without-bookmarks.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { fluid.inputStream() }
        click("文献库")
        click("导入 PDF")
        val request = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).callOnActivityResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        await("infer headings after import") {
            val hash = info?.docHash ?: return@await false
            hash != demo.docHash && db.cached(hash, "heading:1:0")?.contains("Abstract") == true &&
                db.cached(hash, "heading:1:3") != null
        }
        val second = info!!
        assertEquals("[]", db.cached(second.docHash, "outline:1"))
        db.cache(second.docHash, "heading:1:0", """[["Cached heading",0,0,0]]""")
        reopen(second)
        await("use saved inferred headings") { hasTitle("Cached heading") }
        assertEquals("saved page text", db.cached(demo.docHash, "text:3"))
    }

    @Test fun folderImportSearchExternalReopenAndDeduplication() {
        start()
        val demo = info!!
        click("文献库")
        fun create(action: String, name: String) {
            click(action)
            val dialog = dialog()
            dialog.descendants.filterIsInstance<EditText>().single().setText(name)
            if (action == "新建子目录") screenshot("folder", dialog)
            click("创建目录", dialog)
            await(name) { root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == name } }
            click(name)
        }
        create("新建目录", "机器学习")
        create("新建子目录", "自然语言处理")
        val folder = db.folders().single { it.name == "自然语言处理" }
        assertEquals(db.folders().single { it.name == "机器学习" }.id, folder.parent)
        val uri = Uri.parse("content://test/library.pdf")
        val data = ByteArrayOutputStream().also { output ->
            PDDocument.load(File(demo.filePath)).use { pdf ->
                pdf.documentCatalog.documentOutline = null
                pdf.save(output)
            }
        }.toByteArray()
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { data.inputStream() }
        click("导入 PDF")
        val request = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).callOnActivityResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        await("import") { info != null && info!!.docHash != demo.docHash && page.hasPageText() }
        val imported = info!!
        assertEquals(folder.id, imported.folderId)
        await("infer headings without bookmarks") {
            (workspace.navigation as ViewGroup).descendants.filterIsInstance<TextView>()
                .any { it.isShown && it.text.toString() == "Abstract" }
        }
        highlight(2)
        click("文献库")
        click("机器学习")
        await("subfolder visible") { root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == imported.title } }
        val search = editor()
        search.setText("DoesNotExist")
        idle()
        assertTrue(root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "没有找到匹配的文献" })
        click("清空搜索")
        click("全部文献")
        screenshot("library")
        click(demo.title, root.descendants.filterIsInstance<com.guzifeng.oppowrite.ui.LibraryShelf>().single())
        await("return to demo") { info?.docHash == demo.docHash }
        controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf"))
        await("external open in running activity") { info?.docHash == imported.docHash }
        assertEquals(2, db.listDocs().size)
        assertEquals(1, File(app.filesDir, "imported_pdfs").listFiles()!!.size)
        assertEquals(ColorBarPopup.PALETTE[2], page.getHighlightsOnPage().single().color)
        controller.pause().stop().destroy()
        start(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf"))
        assertEquals(imported.docHash, info!!.docHash)
        assertEquals(1, File(app.filesDir, "imported_pdfs").listFiles()!!.size)
        assertEquals(1, page.getHighlightsOnPage().size)
    }

    @Test fun libraryMetadataReferenceTagsAndTrashReturnToReader() {
        start()
        val hash = info!!.docHash
        click("文献库")
        await("inspector") { root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == "编辑条目" } }
        click("编辑条目")
        val form = dialog()
        fun field(label: String) = form.descendants.filterIsInstance<EditText>().single { it.contentDescription == label }
        field("标题").setText("Natural language processing")
        field("作者").setText("张绮、Wang")
        field("DOI").setText("10.1000/182")
        field("索引标签").setText("算法/语义，阅读")
        click("更多字段 · 卷期、出版社、网址与引用", form)
        field("出版地点").setText("南京")
        click("保存条目", form)
        await("metadata") { info?.metadata?.get(PaperField.PLACE) == "南京" }
        assertTrue(info!!.metadata.matchesTag("算法"))
        click("语义")
        click("保存搜索")
        val save = dialog()
        save.descendants.filterIsInstance<EditText>().single().setText("语义论文")
        click("保存搜索", save)
        await("saved search") { root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == "语义论文" } }
        click("语义论文")
        click("翻译参考")
        val ref = dialog()
        click("一键提取全文术语", ref)
        val terms = ref.descendants.filterIsInstance<EditText>().single()
        await("full glossary") { terms.text.isNotEmpty() }
        terms.setText("attention = 注意力机制")
        screenshot("paper-reference", ref)
        click("应用到翻译", ref)
        await("paper reference") { info?.metadata?.reference?.terms?.get("attention") == "注意力机制" }
        val hint = QwenMtContextStore.PageContextHint(documentId = hash).withPaper(info!!)
        assertEquals("注意力机制", QwenMtContextStore.buildTerms(app, "attention", hint).first().second)
        assertTrue(QwenMtContextStore.buildDomains(app, "attention", hint).contains(info!!.title))
        val local = QwenMtContextStore.localContext(app, "attention", hint)!!
        assertTrue(local.contextText.contains(info!!.title))
        assertEquals("注意力机制", local.terms.first().second)
        assertFalse(QwenMtContextStore.buildDomains(app, "attention", QwenMtContextStore.PageContextHint())
            .contains(info!!.title))
        screenshot("library-details")
        click("移至回收站")
        click("移至回收站", dialog())
        await("in trash") { db.trashItems().size == 1 && info == null }
        click("回收站")
        click("Natural language processing")
        click("还原", dialog())
        await("restored") { db.trashItems().isEmpty() }
        click("全部文献")
        click("Natural language processing")
        await("reopen") { info?.docHash == hash && page.hasPageText() }
        assertEquals("张绮、Wang", info!!.metadata[PaperField.AUTHOR])
        assertEquals("注意力机制", info!!.metadata.reference.terms["attention"])
    }

    @Test fun zoteroZipPickerAndLibraryRichNoteEditing() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        fun awaitDialog(title: String) = await(title) {
            val dialog = ShadowDialog.getLatestDialog()
            dialog?.isShowing == true && (dialog.window!!.decorView as ViewGroup).descendants
                .filterIsInstance<TextView>().any { it.text.toString() == title }
        }
        click("导入 Zotero")
        screenshot("zotero-picker", dialog())
        click("选择导出文件夹", dialog())
        val tree = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, tree.intent.action)
        shadowOf(activity).callOnActivityResult(tree.requestCode, Activity.RESULT_CANCELED, Intent())
        click("导入 Zotero")
        click("选择 RDF 或 ZIP", dialog())
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        val uri = Uri.parse("content://test/zotero.zip")
        val source = ZoteroFixture.zip(File(app.cacheDir, "zotero.zip"))
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { source.inputStream() }
        shadowOf(activity).callOnActivityResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        awaitDialog("Zotero 导入完成")
        screenshot("zotero-summary", dialog())
        ShadowDialog.getLatestDialog().dismiss()
        val doc = db.listDocs().single { it.hasPdf }
        val note = db.listDocs().single { !it.hasPdf }
        await("Zotero items visible") {
            root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == doc.title }
        }
        click("《Learning & Memory》的条目信息")
        screenshot("zotero-library")
        click("笔记与附件  ·  3 条  ·  2 个附件")
        awaitDialog("笔记与附件")
        val markup = db.getIndexes(doc.docHash).single { it.quads.isEmpty() }.noteRichHtml
        click("研究摘录", dialog())
        awaitDialog("编辑笔记")
        val body = dialog().descendants.filterIsInstance<EditText>().single { it.isShown }
        assertTrue(body.text.contains("Study design"))
        fun verifyFill(text: android.text.Spanned, offset: Int, color: Int) {
            val span = text.getSpans(offset, offset + 1, android.text.style.BackgroundColorSpan::class.java).single()
            assertEquals(color, span.backgroundColor)
            val paint = android.text.TextPaint()
            span.updateDrawState(paint)
            assertEquals(HighlightColors.fill(color), paint.bgColor)
            assertEquals(96, android.graphics.Color.alpha(paint.bgColor))
        }
        verifyFill(body.text, body.text.indexOf("Study design"), ColorBarPopup.PALETTE[3])
        await("image preview ready") {
            dialog().descendants.filterIsInstance<ImageView>().any {
                it.contentDescription == "放大笔记图片 1" && it.drawable != null
            }
        }
        screenshot("zotero-note", dialog())
        click("完成并保存", dialog())
        idle()
        assertEquals(markup, db.getIndexes(doc.docHash).single { it.quads.isEmpty() }.noteRichHtml)
        click(note.title)
        awaitDialog("编辑笔记")
        val edit = dialog().descendants.filterIsInstance<EditText>().single { it.isShown }
        edit.append("新增实验")
        fun paint(start: Int, end: Int, swatch: Int) {
            edit.setSelection(start, end)
            click("笔记荧光颜色", dialog())
            val controller = (field(activity, "libraryNotes\$delegate") as Lazy<*>).value!!
            val editor = field(controller, "editor")!!
            val palette = field(editor, "richPalette")!!
            val popup = field(palette, "popup") as PopupWindow
            click(ColorBarPopup.COLOR_NAMES[swatch], popup.contentView as ViewGroup)
        }
        paint(0, 6, 0)
        paint(2, 4, 5)
        verifyFill(edit.text, 0, ColorBarPopup.PALETTE[0])
        verifyFill(edit.text, 3, ColorBarPopup.PALETTE[5])
        verifyFill(edit.text, 5, ColorBarPopup.PALETTE[0])
        click("完成并保存", dialog())
        await("save standalone note") { db.getIndexes(note.docHash).single().richText().contains("新增实验") }
        val restored = android.text.Html.fromHtml(db.getIndexes(note.docHash).single().noteRichHtml,
            android.text.Html.FROM_HTML_MODE_COMPACT)
        fun at(n: Int) = restored.getSpans(n, n + 1, android.text.style.BackgroundColorSpan::class.java).single().backgroundColor
        assertEquals(ColorBarPopup.PALETTE[0], at(0))
        assertEquals(ColorBarPopup.PALETTE[5], at(3))
        assertEquals(ColorBarPopup.PALETTE[0], at(5))
        click("Learning & Memory")
        await("read imported PDF") { info?.docHash == doc.docHash }
        assertEquals(3, db.getIndexes(doc.docHash).size)
        val titleText = "研究摘录 Study design"
        val model = com.guzifeng.oppowrite.data.PageTextModel(600f, 800f, titleText.mapIndexed { n, ch ->
            com.guzifeng.oppowrite.data.CharBox(n, ch, n * 10f, 1f, n * 10f + 10f, 15f)
        }, titleText)
        val repair = MainActivity::class.java.getDeclaredMethod("computeAnchorRepairsForPage",
            List::class.java, model.javaClass).apply { isAccessible = true }
        assertTrue("Zotero titles and native coordinates must stay unmodified",
            (repair.invoke(activity, db.getIndexes(doc.docHash), model) as List<*>).isEmpty())
    }

    @Test fun backupPickerRoundTripAndSnapshotRestore() {
        start()
        val original = info!!
        highlight(2)
        click("文献库")
        click("备份与还原")
        val backup = dialog()
        screenshot("backup", backup)
        click("导出全部内容", backup)
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        assertEquals("application/zip", request.intent.type)
        val uri = Uri.parse("content://test/portable.zip")
        val bytes = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStreamSupplier(uri) { bytes }
        shadowOf(activity).callOnActivityResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        fun result(label: String) = await(label) {
            val modal = ShadowDialog.getLatestDialog()
            modal?.isShowing == true && (modal.window!!.decorView as ViewGroup).descendants.filterIsInstance<TextView>()
                .any { it.text.toString() == label }
        }
        result("导出完成")
        assertTrue(bytes.size() > 500)
        ShadowDialog.getLatestDialog().dismiss()
        click("移至回收站")
        click("移至回收站", dialog())
        await("in trash") { db.trashItems().isNotEmpty() }
        click("备份与还原")
        click("还原备份", dialog())
        val restore = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, restore.intent.action)
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { bytes.toByteArray().inputStream() }
        shadowOf(activity).callOnActivityResult(restore.requestCode, Activity.RESULT_OK, Intent().setData(uri))
        idle()
        click("确认还原", dialog())
        result("还原完成")
        ShadowDialog.getLatestDialog().dismiss()
        assertEquals(original.docHash, db.listDocs().single().docHash)
        assertEquals(ColorBarPopup.PALETTE[2], db.getIndexes(original.docHash).single().color)
        click("演示论文")
        await("restore demo reading identity") { info?.docHash == original.docHash && page.hasPageText() }
        assertNotEquals(original.filePath, info!!.filePath)
        assertEquals(1, db.listDocs().size)
        assertEquals(ColorBarPopup.PALETTE[2], page.getHighlightsOnPage().single().color)
        click("文献库")
        click("备份与还原")
        val snapshots = dialog()
        await("before restore copy") { snapshots.descendants.filterIsInstance<TextView>().any { it.text.endsWith("·  还原前") } }
        click(snapshots.descendants.filterIsInstance<TextView>().first { it.text.endsWith("·  还原前") }.text.toString(), snapshots)
        click("确认还原", dialog())
        result("还原完成")
        assertTrue(db.listDocs().isEmpty())
        assertEquals(original.docHash, db.trashItems().single().document)
        ShadowDialog.getLatestDialog().dismiss()
    }

    @Test fun settingsZoomAndLastStrokePersist() {
        start()
        click("阅读设置")
        val settings = ShadowDialog.getLatestDialog()
        val view = settings.window!!.decorView as ViewGroup
        click("增大笔宽", view)
        click("增大荧光宽度", view)
        click("手指书写", view)
        click("停顿成形", view)
        settings.dismiss()
        click("蓝色圆珠笔")
        click("放大")
        scroll.scrollTo(0, 315)
        idle()
        val position = scroll.scrollY / page.getScalePxPerPt()
        stroke(page, 100f, 420f, 223f)
        assertEquals(1, page.inkPadView.strokes.size)
        controller.pause().stop().destroy()
        start()
        assertEquals(1, page.inkPadView.strokes.size)
        assertEquals(2.6f, page.penWidthPt, .01f)
        assertEquals(MainActivity.PEN_QUICK_COLORS[2], page.penColor)
        assertEquals(1.4f, RenderAccelPrefs.getHighlightWidthScale(app), .01f)
        assertTrue(page.fingerDrawingEnabled)
        assertFalse(page.shapeHoldEnabled)
        assertEquals(1.2f, info!!.zoomFactor, .01f)
        assertEquals(position, scroll.scrollY / page.getScalePxPerPt(), 2f)
    }

    @Test fun laterChapterRestoresAndFailedImportKeepsOpenDocument() {
        start()
        val original = info!!.docHash
        click("2. Related Work")
        idle(750)
        assertTrue(scroll.scrollY >= page.height)
        val savedY = scroll.scrollY
        controller.pause().stop().destroy()
        start()
        assertEquals(1, info!!.lastPage)
        assertEquals(savedY.toFloat(), scroll.scrollY.toFloat(), 2f)
        val uri = Uri.parse("content://test/empty.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { byteArrayOf().inputStream() }
        controller.newIntent(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf"))
        await("empty file feedback") { ShadowToast.getTextOfLatestToast()?.contains("为空") == true }
        assertEquals(original, info!!.docHash)
        assertEquals(original, db.listDocs().single().docHash)
        assertTrue(File(app.filesDir, "imported_pdfs").listFiles().orEmpty().isEmpty())
    }

    @Test fun recolourFromIndexKeepsRichNoteAndHighlightIdentity() {
        start()
        highlight(0)
        val id = page.getHighlightsOnPage().single().indexId
        tapHighlight()
        editor().setText("保留这段笔记")
        click("完成并保存")
        click("批注操作")
        val menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        val action = menu.menu.getItem(1)
        assertEquals("更换颜色", action.title.toString())
        assertTrue(menu.menu.performIdentifierAction(action.itemId, 0))
        menu.dismiss()
        idle()
        click("薰衣草紫", popup("colorBarPopup"))
        await("recoloured note") {
            val item = db.getIndexes(info!!.docHash).singleOrNull()
            item?.indexId == id && item.color == ColorBarPopup.PALETTE[4] &&
                item.richText() == "保留这段笔记"
        }
        tapHighlight()
        assertEquals("保留这段笔记", editor().text.toString().trim())
    }

    @Test fun everyColourIsImmediateAndReusingTheSelectionKeepsItsIndex() {
        start()
        highlight(0)
        val id = page.getHighlightsOnPage().single().indexId
        for (color in 1..ColorBarPopup.PALETTE.lastIndex) {
            selectText()
            click(ColorBarPopup.COLOR_NAMES[color], popup("colorBarPopup"))
            val item = page.getHighlightsOnPage().single()
            assertEquals(id, item.indexId)
            assertEquals(ColorBarPopup.PALETTE[color], item.color)
        }
        await("latest colour saved") {
            db.getIndexes(info!!.docHash).singleOrNull()?.color == ColorBarPopup.PALETTE.last()
        }
    }

    private fun dragAcrossPages(reverse: Boolean = false, cancel: Boolean = false): PdfPageView {
        scroll.scrollTo(0, page.height - 280)
        idle(300)
        val second = root.descendants.filterIsInstance<PdfPageView>().single { it.pageIndex == 1 }
        await("both pages mounted") { second.hasPageText() && second.height > 0 }
        // Deterministic text near a real page break. Each page has its own measured origin.
        fun setLine(view: PdfPageView, y: Float, text: String): List<Pair<Float, Float>> {
            val chars = text.mapIndexed { i, ch ->
                val x = 80f + i * 8f
                com.guzifeng.oppowrite.data.CharBox(i, ch, x, y, x + 8, y + 12)
            }
            view.setPageText(com.guzifeng.oppowrite.data.PageTextModel(595f, 842f, chars, text))
            val origin = IntArray(2).also(view::getLocationOnScreen)
            val s = view.getScalePxPerPt()
            return (0..12).map { i ->
                (origin[0] + (80f + 8f * i * text.length / 12) * s) to (origin[1] + (y + 6f) * s)
            }
        }
        val points = setLine(page, 796f, "Deep trans-") + setLine(second, 26f, "lation works")
        val source = if (reverse) second else page
        val loc = IntArray(2).also(source::getLocationOnScreen)
        val time = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val path = if (reverse) points.asReversed() else points
        path.forEachIndexed { i, xy ->
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                path.lastIndex -> if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val pt = MotionEvent.PointerCoords().apply {
                x = xy.first - loc[0]
                y = xy.second - loc[1]
                pressure = 1f
            }
            val ev = MotionEvent.obtain(time, time + i * 9L, action, 1, arrayOf(props), arrayOf(pt),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            try { assertTrue(source.dispatchTouchEvent(ev)) } finally { ev.recycle() }
            if (i == path.lastIndex - 1) {
                idle(40)
                assertTrue(hasPendingSelection() && hasPendingSelection(second))
            }
        }
        idle()
        return second
    }

    @Test fun crossPageSelectionCancelsAndCommitsBothPagesOnlyOnColour() {
        start()
        val second = dragAcrossPages(cancel = true)
        assertFalse(hasPendingSelection() || hasPendingSelection(second))
        dragAcrossPages()
        assertTrue(hasPendingSelection() && hasPendingSelection(second))
        val hash = info!!.docHash
        assertTrue(db.getIndexes(hash).isEmpty())
        click("取消选区", popup("colorBarPopup"))
        assertFalse(hasPendingSelection() || hasPendingSelection(second))
        dragAcrossPages(reverse = true)
        click("薄荷绿", popup("colorBarPopup"))
        assertFalse(hasPendingSelection() || hasPendingSelection(second))
        await("one highlight per page") { db.getIndexes(hash).size == 2 }
        val highlights = db.getIndexes(hash).sortedBy { it.pageIndex }
        assertEquals(listOf(0, 1), highlights.map { it.pageIndex })
        assertEquals(listOf(1, 2), highlights.map { it.seqNo })
        assertTrue(highlights.all { it.color == ColorBarPopup.PALETTE[2] && !it.hasAnyNote() })
    }

    @Test fun crossPageTranslationMergesInReadingOrderWithoutHighlights() {
        start()
        val phrase = "Deep translation works"
        val key = "v2:hymt:${HyMtLocalEngine.targetLangCode() ?: "auto"}:$phrase"
        db.putCachedTranslation(key, phrase, "跨页译文", "混元本地")
        val second = dragAcrossPages(reverse = true)
        click("翻译", popup("colorBarPopup"))
        assertEquals(phrase, field(activity, "activeTranslateText"))
        assertFalse(hasPendingSelection() || hasPendingSelection(second))
        click("划词翻译")
        dragAcrossPages()
        assertEquals(phrase, field(activity, "activeTranslateText"))
        assertTrue(db.getIndexes(info!!.docHash).isEmpty())
    }

    @Test fun globalScanRequiresBothPermissionsAndRefreshesAfterReturning() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        click("文库设置", root.descendants.filterIsInstance<com.guzifeng.oppowrite.ui.LibraryShelf>().single())
        click("全局悬浮扫译", dialog())
        val scan = dialog()
        fun hasText(text: String) = scan.descendants.filterIsInstance<TextView>().any { it.text.toString().contains(text) }
        assertTrue(hasText("全局扫译"))
        assertTrue(hasText("未开启"))
        click("全局扫译悬浮球", scan)
        assertTrue(hasText("请先在下方开启"))
        assertNull(shadowOf(app).nextStartedService)
        click("悬浮窗权限", scan)
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, shadowOf(activity).nextStartedActivity.action)
        controller.pause()
        ShadowSettings.setCanDrawOverlays(true)
        controller.resume()
        idle()
        assertTrue(hasText("已允许"))
        click("全局扫译悬浮球", scan)
        assertNull(shadowOf(app).nextStartedService)
        click("无障碍权限（读取屏幕文字）", scan)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        controller.pause().stop().destroy()
        idle()
        assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    @Test fun globalScanKeyShortcutOpensSettingsOnColdAndWarmLaunch() {
        fun shortcut() = Intent(app, MainActivity::class.java)
            .putExtra(GlobalScanOverlayService.EXTRA_OPEN_TRANSLATION_SETTINGS, true)
        controller = Robolectric.buildActivity(MainActivity::class.java, shortcut()).setup()
        repeat(2) { attempt ->
            if (attempt > 0) controller.newIntent(shortcut())
            idle()
            assertTrue(dialog().descendants.filterIsInstance<TextView>().any { it.text.toString() == "API Key" })
            assertFalse(activity.intent.hasExtra(GlobalScanOverlayService.EXTRA_OPEN_TRANSLATION_SETTINGS))
            ShadowDialog.getLatestDialog().dismiss()
            idle()
        }
    }

    private fun dialog(): ViewGroup {
        val window = ShadowDialog.getLatestDialog()
        assertTrue(window.isShowing)
        return (window.window!!.decorView as ViewGroup).also { assertTrue(it.height > 40) }
    }

    @Test fun librarySettingsAndTranslationAreOptIn() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val config = com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig
        assertEquals("混元本地", config.displayLabel(app))
        assertFalse(config.isPaperContextEnabled(app))
        assertFalse(config.isTmEnabled(app))
        click("文库设置", root.descendants.filterIsInstance<com.guzifeng.oppowrite.ui.LibraryShelf>().single())
        val preferences = dialog()
        assertFalse(preferences.descendants.filterIsInstance<TextView>().any { it.text.toString() == "导出带批注的 PDF" })
        click("翻译设置", preferences)
        val settings = dialog()
        screenshot("translation-settings", settings)
        click("测试连接", settings)
        assertTrue(settings.descendants.filterIsInstance<TextView>().any { it.text.toString() == "请先输入密钥" })
        click("自定义术语", settings)
        val terms = dialog()
        val editors = terms.descendants.filterIsInstance<EditText>().toList()
        editors[0].setText("ablation")
        editors[1].setText("消融实验")
        click("添加或更新", terms)
        val store = com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
        assertEquals("消融实验", store.getCustomTerms(app).single().second)
        click("返回翻译设置", dialog())
        click("使用 Qwen-MT 在线翻译", dialog())
        assertEquals("Qwen-MT", config.displayLabel(app))
        ShadowDialog.getLatestDialog().dismiss()
        click("演示论文")
        await("open paper") { info != null && page.hasPageText() }
        selectText()
        click("翻译", popup("colorBarPopup"))
        await("no credential feedback") {
            root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "打开翻译设置" }
        }
        click("打开翻译设置")
        click("使用 Qwen-MT 在线翻译", dialog())
        ShadowDialog.getLatestDialog().dismiss()
        assertEquals("混元本地", config.displayLabel(app))
        val text = field(activity, "activeTranslateText") as String
        db.putCachedTranslation("v2:hymt:${HyMtLocalEngine.targetLangCode() ?: "auto"}:$text", text, "本地重试", "混元本地")
        click("重新翻译")
        await("retry on local engine") {
            root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "本地重试" }
        }
        assertTrue(db.getIndexes(info!!.docHash).isEmpty())
    }
}
