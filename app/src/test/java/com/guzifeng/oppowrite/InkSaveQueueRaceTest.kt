package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class InkSaveQueueRaceTest {

    @Test
    fun rapidResubmitsDuringSlowWriteNeverOverwriteNewerPayloadWithOlderOne() = runBlocking {
        val perPageFinal = Collections.synchronizedMap(HashMap<Int, String>())
        val writeOrder = Collections.synchronizedList(mutableListOf<String>())
        val firstWriteStarted = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val calls = AtomicInteger(0)

        val queue = WorkThreads.InkSaveQueue<String>(debounceMs = 40L) { page, payload ->
            val n = calls.incrementAndGet()
            if (n == 1) {
                firstWriteStarted.countDown()
                // 模拟第一次 SQLite 写盘很慢，期间用户继续画了多笔并触发 flush
                releaseFirstWrite.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
            writeOrder.add(payload)
            synchronized(perPageFinal) { perPageFinal[page] = payload }
        }

        queue.submit(1, "v1")
        assertTrue(firstWriteStarted.await(2, java.util.concurrent.TimeUnit.SECONDS))
        // 第一次 writer 仍卡在写盘中时，提交 v2..v5 并立刻 flush
        queue.submit(1, "v2")
        queue.submit(1, "v3")
        queue.submit(1, "v4")
        queue.submit(1, "v5-final")
        val flushJob = queue.flushAllNowAsync()
        releaseFirstWrite.countDown()
        flushJob.join()
        delay(150)

        // 关键断言：最后一个落盘的值必须是 v5-final，绝不能是旧值后写覆盖新值
        assertEquals("v5-final", perPageFinal[1])
        assertEquals("v5-final", writeOrder.last())
    }

    @Test
    fun flushConcurrentWithSubmitNeverLosesStrokes() = runBlocking {
        val lastSeen = Collections.synchronizedMap(HashMap<Int, Int>())
        val queue = WorkThreads.InkSaveQueue<Int>(debounceMs = 30L) { page, v ->
            delay(2)
            synchronized(lastSeen) { if (v >= (lastSeen[page] ?: -1)) lastSeen[page] = v }
        }
        for (round in 1..30) {
            queue.submit(0, round)
            if (round % 7 == 0) queue.flushAllNowAsync().join()
        }
        queue.flushAll()
        delay(120)
        assertEquals(30, lastSeen[0])
    }
}
