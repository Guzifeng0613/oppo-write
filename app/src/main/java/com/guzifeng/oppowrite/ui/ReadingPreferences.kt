package com.guzifeng.oppowrite.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.guzifeng.oppowrite.R

/** An always-accessible title bar above a scrollable list, sized to the reader's safe bounds. */
internal class ReadingPreferences(context: Context, private val host: View, titleText: String = "阅读设置",
                                  private val maxWidthDp: Int = 480) :
    Dialog(context, android.R.style.Theme_Material_Light_Dialog_NoActionBar) {
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.px(16), 0, context.px(16), context.px(16))
    }
    private lateinit var group: LinearLayout
    private val panel = object : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = host.height - host.paddingTop - host.paddingBottom - context.px(24)
            val specSize = MeasureSpec.getSize(heightMeasureSpec)
            if (available <= 0 || specSize <= 0) {
                // Host or window not laid out yet: never clamp height to zero, fall back to wrap-content pass.
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                return
            }
            val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) available
                else minOf(available, specSize)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit.coerceAtLeast(context.px(120)), MeasureSpec.AT_MOST))
        }
    }
    private val resizeListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resize() }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCanceledOnTouchOutside(true)
        window?.apply {
            setDimAmount(.24f)
            setBackgroundDrawable(context.surface(Color.TRANSPARENT, 26))
            if (Build.VERSION.SDK_INT >= 31) runCatching { setBackgroundBlurRadius(context.px(24)) }
        }
        panel.orientation = LinearLayout.VERTICAL
        panel.frost(26, overlay = true)
        panel.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.px(22), context.px(8), context.px(10), 0)
            addView(context.caption(titleText, 19f, bold = true), LayoutParams(0, WRAP_CONTENT, 1f))
            addView(context.icon(R.drawable.ic_x, "关闭$titleText") { dismiss() }, context.px(48), context.px(48))
        }, MATCH_PARENT, WRAP_CONTENT)
        panel.addView(ScrollView(context).apply { addView(body) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        setContentView(panel)
    }

    private fun resize() {
        val available = host.width - host.paddingLeft - host.paddingRight - context.px(24)
        if (available <= 0) return
        window?.setGravity(Gravity.CENTER)
        window?.setLayout(minOf(available, context.px(maxWidthDp)), WRAP_CONTENT)
        panel.requestLayout()
    }

    override fun onStart() {
        super.onStart()
        host.addOnLayoutChangeListener(resizeListener)
        resize()
        panel.post { if (isShowing) resize() }
    }

    override fun onStop() {
        host.removeOnLayoutChangeListener(resizeListener)
        super.onStop()
    }


    fun content(view: View) = body.addView(view, MATCH_PARENT, WRAP_CONTENT)

    /** Embed an editor that already owns its scroll view and pinned save button. */
    fun editorContent(view: View) {
        panel.removeViewAt(1)
        panel.addView(view, LayoutParams(MATCH_PARENT, context.px(590), 1f).apply {
            setMargins(context.px(16), 0, context.px(16), context.px(10))
        })
    }

    fun lockWhileWorking() {
        setCancelable(false)
        setCanceledOnTouchOutside(false)
        (panel.getChildAt(0) as LinearLayout).getChildAt(1).visibility = View.GONE
    }

    /** Keep the decisive action reachable while a long form or the keyboard is open. */
    fun confirm(label: String, destructive: Boolean = false, action: () -> Unit) {
        panel.addView(LinearLayout(context).apply {
            setPadding(context.px(16), context.px(6), context.px(16), context.px(16))
            addView(context.libraryButton("取消") { dismiss() }, LayoutParams(0, context.px(46), 1f))
            addView(context.libraryButton(label, primary = true, destructive = destructive) {
                try {
                    action()
                    dismiss()
                } catch (error: IllegalArgumentException) {
                    android.widget.Toast.makeText(context, error.message, android.widget.Toast.LENGTH_SHORT).show()
                }
            }, LayoutParams(0, context.px(46), 1.4f).apply { marginStart = context.px(10) })
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    fun section(title: String) {
        body.addView(context.caption(title, 12.5f, Glass.muted, true).apply {
            setPadding(context.px(6), context.px(10), 0, context.px(6))
        })
        group = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.surface(0xcfffffff.toInt(), 16, Color.WHITE)
        }
        body.addView(group, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun row(label: String): LinearLayout {
        if (group.childCount > 0) {
            group.addView(View(context).apply { setBackgroundColor(Glass.line) },
                LayoutParams(MATCH_PARENT, 1).apply { marginStart = context.px(15) })
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.px(54)
            setPadding(context.px(15), context.px(3), context.px(12), context.px(3))
            addView(context.caption(label, 15f), LayoutParams(0, WRAP_CONTENT, 1f))
            group.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    fun stepper(label: String, initial: String, change: (Int) -> String) {
        val value = context.caption(initial, 14f, Glass.blue, true).apply {
            gravity = Gravity.CENTER
            minWidth = context.px(54)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val controls = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = context.surface(0x102e4f7a, 14)
            fun button(icon: Int, name: String, direction: Int) {
                addView(context.icon(icon, name + label) { value.text = change(direction) },
                    context.px(48), context.px(48))
            }
            button(R.drawable.ic_minus, "减小", -1)
            addView(value, WRAP_CONTENT, WRAP_CONTENT)
            button(R.drawable.ic_plus, "增大", 1)
        }
        val item = row(label)
        // A narrow split or a large text scale needs two lines, not a squeezed label.
        item.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val name = item.getChildAt(0) as TextView
            val room = view.width - view.paddingLeft - view.paddingRight
            val stacked = room < name.paint.measureText(label) + context.px(108) +
                maxOf(value.minWidth.toFloat(), value.paint.measureText(initial))
            val direction = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (item.orientation != direction) {
                item.orientation = direction
                name.layoutParams = if (stacked) LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    else LayoutParams(0, WRAP_CONTENT, 1f)
                controls.layoutParams = LayoutParams(if (stacked) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT)
            }
        }
        item.addView(controls, WRAP_CONTENT, WRAP_CONTENT)
    }

    fun toggle(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
        val control = Switch(context).apply {
            contentDescription = label
            isChecked = enabled
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Glass.blue, 0xffc5cedb.toInt())
            )
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnCheckedChangeListener { _, state -> change(state) }
        }
        row(label).apply {
            addView(control, WRAP_CONTENT, context.px(48))
            setOnClickListener { control.toggle() }
        }
    }

    fun action(label: String, detail: String = "", onClick: () -> Unit): TextView {
        val status = context.caption(detail, 13f, Glass.blue).apply {
            maxLines = 2
            maxWidth = (host.width * .38f).toInt().coerceIn(context.px(72), context.px(180))
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        row(label).apply {
            addView(status)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(Glass.muted)
            }, LayoutParams(context.px(17), context.px(17)).apply { marginStart = context.px(8) })
            setOnClickListener { onClick() }
            val ripple = android.util.TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                foreground = context.getDrawable(ripple.resourceId)
            }
        }
        return status
    }

    /** Inline input row in the same group card style, right-aligned with soft blue tint. */
    fun input(label: String, initial: String, hint: String = "", password: Boolean = false, onChange: (String) -> Unit): EditText {
        val edit = EditText(context).apply {
            if (password) {
                isSaveEnabled = false
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            setText(initial)
            this.hint = hint
            textSize = 14f
            setTextColor(Glass.ink)
            setHintTextColor(Glass.muted)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setSingleLine(true)
            setPadding(context.px(10), 0, context.px(10), 0)
            background = context.surface(0x0c2e4f7a, 10)
            inputType = if (password) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                else android.text.InputType.TYPE_CLASS_TEXT
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    onChange(s?.toString().orEmpty())
                }
            })
        }
        val r = row(label)
        r.addView(edit, LayoutParams(0, context.px(40), 1.25f))
        if (password) {
            var plain = false
            r.addView(context.caption("显示", 13f, Glass.blue).apply {
                gravity = Gravity.CENTER
                setOnClickListener { v ->
                    plain = !plain
                    val pos = edit.selectionStart.coerceAtLeast(0)
                    edit.inputType = if (plain) android.text.InputType.TYPE_CLASS_TEXT
                        else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    edit.setSelection(pos.coerceIn(0, edit.text.length))
                    (v as TextView).text = if (plain) "隐藏" else "显示"
                }
            }, LayoutParams(context.px(46), context.px(40)).apply { marginStart = context.px(4) })
        }
        return edit
    }

    /** Persistent status or helper note row inside the current group card (for connection progress & results). */
    fun statusNote(initial: String): TextView {
        val tv = context.caption(initial, 13f, Glass.blue).apply {
            setLineSpacing(context.px(3).toFloat(), 1.12f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        row("").apply {
            removeViewAt(0)
            setPadding(context.px(15), context.px(10), context.px(14), context.px(10))
            addView(tv, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        return tv
    }
}
