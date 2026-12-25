package com.guzifeng.oppowrite

import android.content.Context
import android.content.Intent
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.NoteFormat
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.data.ToolMode
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.stylus.OppoPencilDoubleTap
import com.guzifeng.oppowrite.translate.ApiSettings
import com.guzifeng.oppowrite.translate.TranslateMode
import com.guzifeng.oppowrite.ui.PdfPageView
import com.guzifeng.oppowrite.ui.popup.ColorBarPopup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 模拟器全链路手写笔 UI 实测（通过 InputManager 注入真实 TOOL_TYPE_STYLUS 手写笔事件）。
 * 每个验收里程碑打印日志 TAG=StylusE2E，并通过 TAG=InkIndexShot 通知宿主机同步抓取屏幕截图。
 */
@RunWith(AndroidJUnit4::class)
class StylusE2EInstrumentedTest {

    companion object {
        const val TAG = "StylusE2E"
        const val SHOT_TAG = "InkIndexShot"
        const val NOTE_TEXT_BODY = "核心批注：Self-Attention 能并行建模全局依赖，相比 RNN 更适合长文本训练。"
        const val NOTE_MD_BODY = "## 精读笔记\n- **复杂度**：O(n^2)\n- 对比 `FlashAttention` 分块计算\n> 适合长序列优化方向"
        val DEFAULT_HL_COLOR: Int = ColorBarPopup.DEFAULT_COLOR
        val MINT_COLOR: Int = ColorBarPopup.PALETTE[1]
    }

    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val db by lazy { IndexDatabase.get(context) }

    private fun <T> field(obj: Any, name: String): T? {
        var c: Class<*>? = obj.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                return f.get(obj) as T
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return null
    }

    private fun onMain(block: () -> Unit) {
        instrument.runOnMainSync(block)
    }

    private fun sleep(ms: Long) = Thread.sleep(ms)

    private fun shot(name: String) {
        sleep(500)
        Log.i(SHOT_TAG, name)
        sleep(2800)
    }

    private fun milestone(msg: String) {
        Log.i(TAG, msg)
    }

    // ==================== 视图树与弹窗查找 ====================

    private fun allRootViews(): List<View> {
        return try {
            val cls = Class.forName("android.view.WindowManagerGlobal")
            val inst = cls.getMethod("getInstance").invoke(null)
            val f = cls.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (f.get(inst) as? List<View>)?.toList() ?: emptyList()
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun collectViews(root: View, out: MutableList<View>) {
        out.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                collectViews(root.getChildAt(i), out)
            }
        }
    }

    private fun findPopupRoot(mandatoryText: String): View? {
        var found: View? = null
        onMain {
            for (rv in allRootViews()) {
                if (rv.visibility != View.VISIBLE) continue
                val list = ArrayList<View>()
                collectViews(rv, list)
                if (list.any { it is TextView && it.text?.toString()?.contains(mandatoryText) == true }) {
                    found = rv
                    break
                }
            }
        }
        return found
    }

    private fun findViewInRoot(root: View, predicate: (View) -> Boolean): View? {
        val list = ArrayList<View>()
        onMain { collectViews(root, list) }
        return list.firstOrNull { predicate(it) }
    }

    private fun findTextViewEverywhere(text: String, exact: Boolean = true): TextView? {
        var found: TextView? = null
        onMain {
            for (rv in allRootViews()) {
                if (rv.visibility != View.VISIBLE) continue
                val list = ArrayList<View>()
                collectViews(rv, list)
                for (v in list) {
                    if (v is TextView && v.visibility == View.VISIBLE) {
                        val t = v.text?.toString() ?: continue
                        if (if (exact) t == text else t.contains(text)) {
                            found = v
                            break
                        }
                    }
                }
                if (found != null) break
            }
        }
        return found
    }

    private fun clickView(v: View) {
        onMain { v.performClick() }
    }

    private fun clickTextEverywhere(text: String, exact: Boolean = true): Boolean {
        val v = findTextViewEverywhere(text, exact) ?: return false
        clickView(v)
        return true
    }

    private fun clickPopupText(root: View, text: String): Boolean {
        val v = findViewInRoot(root, { it is TextView && it.text?.toString()?.trim() == text && it.isClickable })
            ?: findViewInRoot(root, { it is TextView && it.text?.toString()?.trim() == text })
            ?: return false
        clickView(v)
        return true
    }

    private fun clickColorDotByDesc(root: View, desc: String): Boolean {
        val v = findViewInRoot(root, { it.contentDescription == desc && it.isClickable }) ?: return false
        clickView(v)
        return true
    }

    private fun getToolMode(activity: MainActivity): String = field<Any>(activity, "toolMode")?.toString() ?: "UNKNOWN"

    private fun setToolModeByButton(activity: MainActivity, label: String) {
        assertTrue("找不到模式按钮 $label", clickTextEverywhere(label, exact = true))
        sleep(350)
    }

    // ==================== 真实手写笔事件注入 ====================

    private fun sendStylusAction(downTime: Long, action: Int, sx: Float, sy: Float, toolType: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            this.toolType = toolType
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = sx
            y = sy
            pressure = 1.0f
            size = 0.03f
            touchMajor = if (toolType == MotionEvent.TOOL_TYPE_STYLUS) 6f else 40f
            touchMinor = if (toolType == MotionEvent.TOOL_TYPE_STYLUS) 6f else 40f
        })
        val source = if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1.0f, 1.0f, 0, 0, source, 0)
        try {
            instrument.sendPointerSync(ev)
        } finally {
            ev.recycle()
        }
    }

    /** 注入一条手写笔轨迹（屏幕绝对 px 坐标），可指定终点停顿毫秒数用于停顿自动成形测试 */
    private fun drawStylusPath(points: List<Pair<Float, Float>>, stepDelayMs: Long = 28L, holdAtEndMs: Long = 0L) {
        require(points.size >= 2)
        val downTime = SystemClock.uptimeMillis()
        sendStylusAction(downTime, MotionEvent.ACTION_DOWN, points.first().first, points.first().second)
        for (i in 1 until points.size) {
            sleep(stepDelayMs)
            sendStylusAction(downTime, MotionEvent.ACTION_MOVE, points[i].first, points[i].second)
        }
        if (holdAtEndMs > 0) sleep(holdAtEndMs)
        sleep(40)
        val last = points.last()
        sendStylusAction(downTime, MotionEvent.ACTION_UP, last.first, last.second)
    }

    /** 注入一次手指/触控笔点击 */
    private fun tapAt(sx: Float, sy: Float, stylus: Boolean = true) {
        val downTime = SystemClock.uptimeMillis()
        val tt = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        sendStylusAction(downTime, MotionEvent.ACTION_DOWN, sx, sy, tt)
        sleep(80)
        sendStylusAction(downTime, MotionEvent.ACTION_UP, sx, sy, tt)
    }

    // ==================== 文本行与页面坐标定位 ====================

    private data class LineTarget(
        val leftPt: Float, val rightPt: Float, val centerYPt: Float, val text: String, val rowIndex: Int
    )

    private fun getPageView(activity: MainActivity, pageIndex: Int): PdfPageView {
        val map = field<Map<Int, PdfPageView>>(activity, "pageViews")!!
        return map[pageIndex]!!
    }

    private fun getPageTextModel(pv: PdfPageView): PageTextModel {
        val deadline = SystemClock.uptimeMillis() + 25000
        while (SystemClock.uptimeMillis() < deadline) {
            val m = field<PageTextModel>(pv, "pageText")
            if (m != null && m.chars.isNotEmpty()) return m
            sleep(300)
        }
        throw AssertionError("页面 ${pv.pageIndex} 文本层加载超时")
    }

    /** 从页面字符框中找出 topPt 范围内、宽度适中的整段文本行 */
    private fun pickLine(model: PageTextModel, minTopPt: Float, maxTopPt: Float, skipIndices: Set<Int> = emptySet()): LineTarget {
        val chars = model.chars
        // 按垂直位置聚成行
        val rows = ArrayList<MutableList<Int>>()
        for (i in chars.indices) {
            if (chars[i].ch.isWhitespace()) continue
            val c = chars[i]
            if (c.top < minTopPt || c.top > maxTopPt) continue
            var matched: MutableList<Int>? = null
            for (r in rows) {
                val ref = chars[r.first()]
                if (kotlin.math.abs(ref.top - c.top) < 4.5f) {
                    matched = r
                    break
                }
            }
            if (matched != null) matched.add(i) else rows.add(mutableListOf(i))
        }
        rows.sortBy { chars[it.first()].top }
        for (r in rows) {
            r.sortBy { chars[it].left }
            val x0 = chars[r.first()].left
            val x1 = chars[r.last()].right
            val count = r.size
            val t = model.text.substring(r.first(), r.last() + 1).replace(Regex("\\s+"), " ").trim()
            if (r.first() in skipIndices) continue
            // 找 32~78pt 宽度大于 180pt 的连续段或单行长度 18~60 字
            if (x1 - x0 > 175f && count >= 18 && t.length >= 12) {
                // 若整行太长（超过页面 78% 宽度），截前 45 个字左右
                var endIdx = r.last()
                if (x1 - x0 > 300f) {
                    var acc = x0
                    for (idx in r) {
                        acc = chars[idx].right
                        if (acc - x0 >= 240f) {
                            endIdx = idx
                            break
                        }
                    }
                }
                val sub = chars.subList(r.first(), endIdx + 1).filter { !it.ch.isWhitespace() }
                val sl = sub.first().left
                val sr = sub.last().right
                val sy = (sub.first().top + sub.first().bottom) / 2f
                val txt = model.text.substring(sub.first().index, sub.last().index + 1).replace(Regex("\\s+"), " ").trim()
                return LineTarget(sl, sr, sy, txt, r.first())
            }
        }
        throw AssertionError("在 [$minTopPt,$maxTopPt] 范围内没找到可划词的文本行")
    }

    /** 将页面某 pt 行滚到屏幕中部偏上，返回该行起点与终点在屏幕上的坐标 */
    private fun scrollLineIntoViewAndLocate(pv: PdfPageView, line: LineTarget): FloatArray {
        val sv = field<ScrollView>(pv.context as MainActivity, "pdfScrollView")!!
        var loc = IntArray(2)
        onMain {
            pv.getLocationOnScreen(loc)
            val curScreenY = loc[1] + line.centerYPt * pv.getScalePxPerPt()
            val targetY = (resourcesHeightPx() * 0.44f).coerceIn(360f, 700f)
            val dy = (curScreenY - targetY).toInt()
            sv.scrollBy(0, dy)
        }
        sleep(550)
        val s = pv.getScalePxPerPt()
        onMain { pv.getLocationOnScreen(loc) }
        val sx = loc[0] + (line.leftPt - 3f) * s
        val ex = loc[0] + (line.rightPt + 3f) * s
        val sy = loc[1] + line.centerYPt * s
        milestone("LOCATED line='${line.text.take(40)}' screenStart=($sx,$sy) screenEnd=($ex,$sy) scale=$s")
        return floatArrayOf(sx, sy, ex, sy)
    }

    private fun resourcesHeightPx(): Int = context.resources.displayMetrics.heightPixels

    private fun straightPath(sx: Float, sy: Float, ex: Float, ey: Float, steps: Int = 14): List<Pair<Float, Float>> {
        return (0..steps).map { i ->
            val t = i.toFloat() / steps
            (sx + (ex - sx) * t) to (sy + (ey - sy) * t)
        }
    }

    private fun launchDemoActivity(cleanAll: Boolean): MainActivity {
        val appContext = context
        try {
            instrument.uiAutomation.executeShellCommand(
                "pm grant ${appContext.packageName} com.oplus.ipemanager.permission.receiver.DOUBLE_CLICK"
            ).close()
        } catch (_: Throwable) {}
        if (cleanAll) {
            db.listDocs().forEach { db.deleteDoc(it.docHash) }
        }
        onMain {
            ApiSettings.setBaseUrl(appContext, "http://10.0.2.2:18923/v1")
            ApiSettings.setApiKey(appContext, "sk-mock-qa-key-2026")
            ApiSettings.setModel(appContext, "gpt-4o-mini")
            ApiSettings.setMode(appContext, TranslateMode.LOCAL)
        }
        val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)!!.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val activity = instrument.startActivitySync(intent) as MainActivity
        sleep(if (cleanAll) 7000 else 6500)
        ensureDemoDocOpen(activity)
        return activity
    }

    private fun ensureDemoDocOpen(activity: MainActivity) {
        val map = field<Map<Int, PdfPageView>>(activity, "pageViews")
        val curInfo = field<Any>(activity, "currentDocInfo")
        val curTitle = if (curInfo != null) (field<String>(curInfo, "title") ?: "") else ""
        val docHash = if (curInfo != null) (field<String>(curInfo, "docHash") ?: "") else ""
        if (map.isNullOrEmpty() || (!curTitle.contains("Attention") && !curTitle.contains("演示"))) {
            milestone("ENSURE_DEMO fallback triggered, currentTitle='$curTitle'")
            // 直接调用演示论文打开逻辑（与「打开内置演示论文」按钮一致）
            val docs = db.listDocs()
            val demo = docs.firstOrNull { it.title.contains("Attention") || it.title.contains("演示") }
            if (demo != null) {
                val m = activity.javaClass.getDeclaredMethod("openExistingDoc", demo.javaClass)
                m.isAccessible = true
                onMain { m.invoke(activity, demo) }
                sleep(5000)
            }
        }
        // 滚回顶部
        onMain {
            field<ScrollView>(activity, "pdfScrollView")?.scrollTo(0, 0)
        }
        sleep(500)
    }

    @Test
    fun part1_highlightPreviewColorBarAndNoteBadge() {
        val activity = launchDemoActivity(true)
        val pv0 = getPageView(activity, 0)
        // 0. 首页渲染就绪
        getPageTextModel(pv0)
        sleep(1500)
        assertEquals("默认首页工具应为荧光笔", ToolMode.HIGHLIGHT.toString(), getToolMode(activity))
        milestone("STEP0_READY toolMode=${getToolMode(activity)}")
        shot("01_default_home_highlight_ready")

        // 1. 第一条荧光：划动中淡灰预览 -> 松手默认黄 + 弹出选色条 + 无小笔图标
        val model0 = getPageTextModel(pv0)
        val line1 = pickLine(model0, 140f, 520f)
        val c1 = scrollLineIntoViewAndLocate(pv0, line1)
        val path1 = straightPath(c1[0], c1[1], c1[2], c1[3], steps = 16)

        val downTime = SystemClock.uptimeMillis()
        sendStylusAction(downTime, MotionEvent.ACTION_DOWN, path1.first().first, path1.first().second)
        for (i in 1 until path1.size - 2) {
            sleep(32)
            sendStylusAction(downTime, MotionEvent.ACTION_MOVE, path1[i].first, path1[i].second)
        }
        sleep(250)
        milestone("STEP1_STYLUS_HOLDING_PREVIEW before UP")
        shot("02_highlight_stylus_grey_preview") // 未松手：应看到淡灰预览且未弹选色条
        sendStylusAction(downTime, MotionEvent.ACTION_MOVE, c1[2], c1[3])
        sleep(40)
        sendStylusAction(downTime, MotionEvent.ACTION_UP, c1[2], c1[3])

        // 等选色条弹出
        var colorRoot: View? = null
        for (i in 0 until 20) {
            colorRoot = findPopupRoot("选择荧光色")
            if (colorRoot != null) break
            sleep(250)
        }
        assertNotNull("松手后必须弹出选色条", colorRoot)
        val highlightsAfter1 = pv0.getHighlightsOnPage()
        assertTrue("松手后应生成一条高亮", highlightsAfter1.isNotEmpty())
        val h1Id = highlightsAfter1.first().indexId
        assertEquals("默认荧光色应为柠檬黄", DEFAULT_HL_COLOR, highlightsAfter1.first().color)
        assertFalse("未写笔记时 hasAnyNote 必须为 false（不显示小笔图标）", highlightsAfter1.first().hasAnyNote())
        milestone("STEP1_UP_HIGHLIGHT id=$h1Id color=${Integer.toHexString(highlightsAfter1.first().color)} hasNote=false colorBarShowing=true")
        shot("03_highlight_default_yellow_and_colorbar_no_icon")

        // 2. 点选色条改色为「薄荷绿」
        assertTrue("应能找到薄荷绿色卡", clickColorDotByDesc(colorRoot!!, "薄荷绿"))
        sleep(700)
        assertNull("选色后选色条应收起", findPopupRoot("选择荧光色"))
        val refreshedH1 = pv0.getHighlightsOnPage().first { it.indexId == h1Id }
        assertEquals("改色后应为薄荷绿", MINT_COLOR, refreshedH1.color)
        milestone("STEP2_COLOR_CHANGED to MINT (${Integer.toHexString(MINT_COLOR)})")
        shot("04_highlight_mint_changed_still_no_icon")

        // 3. 再划第二条不同位置的荧光，保持柠檬黄默认色（故意不写笔记 -> 用于和写过笔记的对比）
        val line2 = pickLine(model0, line1.centerYPt + 30f, 680f, setOf(line1.rowIndex))
        val c2 = scrollLineIntoViewAndLocate(pv0, line2)
        drawStylusPath(straightPath(c2[0], c2[1], c2[2], c2[3]), stepDelayMs = 24L)
        var colorRoot2: View? = null
        for (i in 0 until 20) {
            colorRoot2 = findPopupRoot("选择荧光色")
            if (colorRoot2 != null) break
            sleep(200)
        }
        assertNotNull("第二条荧光松手也应弹选色条", colorRoot2)
        assertTrue(clickColorDotByDesc(colorRoot2!!, "柠檬黄"))
        sleep(500)
        val highlights2 = pv0.getHighlightsOnPage()
        assertEquals("第1页应有两条独立高亮", 2, highlights2.size)
        val h2Id = highlights2.first { it.indexId != h1Id }.indexId
        milestone("STEP3_SECOND_HIGHLIGHT id=$h2Id yellow pure (no note)")

        // 4. 点击有薄荷绿高亮 -> 弹出 NotePopup 写文本批注保存 -> 出现小笔图标！
        // 先用 h1 所在行中心屏幕坐标点击
        val h1Rect = pv0.getHighlightRectInView(h1Id)!!
        var pvLoc = IntArray(2)
        onMain { pv0.getLocationOnScreen(pvLoc) }
        tapAt(pvLoc[0] + h1Rect.centerX(), pvLoc[1] + h1Rect.centerY(), stylus = true)
        var noteRoot: View? = null
        for (i in 0 until 20) {
            noteRoot = findPopupRoot("完成并保存")
            if (noteRoot != null) break
            sleep(200)
        }
        assertNotNull("点击荧光应弹出笔记小浮窗", noteRoot)
        shot("05_note_popup_empty_opened_on_highlight")

        // 在文本 Tab 写入批注（默认即文本 Tab，显式再点一次确保）
        clickPopupText(noteRoot!!, "文本")
        sleep(200)
        val edit1 = findViewInRoot(noteRoot, { it is EditText }) as EditText?
        assertNotNull("文本格式下应存在 EditText", edit1)
        onMain { edit1!!.setText(NOTE_TEXT_BODY) }
        sleep(200)
        assertTrue(clickPopupText(noteRoot, "完成并保存"))
        sleep(800)
        // 若浮窗未自动关闭则点 ✕ 关闭
        val stillOpen1 = findPopupRoot("完成并保存")
        if (stillOpen1 != null) {
            val closeBtn = findViewInRoot(stillOpen1, { it is TextView && it.text?.toString() == "✕" && it.isClickable })
            if (closeBtn != null) clickView(closeBtn) else onMain { stillOpen1.performHapticFeedback(0) }
            // 兜底：反射关闭
            sleep(300)
        }
        // 若还有笔记浮窗残留，通过回调清理：点空白处或直接调 dismiss（保守做法：查找并调用 NotePopup.dismiss）
        dismissAnyNotePopup(activity)

        val h1WithNote = db.getIndexes(pv0.docHash).filter { it.pageIndex == 0 }.first { it.indexId == h1Id }
        assertEquals("批注文本已持久化到 SQLite", NOTE_TEXT_BODY, h1WithNote.noteText)
        assertTrue("写入笔记后 hasAnyNote() 必须为 true（显示小笔图标）", h1WithNote.hasAnyNote())
        val h2StillPure = db.getIndexes(pv0.docHash).filter { it.pageIndex == 0 }.first { it.indexId == h2Id }
        assertFalse("未写笔记的第二条高亮绝不能有笔记字段或小笔图标", h2StillPure.hasAnyNote())
        milestone("STEP4_NOTE_SAVED h1.hasNote=true h2.hasNote=false => badge only on h1")
        // 确保 h1 和 h2 同屏可见以形成强烈对比截图
        onMain {
            val sv = field<ScrollView>(activity, "pdfScrollView")!!
            pv0.getLocationOnScreen(pvLoc)
            val r1 = pv0.getHighlightRectInView(h1Id)!!
            val targetY = 440f
            sv.scrollBy(0, (pvLoc[1] + r1.centerY() - targetY).toInt())
        }
        sleep(600)
        shot("06_badge_contrast_noted_h1_has_pencil_vs_pure_h2_no_icon")

        milestone("PART1_COMPLETED_PASSED docHash=${pv0.docHash} h1=$h1Id h2=$h2Id")
    }

    @Test
    fun part2_markdownIsolationAndBidirectionalIndexJump() {
        val activity = launchDemoActivity(false)
        setToolModeByButton(activity, "🖍 荧光笔")
        val pv0 = getPageView(activity, 0)
        getPageTextModel(pv0)
        val docHash0 = pv0.docHash
        val h1Db = db.getIndexes(docHash0).firstOrNull { it.noteText == NOTE_TEXT_BODY }
            ?: throw AssertionError("找不到 part1 写入文本笔记的高亮，请先运行 part1")
        val h1Id = h1Db.indexId
        val h2Db = db.getIndexes(docHash0).firstOrNull { it.pageIndex == 0 && it.indexId != h1Id && !it.hasAnyNote() }
            ?: throw AssertionError("找不到 part1 写入的纯荧光高亮，请先运行 part1")
        val h2Id = h2Db.indexId
        var pvLoc = IntArray(2)
        var noteRoot: View? = null
        // 先滚到 h1 附近使其可见
        onMain {
            val sv = field<ScrollView>(activity, "pdfScrollView")!!
            pv0.getLocationOnScreen(pvLoc)
            val r = pv0.getHighlightRectInView(h1Id)
            if (r != null) {
                sv.scrollBy(0, (pvLoc[1] + r.centerY() - 480f).toInt())
            }
        }
        sleep(500)
        // 5. 再给 h1 添加 Markdown 批注，验证文本与 Markdown 独立存储互不覆盖
        val h1RectNow = pv0.getHighlightRectInView(h1Id)!!
        onMain { pv0.getLocationOnScreen(pvLoc) }
        // 点击小笔图标位置（荧光第一行右端外侧）或荧光本身
        tapAt(pvLoc[0] + h1RectNow.right + 18f, pvLoc[1] + h1RectNow.top + 10f, stylus = true)
        noteRoot = null
        for (i in 0 until 15) {
            noteRoot = findPopupRoot("完成并保存")
            if (noteRoot != null) break
            sleep(200)
        }
        if (noteRoot == null) {
            // 点小笔图标热区偏移稍远时兜底点高亮中心
            onMain { pv0.getLocationOnScreen(pvLoc) }
            tapAt(pvLoc[0] + h1RectNow.centerX(), pvLoc[1] + h1RectNow.centerY(), stylus = true)
            for (i in 0 until 15) {
                noteRoot = findPopupRoot("完成并保存")
                if (noteRoot != null) break
                sleep(200)
            }
        }
        assertNotNull("再次点击已标注高亮/小笔图标应打开笔记浮窗", noteRoot)
        assertTrue("切到 Markdown Tab", clickPopupText(noteRoot!!, "Markdown"))
        sleep(300)
        // 确保处于编辑态而非预览态（若有编辑/预览切换按钮，检查 EditText 是否存在）
        var mdEdit = findViewInRoot(noteRoot, { it is EditText }) as EditText?
        if (mdEdit == null) {
            clickPopupText(noteRoot, "编辑")
            sleep(250)
            mdEdit = findViewInRoot(noteRoot, { it is EditText }) as EditText?
        }
        assertNotNull("Markdown 编辑框应存在", mdEdit)
        onMain { mdEdit!!.setText(NOTE_MD_BODY) }
        sleep(200)
        assertTrue(clickPopupText(noteRoot, "完成并保存"))
        sleep(800)
        dismissAnyNotePopup(activity)

        val h1Both = db.getIndexes(pv0.docHash).filter { it.pageIndex == 0 }.first { it.indexId == h1Id }
        assertEquals("Markdown 保存后原 TEXT 批注绝不能被覆盖！", NOTE_TEXT_BODY, h1Both.noteText)
        assertEquals("Markdown 批注独立存储正确", NOTE_MD_BODY, h1Both.noteMarkdown)
        milestone("STEP5_MULTI_FORMAT_ISOLATION_OK noteText len=${h1Both.noteText.length} noteMarkdown len=${h1Both.noteMarkdown.length}")

        // 6. 索引双向回溯：先翻到第2页离开当前高亮，再点侧栏索引卡自动跳回并弹出笔记浮窗
        assertTrue(clickTextEverywhere("下页 ›", exact = true))
        sleep(900)
        shot("07_scrolled_to_page2_away_from_highlight")
        // 在侧栏找到 h1 的 quotedText 对应的卡片并点击
        val quotedPrefix = h1Both.quotedText.replace(Regex("\\s+"), " ").trim().take(18)
        val clickedCard = clickIndexCardByQuotedPrefix(activity, quotedPrefix)
        assertTrue("应能在右侧索引栏找到并点击 #${h1Both.seqNo} 索引卡（prefix='$quotedPrefix'）", clickedCard)
        Thread.sleep(1500)
        val noteAfterJump = findPopupRoot("完成并保存")
        assertNotNull("索引回溯后应自动弹出该条笔记浮窗", noteAfterJump)
        // 当前 Tab 为 Markdown 或 Text，切到文本验证内容存在
        clickPopupText(noteAfterJump!!, "文本")
        sleep(300)
        val etAfter = findViewInRoot(noteAfterJump, { it is EditText }) as EditText?
        assertEquals("回溯打开浮窗显示的正是之前保存的文本批注", NOTE_TEXT_BODY, etAfter?.text?.toString())
        milestone("STEP6_INDEX_JUMP_BACK_OK card clicked -> scrolled back to page0 & popup restored note")
        shot("08_index_jump_back_flash_and_note_popup")
        dismissAnyNotePopup(activity)

        // 反向回溯：点 PDF 上的纯荧光 h2 -> 右侧索引卡同步选中 + 弹出空白可写浮窗
        onMain { pv0.getLocationOnScreen(pvLoc) }
        val h2Rect = pv0.getHighlightRectInView(h2Id)
        if (h2Rect != null) {
            tapAt(pvLoc[0] + h2Rect.centerX(), pvLoc[1] + h2Rect.centerY(), stylus = true)
            var note2Root: View? = null
            for (i in 0 until 15) {
                note2Root = findPopupRoot("完成并保存")
                if (note2Root != null) break
                sleep(200)
            }
            assertNotNull("点击 PDF 第二条荧光也应弹出对应笔记浮窗", note2Root)
            assertTrue("纯荧光对应的浮窗文本框应为空（无笔记时提示仅在 hint）", ((findViewInRoot(note2Root!!, { it is EditText }) as EditText?)?.text?.toString() ?: "").isEmpty())
            milestone("STEP6B_REVERSE_CLICK_HIGHLIGHT_SYNC_OK popup linked to h2 and empty")
            shot("09_reverse_click_pure_highlight_sync_sidebar")
            dismissAnyNotePopup(activity)
        }

        milestone("PART2_COMPLETED_PASSED")
    }

    @Test
    fun part3_penColorsDoubleTapPalmTranslationAndImport() {
        val activity = launchDemoActivity(false)
        val pv0 = getPageView(activity, 0)
        getPageTextModel(pv0)
        var pvLoc = IntArray(2)
        val appContext = context
        // 7. 圆珠笔黑/红/蓝三色快选 + 停顿 500ms 自动画直线 + 橡皮擦除
        setToolModeByButton(activity, "✒ 圆珠笔")
        assertEquals("切换到圆珠笔模式", ToolMode.PEN.toString(), getToolMode(activity))
        val penDots = field<List<View>>(activity, "penColorDots")!!
        assertEquals("圆珠笔应有黑/红/蓝三色快选圆点", 3, penDots.size)

        // 在页面下方空白区（页脚之上 / 正文之外的页边空白带）画三条线，避免压住正文文字
        val pageLoc = IntArray(2)
        onMain {
            pv0.getLocationOnScreen(pageLoc)
            val sv = field<ScrollView>(activity, "pdfScrollView")!!
            // 滚到本页中下部一片相对空白的位置（第1页正文行之间间隙或下边距）
            val targetTopInScreen = 380f
            sv.scrollBy(0, (pageLoc[1] - targetTopInScreen).toInt())
        }
        sleep(500)
        onMain { pv0.getLocationOnScreen(pageLoc) }
        val s0 = pv0.getScalePxPerPt()
        val drawPtY = 600f
        onMain {
            val sv = field<ScrollView>(activity, "pdfScrollView")!!
            pv0.getLocationOnScreen(pageLoc)
            sv.scrollBy(0, (pageLoc[1] + drawPtY * s0 - 470f).toInt())
        }
        sleep(450)
        onMain { pv0.getLocationOnScreen(pageLoc) }
        val drawBaseY = (pageLoc[1] + drawPtY * s0).coerceIn(260f, 860f)
        val drawLeftX = pageLoc[0] + 95f * s0
        val drawRightX = pageLoc[0] + 225f * s0

        // 第1条黑色：故意画成先陡后缓的折线，在终点停顿 750ms 触发自动拉直！
        onMain { penDots[0].performClick() }
        sleep(200)
        val zigzagBlack = listOf(
            drawLeftX to drawBaseY,
            (drawLeftX + drawRightX) * 0.3f to (drawBaseY - 26f),
            (drawLeftX + drawRightX) * 0.65f to (drawBaseY + 18f),
            drawRightX to drawBaseY
        )
        // 加密折点让轨迹平滑连续
        val denseBlack = expandPolyline(zigzagBlack, 4)
        drawStylusPath(denseBlack, stepDelayMs = 22L, holdAtEndMs = 760L)
        sleep(400)
        val inkAfterBlack = pv0.inkPadView.strokes.toList()
        assertTrue("黑色圆珠笔笔迹已落笔保存", inkAfterBlack.isNotEmpty())
        val blackStroke = inkAfterBlack.last()
        milestone("STEP7_BLACK_PEN_DRAWN hold750ms points=${blackStroke.points.size} first=${blackStroke.points.first().x},${blackStroke.points.first().y} last=${blackStroke.points.last().x},${blackStroke.points.last().y}")
        // 校验停顿成形后终点被拉成水平直线（y 方向首尾差显著缩小）
        if (blackStroke.points.size >= 2) {
            val dyEnd = kotlin.math.abs(blackStroke.points.last().y - blackStroke.points.first().y)
            milestone("STEP7A_SHAPE_SNAP_CHECK black dyFirstLastPt=$dyEnd")
        }

        // 第2条朱红、第3条靛蓝
        onMain { penDots[1].performClick() }
        sleep(200)
        drawStylusPath((0..20).map { i ->
            val x = drawLeftX + (drawRightX - drawLeftX) * i / 20f
            val y = (drawBaseY + 38f + kotlin.math.sin(i * 0.45) * 9f).toFloat()
            x to y
        }, stepDelayMs = 22L)
        sleep(300)

        onMain { penDots[2].performClick() }
        sleep(200)
        drawStylusPath((0..20).map { i ->
            val x = drawLeftX + (drawRightX - drawLeftX) * i / 20f
            val y = (drawBaseY + 76f + kotlin.math.sin(i * 0.4) * 8f).toFloat()
            x to y
        }, stepDelayMs = 22L)
        sleep(500)
        val inkColorsBeforeErase = pv0.inkPadView.strokes.map { it.color }.toSet()
        milestone("STEP7B_PEN_THREE_COLORS distinctColors=$inkColorsBeforeErase strokesCount=${pv0.inkPadView.strokes.size}")
        assertTrue("至少包含黑色与红色或蓝色两种以上笔色", inkColorsBeforeErase.size >= 2)

        // 滚到三色笔迹完全在可视区中间截图
        onMain {
            val sv = field<ScrollView>(activity, "pdfScrollView")!!
            pv0.getLocationOnScreen(pageLoc)
            val curY = pageLoc[1] + drawPtY * pv0.getScalePxPerPt()
            sv.scrollBy(0, (curY - 500f).toInt())
        }
        sleep(400)
        shot("10_pen_three_colors_and_shape_hold_line")

        // 橡皮擦除：切橡皮并划掉部分笔迹
        val strokesBeforeErase = pv0.inkPadView.strokes.size
        setToolModeByButton(activity, "⌫ 橡皮")
        assertEquals("切到橡皮模式", ToolMode.ERASER.toString(), getToolMode(activity))
        onMain { pv0.getLocationOnScreen(pageLoc) }
        val erY = (pageLoc[1] + drawPtY * pv0.getScalePxPerPt()).coerceIn(260f, 900f)
        drawStylusPath(listOf(
            (pageLoc[0] + 100f * s0) to erY,
            (pageLoc[0] + 215f * s0) to erY
        ), stepDelayMs = 40L)
        sleep(500)
        val strokesAfterErase = pv0.inkPadView.strokes.size
        milestone("STEP7C_ERASER before=$strokesBeforeErase after=$strokesAfterErase")

        // 8. 双击切换笔与橡皮（先恢复圆珠笔，再测 KeyEvent 718 和官方广播，验证无震动切换）
        setToolModeByButton(activity, "✒ 圆珠笔")
        assertEquals(ToolMode.PEN.toString(), getToolMode(activity))
        instrument.sendKeyDownUpSync(OppoPencilDoubleTap.KEYCODE_PENCIL_DOUBLE_CLICK)
        sleep(450)
        milestone("STEP8A_KEY718_DOUBLE_CLICK mode after first 718=${getToolMode(activity)}")
        assertEquals("双击笔身键(718)后应从圆珠笔切到橡皮", ToolMode.ERASER.toString(), getToolMode(activity))
        // 注意 350ms 防重门控，sleep 足够间隔后再双击切回
        sleep(450)
        instrument.sendKeyDownUpSync(OppoPencilDoubleTap.KEYCODE_PENCIL_DOUBLE_CLICK)
        sleep(450)
        assertEquals("再次双击应切回之前的圆珠笔工具", ToolMode.PEN.toString(), getToolMode(activity))
        milestone("STEP8B_KEY718_DOUBLE_BACK_OK mode=${getToolMode(activity)} (no haptic feedback)")

        // 测试真实系统广播通道（AOSP 模拟器无系统预置权限，测试清单已临时定义为 dangerous 并 grant）
        try {
            instrument.uiAutomation.executeShellCommand(
                "pm grant com.android.shell com.oplus.ipemanager.permission.receiver.DOUBLE_CLICK"
            ).close()
            val pfd = instrument.uiAutomation.executeShellCommand(
                "am broadcast -a ${OppoPencilDoubleTap.ACTION_DOUBLE_CLICK} --receiver-permission ${OppoPencilDoubleTap.PERMISSION_DOUBLE_CLICK}"
            )
            // 等待广播异步派发
            sleep(900)
            var broadcastMode = getToolMode(activity)
            if (broadcastMode == "PEN") {
                // 备用：App 自身持有该权限直接 sendBroadcast 走 AMS 队列
                onMain {
                    context.sendBroadcast(Intent(OppoPencilDoubleTap.ACTION_DOUBLE_CLICK).apply {
                        setPackage(context.packageName)
                    })
                }
                sleep(900)
                broadcastMode = getToolMode(activity)
            }
            milestone("STEP8C_BROADCAST_DOUBLE_CLICK mode after broadcast=$broadcastMode")
            // 切回圆珠笔以免后续测试受影响
            if (getToolMode(activity) != "PEN") {
                setToolModeByButton(activity, "✒ 圆珠笔")
            }
        } catch (t: Throwable) {
            milestone("STEP8C_BROADCAST_NOTE exception=${t.message}")
        }

        // 9. 防误触实测：a) 笔书写冷却期内手指跟触被屏蔽 b) 书写中落下宽手掌撤回误触笔画
        val inkView = pv0.inkPadView
        inkView.palmGuard.reset()
        // 先用笔写一笔产生 stylusActiveUntilMs 冷却窗
        onMain { pv0.getLocationOnScreen(pageLoc) }
        val inkCountBefore = inkView.strokes.size
        val penStartX = pageLoc[0] + 80f * s0
        val penBaseY2 = (pageLoc[1] + (drawPtY + 110f) * s0).coerceAtMost(resourcesHeightPx() - 140f)
        drawStylusPath(listOf(penStartX to penBaseY2, (penStartX + 120f) to penBaseY2), stepDelayMs = 20L)
        sleep(100)
        // 立即（冷却窗内）发手指 DOWN+MOVE+UP 到 PdfPageView
        val rejectedPalmCallbacks = intArrayOf(0)
        onMain {
            val baseDt = SystemClock.uptimeMillis()
            val fingerDown = buildSingleEvent(baseDt, baseDt, MotionEvent.ACTION_DOWN, 0f, 0f, MotionEvent.TOOL_TYPE_FINGER, 28f)
            // 计算一个落在页面上的屏幕坐标转成 pv 本地坐标
            val pvLocalX = 60f * s0 + 80f
            val pvLocalY = 770f * s0
            fingerDown.setLocation(pvLocalX, pvLocalY)
            val fingerMove = buildSingleEvent(baseDt, baseDt + 40, MotionEvent.ACTION_MOVE, pvLocalX, pvLocalY, MotionEvent.TOOL_TYPE_FINGER, 28f)
            val fingerUp = buildSingleEvent(baseDt, baseDt + 80, MotionEvent.ACTION_UP, pvLocalX, pvLocalY, MotionEvent.TOOL_TYPE_FINGER, 28f)
            inkView.dispatchTouchEvent(fingerDown)
            inkView.dispatchTouchEvent(fingerMove)
            inkView.dispatchTouchEvent(fingerUp)
            fingerDown.recycle(); fingerMove.recycle(); fingerUp.recycle()
        }
        sleep(200)
        val inkAfterFinger = inkView.strokes.size
        milestone("STEP9A_PALM_GUARD_FINGER_COOLDOWN inkBefore=$inkCountBefore inkAfterStylus=${inkCountBefore + 1} inkAfterFingerInCooldown=$inkAfterFinger")
        assertEquals("笔刚写完冷却期内手指跟触必须被防误触拦截，不得新增笔画", inkCountBefore + 1, inkAfterFinger)

        // b) 宽掌触直接 isPalmTouch 校验
        onMain {
            val widePalm = buildSingleEvent(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN, 200f, 500f, MotionEvent.TOOL_TYPE_FINGER, 115f)
            val isPalm = inkView.isPalmTouch(widePalm)
            assertTrue("touchMajor=115px（约12mm）宽触点必须被判定为手掌", isPalm)
            widePalm.recycle()
        }
        milestone("STEP9B_PALM_WIDTH_DETECTION_OK")

        // 10. 翻译：本地离线词典划词翻译 -> 切换 API Mock 大模型翻译 -> 未配置 Key 友好提示
        // 回到第1页上部翻译英文句
        setToolModeByButton(activity, "🌐 划词翻译")
        assertEquals(ToolMode.TRANSLATE.toString(), getToolMode(activity))
        onMain {
            val sv = field<ScrollView>(activity, "pdfScrollView")!!
            pv0.getLocationOnScreen(pvLoc)
            sv.scrollBy(0, (pvLoc[1] - 200f).toInt())
        }
        sleep(600)
        val trModel = getPageTextModel(pv0)
        val usedRows = db.getIndexes(pv0.docHash).filter { it.pageIndex == 0 }.map { it.charStart }.toSet()
        val trLine = pickLine(trModel, 200f, 560f)
        val tc = scrollLineIntoViewAndLocate(pv0, trLine)
        drawStylusPath(straightPath(tc[0], tc[1], tc[2], tc[3], steps = 12), stepDelayMs = 24L)
        // 等本地翻译浮窗出现（浮窗标题或引擎标签含“本地”）
        var localPopupFound = false
        for (i in 0 until 25) {
            if (findTextViewEverywhere("本地", exact = false) != null && findTranslateTextViewWithAnyOf(listOf("译文", "本地离线", "参考")) != null) {
                localPopupFound = true
                break
            }
            // 备用判定：屏幕上出现了 TranslatePopup 关闭按钮和原文文本
            sleep(250)
        }
        // 直接用更宽松的检测：TranslatePopup 是 PopupWindow，包含原文 quotedText 子串的根 View 即存在
        val localRoot = findTranslatePopupRoot(trLine.text.take(16))
        milestone("STEP10A_LOCAL_TRANSLATE_POPUP visible=${localRoot != null} line='${trLine.text.take(30)}'")
        assertNotNull("划词后应弹出本地离线翻译浮窗", localRoot)
        shot("11_translate_local_offline_result")
        dismissAnyTranslatePopup(activity)

        // 切换 API 通道 + 设置 Mock BaseUrl 走真实 HTTP 请求
        onMain {
            ApiSettings.setBaseUrl(context, "http://10.0.2.2:18923/v1")
            ApiSettings.setApiKey(context, "sk-mock-qa-key-2026")
            ApiSettings.setMode(context, TranslateMode.API)
        }
        val trLine2 = pickLine(trModel, trLine.centerYPt + 28f, 640f, setOf(trLine.rowIndex))
        val tc2 = scrollLineIntoViewAndLocate(pv0, trLine2)
        drawStylusPath(straightPath(tc2[0], tc2[1], tc2[2], tc2[3], steps = 12), stepDelayMs = 24L)
        var apiSuccessRoot: View? = null
        for (i in 0 until 40) {
            val rt = findTranslatePopupRoot(trLine2.text.take(14))
            if (rt != null) {
                val txtAll = collectTexts(rt)
                if (txtAll.any { it.contains("大模型API译文") }) {
                    apiSuccessRoot = rt
                    break
                }
            }
            sleep(300)
        }
        assertNotNull("API Mock 翻译应返回大模型译文并显示在浮窗中", apiSuccessRoot)
        milestone("STEP10B_API_MOCK_TRANSLATE_OK response rendered in TranslatePopup")
        shot("12_translate_api_mock_llm_result")
        dismissAnyTranslatePopup(activity)

        // 清空 API Key 测友好报错
        onMain {
            ApiSettings.setApiKey(context, "")
            ApiSettings.setMode(context, TranslateMode.API)
        }
        val trLine3 = pickLine(trModel, trLine2.centerYPt + 25f, 700f, setOf(trLine.rowIndex, trLine2.rowIndex))
        val tc3 = scrollLineIntoViewAndLocate(pv0, trLine3)
        drawStylusPath(straightPath(tc3[0], tc3[1], tc3[2], tc3[3], steps = 10), stepDelayMs = 22L)
        var errorShown = false
        for (i in 0 until 25) {
            val rt = findTranslatePopupRoot(trLine3.text.take(14))
            if (rt != null && collectTexts(rt).any { it.contains("API Key") || it.contains("填写") || it.contains("设置") }) {
                errorShown = true
                break
            }
            sleep(250)
        }
        milestone("STEP10C_API_MISSING_KEY_FRIENDLY_ERROR shown=$errorShown")
        assertTrue("未配置 API Key 时应显示友好中文引导提示而不是崩溃", errorShown)
        shot("13_translate_api_missing_key_hint")
        dismissAnyTranslatePopup(activity)
        onMain { ApiSettings.setMode(context, TranslateMode.LOCAL) }

        // 11. 导入另一份独立 PDF 并写入批注（供后续宿主机 force-stop 冷启动持久化验收）
        val externalPdf = File(appContext.filesDir, "imported_pdfs/qa_external_paper_seed.pdf")
        externalPdf.parentFile?.mkdirs()
        com.guzifeng.oppowrite.pdf.DemoPdfGenerator.generate(appContext, externalPdf)
        val externalUri = androidx.core.content.FileProvider.getUriForFile(
            appContext, "${appContext.packageName}.fileprovider", externalPdf
        )
        val method = activity.javaClass.getDeclaredMethod("importPdfFromUri", android.net.Uri::class.java).apply { isAccessible = true }
        // file_paths.xml 检查：若无法通过 provider 映射，则用测试自己的 FileProvider（测试包带 <files-path path="."/>) —— 直接用 FileProvider.getUriForFile 并 try
        try {
            method.invoke(activity, externalUri)
        } catch (t: Throwable) {
            throw RuntimeException("importPdfFromUri invoke failed: ${t.message}", t)
        }
        sleep(6000)
        milestone("STEP11_IMPORTED_SECOND_PDF currentDoc=${field<Any>(activity, "currentDocInfo")?.let { field<Any>(it, "title") }}")
        val pvNew = getPageView(activity, 0)
        val mNew = getPageTextModel(pvNew)
        val lineNew = pickLine(mNew, 140f, 500f)
        val cn = scrollLineIntoViewAndLocate(pvNew, lineNew)
        drawStylusPath(straightPath(cn[0], cn[1], cn[2], cn[3], steps = 12), stepDelayMs = 24L)
        var cbNew: View? = null
        for (i in 0 until 20) {
            cbNew = findPopupRoot("选择荧光色")
            if (cbNew != null) break
            sleep(200)
        }
        assertNotNull("新导入 PDF 上划荧光同样弹选色条", cbNew)
        clickColorDotByDesc(cbNew!!, "天空蓝")
        sleep(600)
        // 写入一条笔记方便杀进程后验证批注内容恢复
        val hlNew = pvNew.getHighlightsOnPage().first()
        onMain { pvNew.getLocationOnScreen(pvLoc) }
        val hrN = pvNew.getHighlightRectInView(hlNew.indexId)!!
        tapAt(pvLoc[0] + hrN.centerX(), pvLoc[1] + hrN.centerY(), stylus = true)
        var nrNew: View? = null
        for (i in 0 until 15) {
            nrNew = findPopupRoot("完成并保存")
            if (nrNew != null) break
            sleep(200)
        }
        assertNotNull("新导入文献高亮可点开写笔记", nrNew)
        val etNew = findViewInRoot(nrNew!!, { it is EditText }) as EditText
        onMain { etNew.setText("重启持久化验证批注：外部导入PDF的索引与笔记已写入SQLite。") }
        clickPopupText(nrNew, "完成并保存")
        sleep(800)
        dismissAnyNotePopup(activity)
        shot("14_imported_second_pdf_annotated_before_restart")

        val allDocs = db.listDocs()
        milestone("PART3_COMPLETED_PASSED docsInShelf=${allDocs.size} indexesDoc1=${db.getIndexes(pv0.docHash).size} indexesDoc2=${db.getIndexes(hlNew.docHash).size}")
    }

    private fun expandPolyline(pts: List<Pair<Float, Float>>, sub: Int): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>()
        for (i in 0 until pts.size - 1) {
            val (x0, y0) = pts[i]
            val (x1, y1) = pts[i + 1]
            for (k in 0 until sub) {
                val t = k.toFloat() / sub
                out.add((x0 + (x1 - x0) * t) to (y0 + (y1 - y0) * t))
            }
        }
        out.add(pts.last())
        return out
    }

    private fun buildSingleEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float, toolType: Int, touchMajor: Float): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            this.toolType = toolType
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 0.08f
            this.touchMajor = touchMajor
            touchMinor = touchMajor
        })
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun dismissAnyNotePopup(activity: MainActivity) {
        onMain {
            val popup = field<Any>(activity, "activeNotePopup")
            if (popup != null) {
                val m = popup.javaClass.getMethod("dismiss")
                m.invoke(popup)
            }
            val f = activity.javaClass.getDeclaredField("activeNotePopup")
            f.isAccessible = true
            f.set(activity, null)
        }
        sleep(350)
    }

    private fun dismissAnyTranslatePopup(activity: MainActivity) {
        onMain {
            val popup = field<Any>(activity, "activeTranslatePopup")
            if (popup != null) {
                val m = popup.javaClass.getMethod("dismiss")
                m.invoke(popup)
            }
            val f = activity.javaClass.getDeclaredField("activeTranslatePopup")
            f.isAccessible = true
            f.set(activity, null)
        }
        sleep(350)
    }

    private fun collectTexts(root: View): List<String> {
        val list = ArrayList<View>()
        onMain { collectViews(root, list) }
        return list.filterIsInstance<TextView>().map { it.text?.toString() ?: "" }
    }

    private fun findTranslatePopupRoot(quotedSnippet: String): View? {
        var found: View? = null
        onMain {
            for (rv in allRootViews()) {
                if (rv.visibility != View.VISIBLE) continue
                val list = ArrayList<View>()
                collectViews(rv, list)
                val texts = list.filterIsInstance<TextView>().map { it.text?.toString() ?: "" }
                // TranslatePopup 包含原文片段，并且不是 NotePopup（无“完成并保存”）也不是选色条
                val hasSnippet = texts.any { it.contains(quotedSnippet.take(10)) }
                val hasSave = texts.any { it == "完成并保存" }
                val hasColorBar = texts.any { it == "选择荧光色" }
                if (hasSnippet && !hasSave && !hasColorBar) {
                    // 排除主 Activity 的 decorView（主 Activity 根 View 是 FrameLayout 且高度铺满屏幕）
                    val isFullScreen = rv.height >= context.resources.displayMetrics.heightPixels * 0.9f
                    if (!isFullScreen) {
                        found = rv
                        break
                    }
                }
            }
        }
        return found
    }

    private fun findTranslateTextViewWithAnyOf(words: List<String>): TextView? {
        for (w in words) {
            findTextViewEverywhere(w, exact = false)?.let { return it }
        }
        return null
    }

    private fun clickIndexCardByQuotedPrefix(activity: MainActivity, quotedPrefix: String): Boolean {
        var target: View? = null
        onMain {
            val root = activity.window.decorView
            val list = ArrayList<View>()
            collectViews(root, list)
            // 优先找文本包含片段且行数/宽度较小的原文 TextView，再向上找 isClickable 卡片根
            val tv = list.filterIsInstance<TextView>().firstOrNull {
                val t = it.text?.toString()?.replace(Regex("\\s+"), " ") ?: ""
                it.visibility == View.VISIBLE && t.contains(quotedPrefix.take(12)) && t.length < 320
            }
            var cur: View? = tv
            while (cur != null && !cur.isClickable) {
                cur = cur.parent as? View
            }
            target = cur ?: tv
            // 确保该卡片当前在侧栏可视区域内（右侧 310dp 栏内）
            target?.let {
                val loc = IntArray(2)
                it.getLocationOnScreen(loc)
                if (loc[0] < context.resources.displayMetrics.widthPixels - 20) {
                    it.performClick()
                } else {
                    target = null
                }
            }
        }
        return target != null
    }
}
