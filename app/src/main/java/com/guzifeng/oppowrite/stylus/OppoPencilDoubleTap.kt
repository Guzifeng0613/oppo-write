package com.guzifeng.oppowrite.stylus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build

/**
 * OPPO Pencil 双击广播接收（ColorOS / OPLUS 原生广播，免 AUTH_CODE、免震动 SDK）。
 * 双通道：系统广播 com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK + 部分机型 KeyEvent 兜底。
 */
object OppoPencilDoubleTap {
    const val ACTION_DOUBLE_CLICK = "com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK"
    const val PERMISSION_DOUBLE_CLICK = "com.oplus.ipemanager.permission.receiver.DOUBLE_CLICK"
    const val KEYCODE_PENCIL_DOUBLE_CLICK = 718

    private const val DEBOUNCE_MS = 350L
    private var lastDispatchAt = 0L

    fun shouldDispatchDoubleClick(now: Long = System.currentTimeMillis()): Boolean {
        if (now - lastDispatchAt < DEBOUNCE_MS) return false
        lastDispatchAt = now
        return true
    }

    fun handleKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == KEYCODE_PENCIL_DOUBLE_CLICK && event.action == android.view.KeyEvent.ACTION_DOWN) {
            return shouldDispatchDoubleClick(event.eventTime.takeIf { it > 0 } ?: System.currentTimeMillis())
        }
        return false
    }
}

class OppoDoubleClickReceiver(
    private val onToggleRequested: () -> Unit
) : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        val matched = action == OppoPencilDoubleTap.ACTION_DOUBLE_CLICK ||
            action.contains("PENCIL_DOUBLE_CLICK") || action.contains("STYLUS_DOUBLE_CLICK")
        if (matched && OppoPencilDoubleTap.shouldDispatchDoubleClick()) {
            onToggleRequested()
        }
    }

    private var registered = false

    fun register(context: Context) {
        if (registered) return
        val filter = IntentFilter(OppoPencilDoubleTap.ACTION_DOUBLE_CLICK).apply {
            addAction("com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK")
            addAction("com.oplus.pen.action.PENCIL_DOUBLE_CLICK")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(this, filter, OppoPencilDoubleTap.PERMISSION_DOUBLE_CLICK, null, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(this, filter)
        }
        registered = true
    }

    fun unregister(context: Context) {
        if (!registered) return
        try { context.unregisterReceiver(this) } catch (_: Exception) {}
        registered = false
    }
}
