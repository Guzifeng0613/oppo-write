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
        val help = "在其他应用点「译」翻译本屏可读文字，长按可勾选段落。仅在主动操作时读取。使用 Qwen-MT 时，待译文字会发送至阿里云百炼，可能产生费用。"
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
