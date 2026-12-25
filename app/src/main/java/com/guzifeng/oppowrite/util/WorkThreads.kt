package com.guzifeng.oppowrite.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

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

    /**
     * 基于协程的手写笔画异步去抖保存队列。
     * 页面高频笔画回调只更新内存快照并重启该页的延时 Job，真正 JSON + SQLite 写入在 [io] 线程执行。
     */
    class InkSaveQueue<T>(
        private val debounceMs: Long = 500L,
        private val writer: suspend (pageIndex: Int, payload: T) -> Unit
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        private val latestPayload = ConcurrentHashMap<Int, T>()
        private val jobs = ConcurrentHashMap<Int, Job>()

        fun submit(pageIndex: Int, payload: T) {
            latestPayload[pageIndex] = payload
            jobs[pageIndex]?.cancel()
            jobs[pageIndex] = scope.launch {
                delay(debounceMs)
                val data = latestPayload.remove(pageIndex)
                jobs.remove(pageIndex)
                if (data != null) runCatching { writer(pageIndex, data) }
            }
        }

        /** 切页/删除文档/退出前立即同步刷完所有待写数据，保证绝不丢笔画。 */
        suspend fun flushAll() {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
            val snapshot = latestPayload.toMap()
            latestPayload.clear()
            for ((page, data) in snapshot) {
                runCatching { withContext(kotlinx.coroutines.Dispatchers.IO) { writer(page, data) } }
            }
        }

        fun clearPending() {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
            latestPayload.clear()
        }
    }
}
