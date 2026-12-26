package com.guzifeng.oppowrite.ui.popup

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.text.Spannable
import android.text.TextUtils
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.NoteFormat
import com.guzifeng.oppowrite.ui.Glass
import com.guzifeng.oppowrite.ui.caption
import com.guzifeng.oppowrite.ui.icon
import com.guzifeng.oppowrite.ui.surface
import com.guzifeng.oppowrite.util.WorkThreads
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shared by the docked notes panel and its portrait drawer. */
internal class NoteEditor(
    private val context: Context,
    private val host: FrameLayout,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onSave(index: InkIndex)
        fun onDelete(index: InkIndex)
        fun onTranslateText(text: String)
        fun onDismissed(index: InkIndex)
    }

    /** 由主控对接相册选图：调用方启动 picker，结果回传 [handlePickedImage]。 */
    var onRequestPickImage: ((NoteEditor) -> Unit)? = null

    private var hadNoteOnOpen = false
    private var current: InkIndex? = null
    private var currentTab: NoteFormat = NoteFormat.RICH
    private val imagePaths = mutableListOf<String>()
    private val stateMachine = NotePopupStateMachine()
    private var popupScope: CoroutineScope? = null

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
    //region 视图构建
    private fun buildRoot(): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4f), 0, dp(8f))
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(buildTitleBar())
            addView(buildQuoteBar())
            addView(buildTabBar())
        }
        contentBox = FrameLayout(context).apply { setPadding(0, dp(12f), 0, 0) }
        body.addView(contentBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        // The action stays pinned when a keyboard, short split or long note reduces usable space.
        val scroller = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            addView(body, MATCH_PARENT, WRAP_CONTENT)
        }
        root.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val save = context.caption("完成并保存", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = context.surface(Glass.blue, 16)
            setOnClickListener { finishAndSave() }
        }
        root.addView(save, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })
        return root
    }

    private fun buildTitleBar(): LinearLayout {
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52f)
        }
        val dot = View(context).apply {
            background = context.surface(current?.color ?: ColorBarPopup.DEFAULT_COLOR, 6)
        }
        val title = context.caption(titleText(), 15f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val translateBtn = context.icon(R.drawable.ic_languages, "翻译原文") {
            val text = current?.quotedText ?: return@icon
            dismiss()
            callbacks.onTranslateText(text)
        }
        val deleteBtn = context.caption("删除", 13f, 0xffbd2637.toInt()).apply {
            gravity = Gravity.CENTER
            setOnClickListener { confirmDelete() }
        }
        val closeBtn = context.icon(R.drawable.ic_x, "保存并关闭笔记") { dismiss() }
        bar.addView(dot, dp(10f), dp(10f))
        bar.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(9f) })
        for (action in listOf(translateBtn, deleteBtn, closeBtn)) bar.addView(action, dp(48f), dp(48f))

        return bar
    }

    private fun titleText(): String {
        val idx = current ?: return ""
        return "#${idx.seqNo}"
    }

    private fun buildQuoteBar(): LinearLayout {
        val wrap = LinearLayout(context).apply {
            background = context.surface(0x0e375994, 14)
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
        }
        val bar = View(context).apply {
            background = context.surface(current?.color ?: ColorBarPopup.DEFAULT_COLOR, 2)
        }
        val quote = context.caption(current?.quotedText.orEmpty(), 13.5f, Glass.muted).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(dp(10f), 0, 0, 0)
            setOnClickListener { maxLines = if (maxLines == 3) Int.MAX_VALUE else 3 }
        }
        wrap.addView(bar, dp(3f), MATCH_PARENT)
        wrap.addView(quote)
        return wrap
    }

    private fun buildTabBar(): HorizontalScrollView {
        val scroll = HorizontalScrollView(context).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) }
        }
        val row = LinearLayout(context).apply {
            background = context.surface(0x122e4f7a, 14)
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
        }
        listOf(NoteFormat.RICH, NoteFormat.INK).forEach { format ->
            val btn = context.caption(format.label, 13f).apply {
                gravity = Gravity.CENTER
                setSingleLine()
                setPadding(dp(8f), 0, dp(8f), 0)
                setOnClickListener { switchTab(format) }
            }
            tabButtons[format] = btn
            row.addView(btn, LinearLayout.LayoutParams(WRAP_CONTENT, dp(42f), 1f))
        }
        val extra = context.icon(R.drawable.ic_ellipsis, "图片与其他格式") {}
        extra.setOnClickListener { anchor ->
            PopupMenu(context, anchor).apply {
                listOf(NoteFormat.IMAGE, NoteFormat.TEXT, NoteFormat.MARKDOWN).forEach { format ->
                    menu.add(0, format.ordinal + 1, 0, format.label).setOnMenuItemClickListener { switchTab(format); true }
                }
                show()
            }
        }
        row.addView(extra, dp(44f), dp(42f))
        scroll.addView(row)
        return scroll
    }

    private fun refreshTabButtons() {
        tabButtons.forEach { (format, btn) ->
            val selected = format == currentTab
            btn.isSelected = selected
            btn.background = if (selected) context.surface(Color.WHITE, 11) else null
            btn.elevation = if (selected) dp(1f).toFloat() else 0f
            btn.setTextColor(if (selected) Glass.blue else Glass.muted)
            if (selected) btn.post {
                val row = btn.parent as? View ?: return@post
                val scroll = row.parent as? HorizontalScrollView ?: return@post
                scroll.smoothScrollTo(btn.left - (scroll.width - btn.width) / 2, 0)
            }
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
            textSize = 15f
            setTextColor(Glass.ink)
            setHintTextColor(Glass.muted)
            setLineSpacing(dp(3f).toFloat(), 1f)
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            background = context.surface(Color.WHITE, 14, Glass.line)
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
        b.contentDescription = "加粗"
        i.contentDescription = "斜体"
        i.setTypeface(i.typeface, android.graphics.Typeface.ITALIC)
        u.contentDescription = "下划线"
        u.paintFlags = u.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        clear.contentDescription = "清除格式"
        listOf(b, i, u, clear).forEach { toolbar.addView(it) }
        richEdit = styledEditText("输入富文本笔记…")
        col.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar)
        })
        col.addView(richEdit!!, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        return col
    }

    private fun toolChip(label: String, bold: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            minimumWidth = dp(44f)
            minimumHeight = dp(44f)
            setTypeface(typeface, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setTextColor(Glass.blue)
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = dp(4f)
                bottomMargin = dp(6f)
            }
            background = context.surface(0x0e375994, 12)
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
            textSize = 14f
            minimumHeight = dp(44f)
            setTextColor(Glass.blue)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            setOnClickListener { toggleMarkdownPreview() }
        }
        topRow.addView(mdToggle)
        mdEdit = styledEditText("输入 Markdown…")
        mdPreview = TextView(context).apply {
            textSize = 14f
            setTextColor(Glass.ink)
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
            text = "添加图片"
            textSize = 14f
            gravity = Gravity.CENTER
            minimumHeight = dp(48f)
            setTextColor(Glass.blue)
            background = context.surface(Color.WHITE, 14, Glass.line)
            setOnClickListener { onRequestPickImage?.invoke(this@NoteEditor) }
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
        val scope = popupScope
        imagePaths.forEach { path ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), 0, dp(6f), 0)
            }
            val iv = ImageView(context).apply {
                tag = path
                layoutParams = LinearLayout.LayoutParams(size, size)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = context.surface(Color.WHITE, 12, Glass.line)
                clipToOutline = true
            }
            val del = context.icon(R.drawable.ic_x, "移除图片") {
                imagePaths.remove(path)
                refreshThumbnails()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(44f))
                setColorFilter(0xffbd2637.toInt())
            }
            item.addView(iv)
            item.addView(del)
            row.addView(item)

            // 图片缩略图解码放到后台 IO 线程，绝不阻塞主线程
            scope?.launch {
                val bmp = withContext(WorkThreads.io) { decodeSampled(path, size) }
                if (iv.tag == path && bmp != null && !bmp.isRecycled) {
                    iv.setImageBitmap(bmp)
                }
            }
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
        val colors = InkNoteCanvas.PALETTE
        val names = listOf("黑色", "红色", "蓝色")
        val chips = colors.mapIndexed { index, color ->
            InkSwatch(context, names[index], color, 20).apply { mark(index == 0) }
        }
        val erase = toolChip("橡皮擦", false) {}.apply {
            setOnClickListener {
                inkCanvas?.isEraser = true
                isSelected = true
                background = context.surface(0x20375994, 12, Glass.blue)
                chips.forEach { it.mark(false) }
            }
        }
        chips.forEachIndexed { index, chip ->
            chip.setOnClickListener {
                inkCanvas?.setColor(colors[index])
                erase.isSelected = false
                erase.background = context.surface(0x0e375994, 12)
                chips.forEach { it.mark(it == chip) }
            }
            toolbar.addView(chip, dp(44f), dp(44f))
        }
        val undo = toolChip("撤销", false) { inkCanvas?.undoLast() }
        val clear = toolChip("清空", false) { inkCanvas?.clear() }
        toolbar.addView(erase)
        toolbar.addView(undo)
        toolbar.addView(clear)
        inkCanvas = InkNoteCanvas(context).apply {
            fingerDrawingEnabled = context.getSharedPreferences("ink_write_prefs", Context.MODE_PRIVATE)
                .getBoolean("finger_drawing_enabled", false)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            background = context.surface(Color.WHITE, 14, Glass.line)
            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
        }
        col.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar)
        })
        inkCanvas!!.minimumHeight = dp(190f)
        col.addView(inkCanvas!!, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        return col
    }
    //endregion

    //region Tab 切换与数据回写
    private fun writeCurrentTabBack() {
        val idx = current ?: return
        when (currentTab) {
            NoteFormat.TEXT -> textEdit?.let { idx.noteText = it.text.toString() }
            NoteFormat.RICH -> richEdit?.let {
                idx.noteRichHtml = if (it.text.isBlank()) "" else Html.toHtml(it.text, Html.TO_HTML_PARAGRAPH_LINES_INDIVIDUAL)
            }
            NoteFormat.MARKDOWN -> mdEdit?.let { idx.noteMarkdown = it.text.toString() }
            NoteFormat.IMAGE -> {
                idx.imagePaths.clear()
                idx.imagePaths.addAll(imagePaths)
            }
            NoteFormat.INK -> {
                // 仅在画布存在时才覆写，避免空画布误清空已保存笔迹
                inkCanvas?.let { canvas ->
                    idx.inkStrokes.clear()
                    idx.inkStrokes.addAll(canvas.getStrokes())
                }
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
    }

    private fun showTabView() {
        val box = contentBox ?: return
        val v = tabView(currentTab)
        if (v.parent === box) {
            box.removeAllViews()
            box.addView(v, MATCH_PARENT, MATCH_PARENT)
            return
        }
        // 关键防御：先把 v 从其原父容器移除，杜绝 "The specified child already has a parent" 闪退
        (v.parent as? ViewGroup)?.removeView(v)
        box.removeAllViews()
        box.addView(v, MATCH_PARENT, MATCH_PARENT)
    }
    //endregion

    fun show(index: InkIndex) {
        current = index
        hadNoteOnOpen = index.hasAnyNote()
        currentTab = if (index.hasAnyNote()) index.lastFormat else NoteFormat.RICH
        imagePaths.clear()
        imagePaths.addAll(index.imagePaths)
        mdPreviewMode = false
        stateMachine.onShow(index.indexId)
        popupScope = CoroutineScope(SupervisorJob() + WorkThreads.main)
        host.addView(buildRoot(), MATCH_PARENT, MATCH_PARENT)
        loadTab(currentTab)
        showTabView()
        refreshTabButtons()
    }

    private fun teardownViewsOnly() {
        host.findFocus()?.let {
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.windowToken, 0)
        }
        host.removeAllViews()
        popupScope?.cancel()
        popupScope = null
        cachedViews.clear()
        contentBox = null
        tabButtons.clear()
        textEdit = null
        richEdit = null
        mdEdit = null
        mdPreview = null
        mdToggle = null
        imageThumbRow = null
        inkCanvas = null
    }

    private fun applyDecision(decision: NotePopupStateMachine.Decision, saveEmpty: Boolean = false) {
        val idx = current
        try {
            if (decision.shouldWriteBack && idx != null) {
                writeCurrentTabBack()
            }
        } catch (_: Throwable) {}
        teardownViewsOnly()

        if (decision.shouldSaveCallback && idx != null) {
            try {
                if (saveEmpty || hadNoteOnOpen || idx.hasAnyNote()) {
                    idx.modifiedAt = System.currentTimeMillis()
                    callbacks.onSave(idx)
                }
            } catch (_: Throwable) {}
        }
        if (decision.shouldDismissCallback && idx != null) {
            try { callbacks.onDismissed(idx) } catch (_: Throwable) {}
        }
    }

    /** A picker or app switch can pause the host while the editor stays open. */
    fun saveDraft() {
        if (!stateMachine.canPop()) return
        writeCurrentTabBack()
        current?.let {
            if (hadNoteOnOpen || it.hasAnyNote()) {
                callbacks.onSave(it)
                hadNoteOnOpen = it.hasAnyNote()
            }
        }
    }

    private fun finishAndSave() {
        if (!stateMachine.canPop()) return
        // Explicit save also persists removal of the last note, leaving its highlight intact.
        applyDecision(stateMachine.onCloseRequested(notifySave = true), saveEmpty = true)
    }

    private fun confirmDelete() {
        val idx = current ?: return
        AlertDialog.Builder(context)
            .setTitle("删除该批注？")
            .setMessage("删除后这条荧光标记对应的批注内容将一并移除。")
            .setPositiveButton("删除") { _, _ ->
                // 先置抑制保存标志再关窗，确保 onSave 绝不会把已删除的批注写回数据库！
                stateMachine.markSuppressNextSave()
                closePopup(notifySave = false)
                try { callbacks.onDelete(idx) } catch (_: Throwable) {}
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 统一关闭入口；[notifySave] 为 true 时若有内容则先回写并回调 onSave（经状态机去重保证最多一次）。 */
    private fun closePopup(notifySave: Boolean) {
        if (!stateMachine.canPop()) {
            // 兜底：即使状态机已关，也要保证窗口与视图彻底拆除
            teardownViewsOnly()
            return
        }
        applyDecision(stateMachine.onCloseRequested(notifySave = notifySave))
    }

    fun dismiss() {
        closePopup(notifySave = true)
    }

    /** 不触发保存、也不触发回调地强制关闭（文档切换/删除清理现场时使用）。 */
    fun dismissSilently() {
        stateMachine.markSuppressNextSave()
        stateMachine.onCloseRequested(notifySave = false, isDelete = true)
        teardownViewsOnly()
    }

    fun isShowing(): Boolean = stateMachine.canPop()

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
                    // 即便选图途中弹窗被关，也把图片归入发起选图的那条批注 idx，绝不丢失
                    if (!idx.imagePaths.contains(dest.absolutePath)) {
                        idx.imagePaths.add(dest.absolutePath)
                    }
                    if (stateMachine.canPop() && current === idx) {
                        imagePaths.clear()
                        imagePaths.addAll(idx.imagePaths)
                        if (currentTab != NoteFormat.IMAGE) switchTab(NoteFormat.IMAGE)
                        else refreshThumbnails()
                    }
                    idx.lastFormat = NoteFormat.IMAGE
                    try { callbacks.onSave(idx) } catch (_: Throwable) {}
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    Toast.makeText(context, "图片保存失败：${t.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
