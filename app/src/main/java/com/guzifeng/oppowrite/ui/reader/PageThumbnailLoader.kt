package com.guzifeng.oppowrite.ui.reader

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.PdfEngine
import java.util.concurrent.atomic.AtomicLong

/**
 * PDF 页面缩略图后台加载器：
 * - 独立单线程队列串行渲染（PdfRenderer 本身要求串行，避免抢占主阅读页渲染锁过久）；
 * - 支持优先级插队（当前可见页优先）与按请求 ID 去重防贴错图；
 * - 32MB LruCache 缓存小位图（宽 ~300px 每张约 200KB，可缓存百余页）；
 * - 所有渲染在后台线程，回调切回主线程。
 */
class PageThumbnailLoader {

    private data class Task(
        val id: Long,
        val docHash: String,
        val doc: PdfDoc,
        val pageIndex: Int,
        val widthPx: Int,
        val priority: Boolean,
        val callback: (Bitmap?) -> Unit
    )

    private val counter = AtomicLong(1)
    private val lock = Object()
    private val queue = ArrayList<Task>()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val worker: Thread = Thread({
        while (!closed) {
            val task: Task? = synchronized(lock) {
                while (queue.isEmpty() && !closed) {
                    try { (lock as java.lang.Object).wait() } catch (_: InterruptedException) {}
                }
                if (closed) null else queue.removeAt(0)
            } ?: break

            val key = "${task.docHash}:${task.pageIndex}:${task.widthPx}"
            val cached = cache.get(key)
            if (cached != null && !cached.isRecycled) {
                mainHandler.post { task.callback(cached) }
                continue
            }

            val bmp: Bitmap? = try {
                PdfEngine.renderPage(task.doc, task.pageIndex, task.widthPx)
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                synchronized(lock) { cache.put(key, bmp) }
                mainHandler.post { task.callback(bmp) }
            } else {
                mainHandler.post { task.callback(null) }
            }
        }
    }, "ReaderThumbLoader").apply {
        isDaemon = true
        start()
    }

    fun request(docHash: String, doc: PdfDoc, pageIndex: Int, widthPx: Int, highPriority: Boolean = false, callback: (Bitmap?) -> Unit): Long {
        val id = counter.getAndIncrement()
        val key = "$docHash:$pageIndex:$widthPx"
        val cached = synchronized(lock) { cache.get(key) }
        if (cached != null && !cached.isRecycled) {
            mainHandler.post { callback(cached) }
            return id
        }
        synchronized(lock) {
            if (closed) return id
            // 去掉同一页旧的待执行请求，避免快速滚动堆积
            queue.removeAll { it.docHash == docHash && it.pageIndex == pageIndex && it.widthPx == widthPx }
            val task = Task(id, docHash, doc, pageIndex, widthPx, highPriority, callback)
            if (highPriority) {
                // 插到所有普通优先级任务之前
                val firstNormal = queue.indexOfFirst { !it.priority }.let { if (it < 0) queue.size else it }
                queue.add(firstNormal, task)
            } else {
                queue.add(task)
            }
            (lock as java.lang.Object).notifyAll()
        }
        return id
    }

    fun releaseDoc(docHash: String) {
        synchronized(lock) {
            queue.removeAll { it.docHash == docHash }
            val keys = cache.snapshot().keys.toList()
            for (k in keys) if (k.startsWith("$docHash:")) cache.remove(k)
        }
    }

    fun destroy() {
        synchronized(lock) {
            closed = true
            queue.clear()
            (lock as java.lang.Object).notifyAll()
        }
    }
}
