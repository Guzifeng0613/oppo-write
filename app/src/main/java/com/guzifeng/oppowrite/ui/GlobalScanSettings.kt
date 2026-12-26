package com.guzifeng.oppowrite.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import com.guzifeng.oppowrite.scan.GlobalScanOverlayService
import com.guzifeng.oppowrite.scan.ScreenScanAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class GlobalScanSettings(private val host: View, private val scope: CoroutineScope) {
    private val context get() = host.context
    private var active: ReadingPreferences? = null
    private var updatePermissions: (() -> Unit)? = null

    fun close() = active?.dismiss()

    fun refreshPermissions() {
        updatePermissions?.invoke()
    }

    fun open() {
        if (active?.isShowing == true) return
        val panel = ReadingPreferences(context, host, "全局扫译")
        panel.section("悬浮翻译球")
        val help = "点「译」翻译本屏可读文字，长按勾选段落。拖动顶部三点移动译文窗，拖动右下角调整大小，双击三点复位。使用 Qwen-MT 时，待译文字会发送至阿里云百炼，可能产生费用。"
        val status = panel.statusNote(help)
        val toggle = panel.action("全局扫译悬浮球") {
            try {
                when {
                    GlobalScanOverlayService.running.value -> GlobalScanOverlayService.stopOverlay(context)
                    !Settings.canDrawOverlays(context) || !ScreenScanAccessibilityService.isEnabled(context) -> {
                        refreshPermissions()
                        status.text = "请先在下方开启悬浮窗和无障碍权限，再点「全局扫译悬浮球」。"
                    }
                    else -> GlobalScanOverlayService.startOverlay(context)
                }
            } catch (_: Exception) {
                status.text = "无法切换悬浮球，请检查系统权限后重试。"
            }
        }
        val prefs = context.getSharedPreferences("scan_window", android.content.Context.MODE_PRIVATE)
        var size = prefs.getInt("ball", 50)
        panel.stepper("悬浮球大小", "$size dp") { direction ->
            size = (size + direction * 4).coerceIn(40, 84)
            prefs.edit().putInt("ball", size).apply()
            if (GlobalScanOverlayService.running.value) runCatching { GlobalScanOverlayService.startOverlay(context) }
            "$size dp"
        }
        panel.section("图片型 PDF")
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            panel.toggle("框选英文 OCR", prefs.getBoolean("ocr", true)) { prefs.edit().putBoolean("ocr", it).apply() }
            panel.statusNote("文字层不可用时，用笔或手指拖出矩形。仅识别框内英文，截图不落盘。点灰色词块、连续滑选或点「翻译选区」开始翻译。")
        } else panel.statusNote("框选截图需要 Android 11 或更高版本。")
        panel.section("权限管理")
        val overlay = panel.action("悬浮窗权限") {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            runCatching { context.startActivity(intent) }
                .recoverCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                .onFailure { status.text = "请在系统设置中允许墨迹论文显示在其他应用上层。" }
        }
        val accessibility = panel.action("无障碍权限（读取屏幕文字）") {
            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { status.text = "请在系统无障碍设置中开启「全局扫译（InkIndex）」。" }
        }
        panel.show()
        active = panel
        updatePermissions = {
            val canOverlay = Settings.canDrawOverlays(context)
            val canRead = ScreenScanAccessibilityService.isEnabled(context)
            overlay.text = if (canOverlay) "已允许" else "去开启"
            accessibility.text = if (canRead) "已开启" else "去开启"
            if (canOverlay && canRead) status.text = help
        }
        refreshPermissions()
        val monitor = scope.launch {
            GlobalScanOverlayService.running.collect { running ->
                toggle.text = if (running) "运行中" else "未开启"
            }
        }
        panel.setOnDismissListener {
            monitor.cancel()
            if (active === panel) {
                active = null
                updatePermissions = null
            }
        }
    }
}
