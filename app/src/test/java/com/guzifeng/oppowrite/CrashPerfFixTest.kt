package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.ui.SidebarDiff
import com.guzifeng.oppowrite.ui.popup.NotePopupStateMachine
import com.guzifeng.oppowrite.util.PageWindowPlanner
import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * v1.1.2 闪退与卡顿治理回归测试（纯 JVM，无需 Android 运行时）。
 */
class CrashPerfFixTest {

    // ---------- 1. 笔记浮窗生命周期状态机：杜绝重入重复回调与删除回写 ----------

    @Test
    fun notePopupStateMachine_externalDismiss_firesSaveAndDismissOnce() {
        val sm = NotePopupStateMachine()
        sm.onShow("idx-1")
        assertTrue(sm.canPop())

        val ext = sm.onWindowDismissed()
        assertTrue(ext.shouldWriteBack)
        assertTrue(ext.shouldSaveCallback)
        assertTrue(ext.shouldDismissCallback)
        assertFalse(ext.dismissWindow)
        assertFalse(sm.canPop())

        // 模拟宿主随后再调 dismiss 触发的重复事件
        val again = sm.onWindowDismissed()
        assertFalse(again.shouldSaveCallback)
        assertFalse(again.shouldDismissCallback)
    }

    @Test
    fun notePopupStateMachine_codeCloseThenWindowCallback_doesNotDoubleFire() {
        val sm = NotePopupStateMachine()
        sm.onShow("idx-2")
        val first = sm.onCloseRequested(notifySave = true)
        assertTrue(first.dismissWindow)
        assertTrue(first.shouldSaveCallback)
        assertTrue(first.shouldDismissCallback)

        // 代码 dismiss() 同步触发的 OnDismissListener 绝不能再回调一次
        val second = sm.onWindowDismissed()
        assertFalse(second.shouldWriteBack)
        assertFalse(second.shouldSaveCallback)
        assertFalse(second.shouldDismissCallback)
    }

    @Test
    fun notePopupStateMachine_deleteFlow_neverWritesBackOrSaves() {
        val sm = NotePopupStateMachine()
        sm.onShow("idx-delete")
        sm.markSuppressNextSave()
        val close = sm.onCloseRequested(notifySave = false, isDelete = true)
        assertFalse(close.shouldWriteBack)
        assertFalse(close.shouldSaveCallback)
        assertTrue(close.dismissWindow)

        // 迟到的 OnDismissListener 同样不得保存
        val late = sm.onWindowDismissed()
        assertFalse(late.shouldWriteBack)
        assertFalse(late.shouldSaveCallback)
    }

    @Test
    fun notePopupStateMachine_repeatedReopenSwitchLoop_staysHealthy() {
        val sm = NotePopupStateMachine()
        var saves = 0
        var dismisses = 0
        // 模拟用户在同一页反复点击高亮 A、B、关弹窗再点、切别的页等 60 次循环
        repeat(60) { round ->
            val id = "hl-$round"
            sm.onShow(id)
            assertTrue(sm.canPop())
            assertEquals(id, sm.currentIndexId)
            val decision = sm.onWindowDismissed()
            if (decision.shouldSaveCallback) saves++
            if (decision.shouldDismissCallback) dismisses++
            assertFalse(sm.canPop())
        }
        assertEquals(60, saves)
        assertEquals(60, dismisses)
    }

    // ---------- 2. 右侧索引栏增量 Diff：顺序不变绝不 removeAllViews ----------

    @Test
    fun sidebarDiff_unchangedOrder_needsNoReorder() {
        val old = listOf("a", "b", "c")
        val plan = SidebarDiff.plan(old, listOf("a", "b", "c"))
        assertFalse(plan.needsReorder)
        assertTrue(plan.toCreateIds.isEmpty())
        assertTrue(plan.toRemoveIds.isEmpty())
        assertEquals(listOf("a", "b", "c"), plan.newOrder)
    }

    @Test
    fun sidebarDiff_insertAndDelete_computesExactDelta() {
        val plan = SidebarDiff.plan(listOf("a", "b", "c"), listOf("c", "d", "a"))
        assertTrue(plan.needsReorder)
        assertEquals(listOf("b"), plan.toRemoveIds)
        assertEquals(listOf("d"), plan.toCreateIds)
        assertEquals(listOf("c", "d", "a"), plan.newOrder)
    }

    @Test
    fun sidebarDiff_duplicateIds_areDeduplicatedToPreventParentCrash() {
        val plan = SidebarDiff.plan(listOf("a"), listOf("b", "b", "a", "a"))
        assertEquals(listOf("b", "a"), plan.newOrder)
        assertEquals(listOf("b"), plan.toCreateIds)
    }

    // ---------- 3. 长文档页面挂载窗口规划：只挂载附近页，保护弹窗所在页 ----------

    @Test
    fun pageWindowPlanner_boundariesAndProtection_workCorrectly() {
        val pageCount = 500
        assertEquals(0..3, PageWindowPlanner.mountRange(0, pageCount))
        assertEquals(248..253, PageWindowPlanner.mountRange(250, pageCount))
        assertEquals(497..499, PageWindowPlanner.mountRange(499, pageCount))
        assertEquals(IntRange.EMPTY, PageWindowPlanner.mountRange(0, 0))

        assertFalse(PageWindowPlanner.shouldUnload(250, centerPage = 250, pageCount = pageCount))
        assertTrue(PageWindowPlanner.shouldUnload(300, centerPage = 250, pageCount = pageCount))
        // 即使距离很远，正在显示浮窗的保护页也不卸载
        assertFalse(
            PageWindowPlanner.shouldUnload(
                300, centerPage = 250, pageCount = pageCount, protectedPages = setOf(300)
            )
        )
    }

    @Test
    fun pageWindowPlanner_findCenterPage_hitsVisiblePage() {
        val tops = intArrayOf(0, 1000, 2000, 3000)
        val bottoms = intArrayOf(950, 1950, 2950, 3950)
        // viewportHeight = 800, scrollY = 2050 -> viewCenter = 2050 + 280 = 2330，落在第 3 页(索引2)
        assertEquals(2, PageWindowPlanner.findCenterPage(2050, 800, tops, bottoms))
        assertEquals(0, PageWindowPlanner.findCenterPage(0, 800, tops, bottoms))
        assertEquals(0, PageWindowPlanner.findCenterPage(0, 800, intArrayOf(), intArrayOf()))
    }

    // ---------- 4. 手写笔画写盘去抖与合并队列：高频书写不狂写 SQLite，切页/退出不丢 ----------

    @Test
    fun mergeWindow_mergesRepeatedTouchesAndDrainsDueOnly() {
        val mw = WorkThreads.MergeWindow(debounceMs = 500L)
        mw.touch(3, 1000L)
        mw.touch(3, 1200L)
        mw.touch(5, 1100L)
        assertTrue(mw.hasPending(3))
        // 第5页 1100+500=1600ms 先到期；第3页最后 touch 在 1200ms，1700ms 才到期
        assertTrue(mw.drainDue(1599L).isEmpty())
        assertEquals(listOf(5), mw.drainDue(1600L))
        assertTrue(mw.hasPending(3))
        assertEquals(listOf(3), mw.drainDue(1700L))
        assertFalse(mw.hasPending(3))
        assertFalse(mw.hasPending(5))
    }

    @Test
    fun inkSaveQueue_coalescesBurstsAndFlushAllPersistsRemainder() = runBlocking {
        val writeCount = AtomicInteger(0)
        val lastValueForPage = HashMap<Int, Int>()
        val queue = WorkThreads.InkSaveQueue<Int>(debounceMs = 150L) { page, value ->
            synchronized(lastValueForPage) {
                writeCount.incrementAndGet()
                lastValueForPage[page] = value
            }
        }

        // 连续书写 12 次同一页，每次间隔 20ms，总时长 240ms 跨越了一次 debounce 后稳定
        repeat(12) { i ->
            queue.submit(pageIndex = 0, payload = i)
            delay(20L)
        }
        val deadline = System.currentTimeMillis() + 4000L
        while (writeCount.get() < 1 && System.currentTimeMillis() < deadline) delay(50L)
        assertEquals(1, writeCount.get())
        assertEquals(11, lastValueForPage[0])

        // 另一页写几次后立刻 flushAll，必须立即全部落库
        queue.submit(pageIndex = 7, payload = 70)
        queue.submit(pageIndex = 7, payload = 77)
        queue.flushAll()
        assertEquals(2, writeCount.get())
        assertEquals(77, lastValueForPage[7])
        Unit
    }
}
