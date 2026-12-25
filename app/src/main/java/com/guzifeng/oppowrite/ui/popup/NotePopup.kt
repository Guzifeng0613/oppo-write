package com.guzifeng.oppowrite.ui.popup

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Html
import android.text.Spannable
import android.text.style.UnderlineSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.NoteFormat
import java.io.File
import java.util.UUID

/** 批注小浮窗：文本/富文本/Markdown/图片/手写五种格式独立存储，互不覆盖。 */
class NotePopup(
    private val context: Context,
    private val hostView: View,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onSave(index: InkIndex)
        fun onDelete(index: InkIndex)
        fun onTranslateText(text: String)
        fun onDismissed(index: InkIndex)
    }

    /** 由主控对接相册选图：调用方启动 picker，结果回传 [handlePickedImage]。 */
    var onRequestPickImage: ((NotePopup) -> Unit)? = null

    private var popup: PopupWindow? = null
    private var isDismissing = false
    private var current: InkIndex? = null
    private var anchorInHost: RectF? = null
    private var currentTab: NoteFormat = NoteFormat.TEXT
    private val imagePaths = mutableListOf<String>()

    private var lastX = 0
    private var lastY = 0

    // 各 Tab 视图引用
    private var textEdit: EditText? = null
    private var richEdit: EditText? = null
    private var mdEdit: EditText? = null
    private var mdPreview: TextView? = null
    private var mdToggle: TextView? = null
    private var mdPreviewMode = false
    private var imageThumbRow: LinearLayout? = null
    private var inkCanvas: InkNoteCanvas? = null
    private var tabButtons: MutableMap<NoteFormat, TextView> = mutableMapOf()
    private var contentBox: FrameLayout? = null
    private val cachedViews = mutableMapOf<NoteFormat, View>()

    private fun dp(d: Float): Int = (d * context.resources.displayMetrics.density).toInt()
    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    private fun toScreenRect(anchor: RectF): RectF {
        val loc = IntArray(2)
        hostView.getLocationOnScreen(loc)
        return RectF(loc[0] + anchor.left, loc[1] + anchor.top, loc[0] + anchor.right, loc[1] + anchor.bottom)
    }

    //region 视图构建
    private fun buildRoot(): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            elevation = dp(16f).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1f), Color.parseColor("#E2E8F0"))
            }
        }

        root.addView(buildTitleBar())
        root.addView(buildQuoteBar())
        root.addView(buildTabBar())

        contentBox = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setPadding(0, dp(10f), 0, 0)
        }
        root.addView(contentBox)

        val saveBtn = TextView(context).apply {
            text = "完成并保存"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, dp(12f), 0, dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor("#4F46E5"))
            }
            setOnClickListener { finishAndSave() }
        }
        val saveWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), 0, 0)
            addView(saveBtn)
        }
        root.addView(saveWrap)
        return root
    }

    private fun buildTitleBar(): LinearLayout {
        val idxColor = current?.color ?: Color.parseColor("#FFD54F")
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(context).apply {
            val size = dp(10f)
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(idxColor)
            }
        }
        val title = TextView(context).apply {
            text = titleText()
            textSize = 14f
            setTextColor(Color.parseColor("#0F172A"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(8f), 0, 0, 0)
        }
        val translateBtn = textButton("翻译原文") {
            current?.let { callbacks.onTranslateText(it.quotedText) }
        }
        val deleteBtn = textButton("删除") { confirmDelete() }
        val closeBtn = TextView(context).apply {
            text = "✕"
            textSize = 15f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(12f), 0, 0, 0)
            setOnClickListener { closePopup(notifySave = true) }
        }
        bar.addView(dot)
        bar.addView(title)
        bar.addView(LinearLayout(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        bar.addView(translateBtn)
        bar.addView(deleteBtn)
        bar.addView(closeBtn)

        // 拖动标题栏移动浮窗
        bar.setOnTouchListener(object : View.OnTouchListener {
            private var startRawX = 0f
            private var startRawY = 0f
            private var startX = 0
            private var startY = 0
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawX = event.rawX
                        startRawY = event.rawY
                        startX = lastX
                        startY = lastY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - startRawX).toInt()
                        val dy = (event.rawY - startRawY).toInt()
                        val nx = (startX + dx).coerceIn(0, screenWidth() - dp(60f))
                        val ny = (startY + dy).coerceIn(0, screenHeight() - dp(60f))
                        popup?.update(nx, ny, -1, -1)
                        lastX = nx
                        lastY = ny
                        return true
                    }
                }
                return false
            }
        })
        return bar
    }

    private fun titleText(): String {
        val idx = current ?: return ""
        return "#${idx.seqNo} 批注 · P.${idx.pageIndex + 1}"
    }

    private fun textButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            setTextColor(Color.parseColor("#4F46E5"))
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            setOnClickListener { onClick() }
        }
    }

    private fun buildQuoteBar(): LinearLayout {
        val idxColor = current?.color ?: Color.parseColor("#FFD54F")
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10f), 0, 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor("#F8FAFC"))
            }
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        val bar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(3f), LinearLayout.LayoutParams.MATCH_PARENT)
            background = GradientDrawable().apply {
                setColor(idxColor)
            }
        }
        val text = TextView(context).apply {
            text = current?.quotedText ?: ""
            textSize = 13f
            setTextColor(Color.parseColor("#334155"))
            maxLines = 3
            setPadding(dp(10f), 0, 0, 0)
            setOnClickListener { maxLines = Int.MAX_VALUE }
        }
        wrap.addView(bar)
        wrap.addView(text)
        return wrap
    }

    private fun buildTabBar(): HorizontalScrollView {
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(12f), 0, 0)
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        NoteFormat.entries.forEach { format ->
            val btn = TextView(context).apply {
                text = format.label
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
                setOnClickListener { switchTab(format) }
            }
            tabButtons[format] = btn
            row.addView(btn)
        }
        scroll.addView(row)
        return scroll
    }

    private fun refreshTabButtons() {
        tabButtons.forEach { (format, btn) ->
            val selected = format == currentTab
            btn.background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                if (selected) {
                    setColor(Color.parseColor("#4F46E5"))
                    setStroke(0, Color.TRANSPARENT)
                } else {
                    setColor(Color.parseColor("#F1F5F9"))
                    setStroke(dp(1f), Color.parseColor("#E2E8F0"))
                }
            }
            btn.setTextColor(if (selected) Color.WHITE else Color.parseColor("#475569"))
        }
    }
    //endregion

    //region 各 Tab 视图
    private fun tabView(format: NoteFormat): View {
        cachedViews[format]?.let { return it }
        val view = when (format) {
            NoteFormat.TEXT -> buildTextTab()
            NoteFormat.RICH -> buildRichTab()
            NoteFormat.MARKDOWN -> buildMarkdownTab()
            NoteFormat.IMAGE -> buildImageTab()
            NoteFormat.INK -> buildInkTab()
        }
        cachedViews[format] = view
        return view
    }

    private fun styledEditText(hint: String): EditText {
        return EditText(context).apply {
            this.hint = hint
            textSize = 14f
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor("#F8FAFC"))
                setStroke(dp(1f), Color.parseColor("#E2E8F0"))
            }
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
    }

    private fun buildTextTab(): View {
        textEdit = styledEditText("输入文本笔记…")
        return textEdit!!
    }

    private fun buildRichTab(): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val b = toolChip("B", true) { applyStyle(android.graphics.Typeface.BOLD) }
        val i = toolChip("I", false) { applyStyle(android.graphics.Typeface.ITALIC) }
        val u = toolChip("U", false) { applyUnderline() }
        val clear = toolChip("清除", false) { clearFormat() }
        toolbar.addView(b); toolbar.addView(i); toolbar.addView(u); toolbar.addView(clear)
        richEdit = styledEditText("输入富文本笔记…")
        col.addView(toolbar)
        col.addView(richEdit!!)
        return col
    }

    private fun toolChip(label: String, bold: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(typeface, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setTextColor(Color.parseColor("#334155"))
            background = GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat()
                setColor(Color.parseColor("#F1F5F9"))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun selectionRange(edit: EditText): IntRange {
        val start = edit.selectionStart.coerceAtLeast(0)
        val end = edit.selectionEnd.coerceAtLeast(start)
        return start..end
    }

    private fun applyStyle(style: Int) {
        val edit = richEdit ?: return
        val (s, e) = selectionRange(edit).let { it.first to it.last }
        if (e > s) edit.text.setSpan(StyleSpan(style), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun applyUnderline() {
        val edit = richEdit ?: return
        val (s, e) = selectionRange(edit).let { it.first to it.last }
        if (e > s) edit.text.setSpan(UnderlineSpan(), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun clearFormat() {
        val edit = richEdit ?: return
        val (s, e) = selectionRange(edit).let { it.first to it.last }
        if (e <= s) return
        val text = edit.text
        text.getSpans(0, text.length, StyleSpan::class.java).forEach { span ->
            if (text.getSpanEnd(span) > s && text.getSpanStart(span) < e) text.removeSpan(span)
        }
        text.getSpans(0, text.length, UnderlineSpan::class.java).forEach { span ->
            if (text.getSpanEnd(span) > s && text.getSpanStart(span) < e) text.removeSpan(span)
        }
    }

    private fun buildMarkdownTab(): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val topRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        mdToggle = TextView(context).apply {
            text = "预览"
            textSize = 12f
            setTextColor(Color.parseColor("#4F46E5"))
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            setOnClickListener { toggleMarkdownPreview() }
        }
        topRow.addView(mdToggle)
        mdEdit = styledEditText("输入 Markdown…")
        mdPreview = TextView(context).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#0F172A"))
            visibility = View.GONE
            setOnLongClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("markdown", text))
                Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                true
            }
        }
        col.addView(topRow)
        col.addView(mdEdit)
        col.addView(mdPreview)
        return col
    }

    private fun toggleMarkdownPreview() {
        val edit = mdEdit ?: return
        mdPreviewMode = !mdPreviewMode
        if (mdPreviewMode) {
            mdPreview?.text = MarkdownRenderer.render(edit.text.toString())
            edit.visibility = View.GONE
            mdPreview?.visibility = View.VISIBLE
            mdToggle?.text = "编辑"
        } else {
            edit.visibility = View.VISIBLE
            mdPreview?.visibility = View.GONE
            mdToggle?.text = "预览"
        }
    }

    private fun buildImageTab(): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val addBtn = TextView(context).apply {
            text = "+ 添加图片"
            textSize = 13f
            setTextColor(Color.parseColor("#4F46E5"))
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.parseColor("#EEF2FF"))
            }
            setOnClickListener { onRequestPickImage?.invoke(this@NotePopup) }
        }
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(10f), 0, 0)
        }
        imageThumbRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(imageThumbRow)
        col.addView(addBtn)
        col.addView(scroll)
        return col
    }

    private fun refreshThumbnails() {
        val row = imageThumbRow ?: return
        row.removeAllViews()
        val size = dp(72f)
        imagePaths.forEachIndexed { index, path ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), 0, dp(6f), 0)
            }
            val iv = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(size, size)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(Color.parseColor("#F1F5F9"))
                }
                decodeSampled(path, size)?.let { setImageBitmap(it) }
            }
            val del = TextView(context).apply {
                text = "✕"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#DC2626"))
                setOnClickListener {
                    imagePaths.removeAt(index)
                    refreshThumbnails()
                }
            }
            item.addView(iv)
            item.addView(del)
            row.addView(item)
        }
    }

    private fun decodeSampled(path: String, reqSize: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options()
            opts.inJustDecodeBounds = true
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            val maxDim = maxOf(opts.outWidth, opts.outHeight)
            while (maxDim / sample > reqSize * 2) sample *= 2
            opts.inJustDecodeBounds = false
            opts.inSampleSize = sample
            BitmapFactory.decodeFile(path, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildInkTab(): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        InkNoteCanvas.PALETTE.forEach { color ->
            val chip = View(context).apply {
                val c = dp(24f)
                layoutParams = LinearLayout.LayoutParams(c, c).apply { marginEnd = dp(8f) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
                setOnClickListener { inkCanvas?.setColor(color) }
            }
            toolbar.addView(chip)
        }
        val undo = toolChip("撤销", false) { inkCanvas?.undoLast() }
        val clear = toolChip("清空", false) { inkCanvas?.clear() }
        toolbar.addView(undo)
        toolbar.addView(clear)
        inkCanvas = InkNoteCanvas(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(200f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1f), Color.parseColor("#E2E8F0"))
            }
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        }
        col.addView(toolbar)
        col.addView(inkCanvas!!)
        return col
    }
    //endregion

    //region Tab 切换与数据回写
    private fun writeCurrentTabBack() {
        val idx = current ?: return
        when (currentTab) {
            NoteFormat.TEXT -> textEdit?.let { idx.noteText = it.text.toString() }
            NoteFormat.RICH -> richEdit?.let {
                idx.noteRichHtml = Html.toHtml(it.text, Html.TO_HTML_PARAGRAPH_LINES_INDIVIDUAL)
            }
            NoteFormat.MARKDOWN -> mdEdit?.let { idx.noteMarkdown = it.text.toString() }
            NoteFormat.IMAGE -> {
                idx.imagePaths.clear()
                idx.imagePaths.addAll(imagePaths)
            }
            NoteFormat.INK -> {
                idx.inkStrokes.clear()
                inkCanvas?.getStrokes()?.let { idx.inkStrokes.addAll(it) }
            }
        }
        idx.lastFormat = currentTab
    }

    private fun loadTab(format: NoteFormat) {
        val idx = current ?: return
        tabView(format)
        when (format) {
            NoteFormat.TEXT -> textEdit?.setText(idx.noteText)
            NoteFormat.RICH -> richEdit?.setText(
                if (idx.noteRichHtml.isBlank()) ""
                else Html.fromHtml(idx.noteRichHtml, Html.FROM_HTML_MODE_COMPACT)
            )
            NoteFormat.MARKDOWN -> {
                mdEdit?.setText(idx.noteMarkdown)
                if (mdPreviewMode) mdPreview?.text = MarkdownRenderer.render(idx.noteMarkdown)
            }
            NoteFormat.IMAGE -> {
                imagePaths.clear()
                imagePaths.addAll(idx.imagePaths)
                refreshThumbnails()
            }
            NoteFormat.INK -> inkCanvas?.setStrokes(idx.inkStrokes)
        }
    }

    private fun switchTab(format: NoteFormat) {
        if (format == currentTab) return
        writeCurrentTabBack()
        currentTab = format
        loadTab(format)
        showTabView()
        refreshTabButtons()
        positionPopup()
    }

    private fun showTabView() {
        val box = contentBox ?: return
        box.removeAllViews()
        box.addView(tabView(currentTab))
    }
    //endregion

    //region 弹出定位
    private fun ensurePopup(anchor: RectF) {
        anchorInHost = anchor
        if (popup == null) {
            val root = buildRoot()
            val w = minOf(dp(400f), (screenWidth() * 0.88f).toInt())
            val pw = PopupWindow(root, w, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                isFocusable = true
                isOutsideTouchable = true
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                elevation = dp(16f).toFloat()
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                setOnDismissListener { popup = null }
            }
            popup = pw
        }
        showTabView()
        refreshTabButtons()
        positionPopup()
    }

    private fun positionPopup() {
        val pw = popup ?: return
        val root = contentBox?.parent as? View ?: return
        val anchor = anchorInHost ?: return
        val screen = toScreenRect(anchor)
        val maxW = minOf(dp(400f), (screenWidth() * 0.88f).toInt())
        val maxH = (screenHeight() * 0.75f).toInt()

        root.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST)
        )
        val popupW = root.measuredWidth.coerceIn(dp(280f), maxW)
        val popupH = root.measuredHeight.coerceAtMost(maxH)
        val margin = dp(10f)

        var x: Int
        var y: Int
        if (screen.right + margin + popupW <= screenWidth() - margin) {
            x = (screen.right + margin).toInt()
            y = clampY(screen.top.toInt(), popupH, margin)
        } else if (screen.left - margin - popupW >= margin) {
            x = (screen.left - margin - popupW).toInt()
            y = clampY(screen.top.toInt(), popupH, margin)
        } else {
            x = clampX((screen.centerX() - popupW / 2).toInt(), popupW, margin)
            y = if (screen.bottom + margin + popupH <= screenHeight() - margin) {
                screen.bottom.toInt() + margin
            } else {
                (screen.top - popupH - margin).toInt()
            }
            y = clampY(y, popupH, margin)
        }
        x = clampX(x, popupW, margin)

        lastX = x
        lastY = y
        if (pw.isShowing) pw.update(x, y, popupW, popupH)
        else pw.showAtLocation(hostView, Gravity.TOP or Gravity.START, x, y)
    }

    private fun clampX(x: Int, popupW: Int, margin: Int): Int =
        x.coerceIn(margin, (screenWidth() - popupW - margin).coerceAtLeast(margin))

    private fun clampY(y: Int, popupH: Int, margin: Int): Int =
        y.coerceIn(margin, (screenHeight() - popupH - margin).coerceAtLeast(margin))
    //endregion

    /** 打开批注浮窗。[anchorInHost] 为相对 hostView 左上角的 px RectF。 */
    fun show(index: InkIndex, anchorInHost: RectF) {
        current = index
        currentTab = index.lastFormat
        imagePaths.clear()
        imagePaths.addAll(index.imagePaths)
        ensurePopup(anchorInHost)
    }

    private fun finishAndSave() {
        val idx = current ?: return
        writeCurrentTabBack()
        idx.modifiedAt = System.currentTimeMillis()
        callbacks.onSave(idx)
        closePopup(notifySave = false)
    }

    private fun confirmDelete() {
        val idx = current ?: return
        AlertDialog.Builder(context)
            .setTitle("删除该批注？")
            .setMessage("删除后这条荧光标记对应的批注内容将一并移除。")
            .setPositiveButton("删除") { _, _ ->
                callbacks.onDelete(idx)
                closePopup(notifySave = false)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 统一关闭入口；[notifySave] 为 true 时若有内容则先回写并回调 onSave。 */
    private fun closePopup(notifySave: Boolean) {
        if (isDismissing) return
        val idx = current
        if (notifySave && idx != null) {
            writeCurrentTabBack()
            if (idx.hasAnyNote()) {
                idx.modifiedAt = System.currentTimeMillis()
                callbacks.onSave(idx)
            }
        }
        isDismissing = true
        popup?.dismiss()
        popup = null
        if (idx != null) callbacks.onDismissed(idx)
        isDismissing = false
    }

    fun dismiss() {
        closePopup(notifySave = true)
    }

    fun isShowing(): Boolean = popup?.isShowing == true

    /**
     * 主控在相册选图回调中调用：把图片复制到应用私有目录并加入当前批注的图片列表，切到图片 Tab 展示。
     */
    fun handlePickedImage(uri: Uri) {
        val idx = current ?: return
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            try {
                val dir = File(context.filesDir, "note_images")
                if (!dir.exists()) dir.mkdirs()
                val dest = File(dir, "${UUID.randomUUID()}.jpg")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 8192)
                    }
                } ?: throw IllegalStateException("无法读取所选图片")
                mainHandler.post {
                    imagePaths.add(dest.absolutePath)
                    if (currentTab != NoteFormat.IMAGE) switchTab(NoteFormat.IMAGE)
                    else refreshThumbnails()
                    idx.imagePaths.clear()
                    idx.imagePaths.addAll(imagePaths)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    Toast.makeText(context, "图片保存失败：${t.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
