package com.guzifeng.oppowrite.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 集中管理后台线程池，确保重活绝不占用主线程：
 * - [io]：SQLite 读写、JSON 编码、文件哈希、图片缩略图解码（IO 密集型，限制并发避免磁盘争抢）。
 * - [compute]：PDF 文本锚点修复、字符串匹配、坐标合并等 CPU 计算。
 * - [main]：Android 主线程，仅做轻量 View 属性更新与列表挂载。
 *
 * 说明：无需另开独立 Android 进程（另开进程会引入跨进程 Binder 传输 Bitmap/笔画列表的巨大开销），
 * 在应用进程内使用隔离的后台线程池即可把主线程解放出来。
 */
object WorkThreads {
    val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4)
    val compute: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(2)
    /** 页面位图渲染专用后台调度器（PdfEngine 内部自带串行锁，限制并发避免占满 CPU） */
    val render: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(2)
    /** Ordered SQLite mutations, including the final writes after an Activity is destroyed. */
    val storage: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    val main: CoroutineDispatcher = Dispatchers.Main.immediate

    /**
     * 纯逻辑写盘合并核心：连续书写/擦除时每笔变化不立即全量序列化写 SQLite，
     * 而是合并同一页在 [debounceMs] 内的多次变更为一次落库（可单测验证）。
     */
    class MergeWindow(private val debounceMs: Long) {
        private val pendingPage = HashMap<Int, Long>()

        /** 记录一次页变更，返回本次计算后需要落库的时间戳。 */
        fun touch(pageIndex: Int, nowMs: Long): Long {
            val due = nowMs + debounceMs
            pendingPage[pageIndex] = due
            return due
        }

        fun isDue(pageIndex: Int, nowMs: Long): Boolean {
            val due = pendingPage[pageIndex] ?: return false
            return nowMs >= due
        }

        /** 取出并清除已到期页码，返回页码列表（同步清除标记）。 */
        fun drainDue(nowMs: Long): List<Int> {
            val due = pendingPage.filterValues { nowMs >= it }.keys.sorted()
            due.forEach { pendingPage.remove(it) }
            return due
        }

        fun hasPending(pageIndex: Int): Boolean = pendingPage.containsKey(pageIndex)

        fun clear() = pendingPage.clear()
    }

    /** All queue operations and the synchronous SQLite writer run on the same serial dispatcher. */
    class InkSaveQueue<T>(
        private val debounceMs: Long = 500L,
        private val writer: (pageIndex: Int, payload: T) -> Unit
    ) {
        private val scope = CoroutineScope(SupervisorJob() + storage)
        private val pending = mutableMapOf<Int, T>()
        private val timers = mutableMapOf<Int, Job>()

        fun submit(pageIndex: Int, payload: T) {
            scope.launch {
                pending[pageIndex] = payload
                timers.remove(pageIndex)?.cancel()
                timers[pageIndex] = scope.launch {
                    delay(debounceMs)
                    timers.remove(pageIndex)
                    pending.remove(pageIndex)?.let { writer(pageIndex, it) }
                }
            }
        }

        /** Queue the flush before a subsequent open or delete. Not cancelled with the UI. */
        fun flushAllNowAsync(): Job = scope.launch {
            timers.values.forEach { it.cancel() }
            timers.clear()
            pending.forEach { (page, data) -> writer(page, data) }
            pending.clear()
        }

        suspend fun flushAll() = flushAllNowAsync().join()
    }
}
