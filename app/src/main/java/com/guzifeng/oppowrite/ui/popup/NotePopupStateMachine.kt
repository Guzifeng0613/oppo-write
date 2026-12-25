package com.guzifeng.oppowrite.ui.popup

/**
 * 笔记浮窗生命周期状态机（纯 Kotlin，零 Android 依赖，便于 JVM 单测）。
 *
 * 解决的问题：
 * 1. PopupWindow 外部点击 dismiss 回调与代码主动 dismiss() 重入导致 onSave / onDismissed 重复回调；
 * 2. 点击「删除」时弹窗关闭流程又把当前笔记 onSave 保存回数据库，造成删除闪退或删除后数据复活；
 * 3. 旧弹窗延迟 dismiss 回调误清/误关新打开的高亮笔记。
 */
class NotePopupStateMachine {
    enum class State { IDLE, SHOWING, CLOSED }

    data class Decision(
        val shouldWriteBack: Boolean,
        val shouldSaveCallback: Boolean,
        val shouldDismissCallback: Boolean,
        val dismissWindow: Boolean
    )

    @Volatile
    var state: State = State.IDLE
        private set

    var currentIndexId: String? = null
        private set

    private var suppressSaveOnce: Boolean = false

    /** 每次打开（或切换目标高亮）都重置状态，确保干净的 SHOWING。 */
    fun onShow(indexId: String) {
        state = State.SHOWING
        currentIndexId = indexId
        suppressSaveOnce = false
    }

    /**
     * 用户或宿主主动请求关闭。
     * - 删除场景传 notifySave = false 与 isDelete = true，绝不触发 onSave。
     */
    fun onCloseRequested(notifySave: Boolean, isDelete: Boolean = false): Decision {
        if (state == State.CLOSED || state == State.IDLE) {
            return Decision(false, false, false, false)
        }
        state = State.CLOSED
        val save = notifySave && !isDelete && !suppressSaveOnce
        suppressSaveOnce = false
        return Decision(
            shouldWriteBack = save,
            shouldSaveCallback = save,
            shouldDismissCallback = true,
            dismissWindow = true
        )
    }

    /** PopupWindow 自身的 OnDismissListener 触发（外部点击或代码 dismiss 均会走到）。 */
    fun onWindowDismissed(): Decision {
        if (state != State.SHOWING) {
            // 已经通过 onCloseRequested 收口过，这里绝不再重复回调
            return Decision(false, false, false, false)
        }
        state = State.CLOSED
        val save = !suppressSaveOnce
        suppressSaveOnce = false
        return Decision(
            shouldWriteBack = save,
            shouldSaveCallback = save,
            shouldDismissCallback = true,
            dismissWindow = false
        )
    }

    fun markSuppressNextSave() {
        suppressSaveOnce = true
    }

    fun canPop(): Boolean = state == State.SHOWING
}
