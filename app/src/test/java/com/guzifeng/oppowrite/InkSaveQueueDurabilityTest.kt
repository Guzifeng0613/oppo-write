package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InkSaveQueueDurabilityTest {

    @Test
    fun lastStrokeInsideDebounceWindowIsFlushedImmediatelyWithoutDoubleWrite() = runBlocking {
        val written = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
        val queue = WorkThreads.InkSaveQueue<String>(debounceMs = 60_000L) { page, payload ->
            written.add(page to payload)
        }
        queue.submit(3, "last-stroke-A")
        queue.submit(3, "last-stroke-B") // 同页合并取最新
        queue.submit(5, "page-5-stroke")
        assertEquals(0, written.size) // 仍在去抖窗口内

        queue.flushAllNowAsync().join()
        assertEquals(2, written.size)
        assertTrue(written.contains(3 to "last-stroke-B"))
        assertTrue(written.contains(5 to "page-5-stroke"))

        // 计时 Job 已被取消，不会稍后重复写库
        Thread.sleep(120)
        assertEquals(2, written.size)
    }

    @Test
    fun flushSurvivesExternalUiScopeCancellation() = runBlocking {
        val written = java.util.Collections.synchronizedList(mutableListOf<String>())
        val queue = WorkThreads.InkSaveQueue<String>(debounceMs = 60_000L) { _, payload -> written.add(payload) }
        queue.submit(0, "critical-note-stroke")
        val externalUiScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        // 外部 UI 作用域取消（模拟 onDestroy）不影响 flushAllNowAsync
        externalUiScope.cancel()
        queue.flushAllNowAsync().join()
        assertEquals(listOf("critical-note-stroke"), written.toList())
    }
}
