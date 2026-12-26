package com.guzifeng.oppowrite.scan

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/** Only invoked following a user drag and a second unsuccessful text-layer lookup. */
internal object AreaCapture {
    suspend fun capture(service: ScreenScanAccessibilityService, target: ScanTarget, area: ScanArea): Bitmap {
        check(area == area.intersect(target.area) && area.width > 0 && area.height > 0) { "请在文档内重新框选" }
        return withTimeoutOrNull(3500) {
            if (Build.VERSION.SDK_INT < 30) error("框选截图需要 Android 11 或更高版本")
            request(service, target, area)
        } ?: error("截图超时，请重试")
    }

    @RequiresApi(30)
    private suspend fun request(service: ScreenScanAccessibilityService, target: ScanTarget, area: ScanArea): Bitmap =
        suspendCancellableCoroutine { continuation ->
            val useWindow = Build.VERSION.SDK_INT >= 34 && target.windowId >= 0
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    try {
                        result.hardwareBuffer.use { buffer ->
                            if (!continuation.isActive) return
                            val hardware = checkNotNull(Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)) { "系统暂时无法提供截图" }
                            try {
                                val frame = if (useWindow) target.window else ScanArea(0, 0, hardware.width, hardware.height)
                                val bitmap = crop(hardware, frame, area)
                                continuation.resume(bitmap) { _, unconsumed, _ -> unconsumed.recycle() }
                            } finally {
                                hardware.recycle()
                            }
                        }
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val message = when {
                        errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "操作过快，请稍后重新框选"
                        errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "受保护的窗口不允许截图"
                        errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "请检查全局扫译无障碍权限"
                        else -> "无法截取当前窗口，请切回文档后重试"
                    }
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(message))
                }
            }
            val executor = Dispatchers.Default.asExecutor()
            if (Build.VERSION.SDK_INT >= 34 && useWindow) {
                service.takeScreenshotOfWindow(target.windowId, executor, callback)
            } else {
                service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)
            }
        }

    /** Android exposes a window or display buffer, never a user-chosen rectangle. Discard all margins immediately. */
    internal fun crop(source: Bitmap, frame: ScanArea, area: ScanArea): Bitmap {
        require(frame.width > 0 && frame.height > 0 && area.intersect(frame) == area)
        val xScale = source.width.toDouble() / frame.width
        val yScale = source.height.toDouble() / frame.height
        fun x(value: Int) = ((value - frame.left) * xScale).roundToInt().coerceIn(0, source.width)
        fun y(value: Int) = ((value - frame.top) * yScale).roundToInt().coerceIn(0, source.height)
        val left = x(area.left)
        val top = y(area.top)
        val width = x(area.right) - left
        val height = y(area.bottom) - top
        require(width > 0 && height > 0)
        val region = Bitmap.createBitmap(source, left, top, width, height)
        if (region !== source && region.config == Bitmap.Config.ARGB_8888) return region
        return try {
            checkNotNull(region.copy(Bitmap.Config.ARGB_8888, false))
        } finally {
            if (region !== source) region.recycle()
        }
    }
}
