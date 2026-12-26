# oppo-write 工程架构

## 当前阅读流程

`last-main` 的操作和截图见 [阅读指南](docs/READER_UI.md)、[Zotero 迁移](docs/ZOTERO.md) 和 [全局扫译](docs/GLOBAL_SCAN.md)。

- `LibraryShelf` 是独立文库。目录树、标签路径、保存的搜索和文献筛选使用 `LibraryCatalog`。条目的主目录、多目录归属、题录、关联及回收站存储于 SQLite。常规文库写入走 `WorkThreads.storage`，切换文档前先提交待写笔迹。
- `ZoteroSource` 只访问用户选择的文件或目录。RDF 图、富文本、附加文件和 PDF 批注先在本地准备，再由 `ZoteroWriter` 以一次事务合并。原始文件摘要与阅读副本摘要分开管理。没有 PDF 的题录或独立笔记以零页条目保存，由 `LibraryNotes` 打开。
- `LibraryArchive` 保存逻辑记录、原件和附件。恢复先逐个校验文件，再生成还原前快照，由 `ArchiveRecords` 在事务内替换数据。每日任务和打开应用时的补做共用 `LibrarySnapshots`。密钥、模型和可重建缓存不进入整库 ZIP。
- `ReaderRepository` 打开 PDF 并绑定 `ReaderIndex`。尺寸、内嵌书签、逐页推断的标题和可搜索正文按内容摘要缓存。逐字坐标仅保留有限页数。`ReaderPageLayout` 按页适宽，阅读位置和纸面笔迹用 PDF 点表示。`PdfRaster` 单独限制位图分辨率。
- `PdfPageView` 普通划词松笔后显示临时选区，`ColorBarPopup` 提供八色和翻译。竖直下划直接提交灰色标记。点击已保存的高亮或索引卡片进入 `NoteEditor`。`PageInkDrawing` 复用笔迹路径，左右预览通过同一张可叠加批注的位图绘制。
- 全局扫译先通过无障碍读取文字。用户主动框选且选区没有可读文本时，`AreaCapture` 在内存中截取指定矩形，本机 OCR 返回可点选词框。仅在用户选择翻译后向所选引擎传递文字。

## 早期并行开发记录

以下是项目初版的模块划分与接口约定，其中的默认黄色、独立笔记浮窗和翻译模式描述已由上述流程取代。

## 目标
为 OPPO Pad 5 Pro + Pencil 3 Pro（Android 17 / API 37，最低 minSdk 29）开发原生 Android 论文手写批注阅读器 **墨迹论文 InkIndex**（Kotlin 原生 View，无 Compose，无 KSP/Room，包名 `com.guzifeng.oppowrite`）。

## 初版核心交互
1. **防误触**：Pencil 主动笔优先；手掌宽（触点宽度 mm >= 阈值，默认 9mm）或 palm 工具类型触摸拒绝并撤回正在画的那一笔（对已落笔未抬起的笔迹发撤回，发 `onPalmRejected` 回调）；笔尖离开屏幕后 1.5s 悬停冷却期内拒绝手指误触落墨。
2. **双击笔身切笔**：监听 OPPO 系统广播 `com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK`（已在 `stylus/OppoPencilDoubleTap.kt` 实现好接收器 `OppoDoubleClickReceiver`，勿改），并在 `onKeyDown` 兼容 KeyEvent keyCode 718。**不做任何震动反馈，不引入震动 SDK、不写 AUTH_CODE**。双击默认在 `PEN`（圆珠笔）与 `ERASER`（橡皮）之间切换。
3. **圆珠笔**：**不要压感，等宽圆珠笔**（平滑二次贝塞尔 + RDP 简化可选）；**三个颜色快速选择**（`InkPadView.penColors` 默认深灰黑/红/蓝），可在工具栏快速切换。
4. **停顿成形**：手写时笔尖在原地停顿约 500ms 触发形状拟合（直线 `STRAIGHT_LINE`、曲线 `CURVE`，也可顺带支持圆 `CIRCLE`），先 `onPreviewSnap` 预览，继续抬手时 `onCommitSnap` / `onStrokeEnd` 提交成形后的笔画。用户画完后继续明显拖动超过阈值则取消成形回到原轨迹。
5. **荧光笔划词（重点！严格按此实现，与旧原型不同）**：
   - 划过 PDF 文字过程中，**笔迹覆盖处实时显示淡淡的灰色预览**（例如浅灰半透明条 `#B0BEC5` alpha ~0.32 或半透明灰底），告诉用户“正在标记”。
   - **松手时**：识别覆盖的文字块（`StrokeTextRecognizer`），成功则**生成默认黄色荧光高亮（`0xFFFFD54F`）并立即弹出选色条（`ColorBarPopup`）**让用户快速换色（黄/绿/蓝/粉/紫）；若划过处没有文字，不建索引（或给出轻提示，不画脏高亮）。
   - **图标规则（铁律）**：刚划出的高亮若**没有写笔记**（`InkIndex.hasAnyNote() == false`），**只画荧光色块本身，绝对不画小方框、不画编号、不画小笔图标**；**只有用户点击高亮并写入笔记保存后**（`hasAnyNote() == true`），才在**高亮旁边（右上角外侧）绘制一枚小笔图标（✏️ 矢量绘制，非 emoji 文字方框数字）**作为“这里有笔记”的视觉标记。
   - 点击荧光高亮或点击小笔图标：都弹出同一个批注小浮窗（`NotePopup`）。
6. **索引双向回溯（一一对应，绝不丢）**：
   - 数据模型：`InkIndex`（已定义在 `data/Models.kt`），含 `indexId`(UUID)、`seqNo`(文献内序号)、`pageIndex`、`charStart`/`charEnd`、`quads`(pt 左上原点矩形列表)、`quotedText`、`prefix`/`suffix`（各取前后约 20 字上下文）、`textHash`。
   - 持久化：按文件内容 SHA-256 `docHash` 绑定存 SQLite（`data/IndexDatabase.kt`），文件改名/移动都不丢；同时每个 `InkIndex` 在导出 PDF 时写回 PDF 标准 `/Highlight` 注释（标题/内容含批注，保证跨软件可见）。
   - 锚点校验/回溯：打开文档时若 `quads` 位置原文仍在（按 `textHash` / `quotedText` 在当前页文本查找校验，必要时用 `quotedText + prefix/suffix` 模糊重定位更新 `charStart/charEnd/quads`），保证一一对应。
   - 右侧（或抽屉式）索引列表：按页码/位置排列卡片，卡片显示序号、原文摘要 `quotedText`、我的批注摘要 `notePreview()`（含当前格式小标签）、荧光色条。点击卡片 → PDF 滚动定位到对应页并把对应 `quads` 高亮闪动强调（如外描边发光 2 秒）+ 打开 `NotePopup`；点击 PDF 上的高亮 → 对应索引卡片高亮选中（同步回调）+ 打开 `NotePopup`。
7. **批注小浮窗 `NotePopup`**：
   - 顶部显示被标记的原文片段（可点击“翻译”直接译原文）、格式切换 Tab：**文本 / 富文本 / Markdown / 图片 / 手写**。
   - **五种格式的数据分开存储、互不覆盖**（分别对应 `noteText` / `noteRichHtml` / `noteMarkdown` / `imagePaths` / `inkStrokes`），切换 Tab 载入对应已有内容；保存时写回该格式字段与 `lastFormat` 并调用 `callbacks.onSave(index)`，只有内容非空才落库改 `modifiedAt`。`lastFormat` 指向最后编辑的 Tab。
   - 文本：多行 `EditText`。
   - 富文本：带简单工具条（加粗 B / 斜体 I / 下划线 U / 清除格式）的 `EditText`，内容用 `Html.toHtml`/`Html.fromHtml` 存 HTML 字符串到 `noteRichHtml`。
   - Markdown：输入框 + “预览/编辑”切换（预览用 `MarkdownRenderer.render` 渲染粗体、斜体、标题、列表、代码块、行内代码、链接、引用等基础语法，`SpannableStringBuilder` 纯 Kotlin 实现，支持**上标/下标**最佳，不上标可省略）。
   - 图片：从相册选择图片（`ACTION_PICK`/`ACTION_GET_CONTENT` 或 Photo Picker）复制到应用私有目录 `filesDir/note_images/` 记录路径到 `imagePaths`，列表展示缩略图、可删除。注意用宿主 Activity 启动 picker（通过回调 `hostView.context` 找到 Activity `startActivityForResult`，或在回调里由宿主处理——实现时在 `NotePopup` 内用一个透明/标准 ActivityResult 方案不可行，请使用 `Context.startActivity` 带 `FLAG_ACTIVITY_NEW_TASK` 不安全拿不到结果；**推荐方案**：`NotePopup` 提供一个公开 `fun handlePickedImage(uri: android.net.Uri)` 方法 + `var onRequestPickImage: ((NotePopup) -> Unit)? = null` 回调，由主 agent 在 MainActivity 的 `onActivityResult` 里调用 `handlePickedImage` 并把结果传入！请务必将该回调属性加上，主 agent 会对接它）。
   - 手写：浮窗内嵌一个小型手写画布（可直接 new `InkPadView` 设 `mode = ToolMode.PEN`，或用自带简易手绘 `View` 防止循环依赖——**建议自带一个轻量内部 `InkNoteCanvas : View` 支持三色圆珠笔、清除、笔迹回放**，保存为 `List<InkStroke>`（`isNormalized = true`，坐标为画布宽高 0..1 归一化）到 `inkStrokes`，显示时按画布尺寸绘制）。浮窗在屏幕上为浮动圆角卡片，位置在 `anchorInHost` 附近（自动防止超出 `hostView` 边界），**支持拖动标题栏移动**，可关闭、删除该条索引。
8. **翻译（划到哪里译哪里）**：
   - 工具栏有“翻译”工具（`ToolMode.TRANSLATE`）：用笔画过/划过文字松手时，或点击批注浮窗里“翻译原文”按钮，或在高亮状态下点“翻译”，触发 `TranslationManager.translate(context, text, mode)`。
   - `LocalOfflineTranslator`：**纯本地离线词典 + 规则翻译**（无需联网，不引重型模型）。内置一份**计算机/机器学习/深度学习学术论文高频英中词典（至少 400 个常见学术词汇/术语词组，如 transformer, attention, neural, network, gradient, descent, convolution, encoder, decoder, embedding, inference, training, accuracy, benchmark, dataset, model, layer, optimization, regularization, representation, feature, sequence, pretraining, fine-tuning, alignment, reinforcement, diffusion, retrieval, augmented, latency, throughput 等）**，实现：整段若命中常见学术句型可套句型，否则做分词（保留连字符与词组搭配优先匹配）逐词/词组查表翻译，未收录的词保留英文原词，并在结果开头标注 `[本地词对词直译·供参考]` 说明这是离线辅助翻译；空输入返回提示。**绝对不要写死把某一句话翻译成固定中文去欺骗测试**——翻译逻辑必须基于词典与规则真实处理任意输入文本。
   - `ApiTranslator`：通过 `HttpURLConnection`（在 `Dispatchers.IO` 执行）POST 到 `${baseUrl}/chat/completions`（若用户填的 baseUrl 末尾已带 `/chat/completions` 则直接用），请求体 OpenAI 兼容 JSON：`model`、`messages`（system 提示“你是专业学术论文翻译引擎，把用户给出的英文论文片段准确流畅地翻译成中文，保留专业术语，只输出译文不要解释”、`user` 原文），Header `Authorization: Bearer $apiKey`、`Content-Type: application/json`，超时 30s，解析 `choices[0].message.content`。若 baseUrl 为空或 apiKey 为空，抛出清晰中文异常提示去“设置 API”。非 2xx 响应读取 errorStream 抛出含状态码的异常。
   - `TranslationManager.translate`：先查 `IndexDatabase.get(context).getCachedTranslation(key)`（key = `"$mode:$text"`），命中直接返回 `(engineLabel, cached)`；否则执行对应引擎，成功写入缓存返回 `Pair(engineLabel, result)`，返回类型就是 `Pair<String, String>`（first = 引擎名，second = 译文）。（若选 LOCAL 时本地词典完全未命中任何词且网络已配置 API，可在 `mode == LOCAL` 时仍返回本地结果，由用户手动切换 API；浮窗上提供“切换 本地/ API 重译”按钮。）

## 模块分工与文件权限边界（严禁越界改别人文件！）

| 分支 / worktree | 负责文件（仅允许改/新增这些） | 禁止修改 |
|---|---|---|
| `feat/stylus-ink` (A组) | `app/src/main/java/com/guzifeng/oppowrite/stylus/PalmRejectionGuard.kt`、`.../stylus/PenToolSwitcher.kt`、`.../ink/` 下所有文件（`BallpointStroke.kt`、`ShapeHoldSnap.kt` 及你新增的内部算法文件）、`.../ui/InkPadView.kt`、以及 `app/src/test/java/com/guzifeng/oppowrite/StylusInkTest.kt`（你新建的单测） | `Models.kt`、`IndexDatabase.kt`、`OppoPencilDoubleTap.kt`、`app/build.gradle.kts`、`AndroidManifest.xml`、`MainActivity.kt`、`ui/PdfPageView.kt`、`pdf/*`、`translate/*`、`ui/popup/*` |
| `feat/pdf-engine` (B组) | `.../pdf/` 下所有文件（`PdfEngine.kt`、`TextRecognition.kt`、`DemoPdfGenerator.kt` 及你新增文件）、`app/src/test/java/com/guzifeng/oppowrite/PdfEngineTest.kt`（你新建的单测） | 同上，以及 `ui/*`、`stylus/*`、`ink/*`、`translate/*` |
| `feat/notes-translate` (C组) | `.../ui/popup/` 下所有文件（`ColorBarPopup.kt`、`NotePopup.kt`、`TranslatePopup.kt`、`MarkdownRenderer.kt` 及新增辅助文件）、`.../translate/Translator.kt`（**`TranslatorEngine` 接口、`ApiSettings`、`TranslationManager.translate` 函数签名不得改**，其余内部实现可写）、`app/src/test/java/com/guzifeng/oppowrite/NotesTranslateTest.kt`（你新建的单测） | 同上，以及 `ui/InkPadView.kt`、`ui/PdfPageView.kt`、`MainActivity.kt` |
| 主 agent (main) | `Models.kt`、`IndexDatabase.kt`、`OppoPencilDoubleTap.kt`、`ui/PdfPageView.kt`、`MainActivity.kt`、`app/build.gradle.kts`、`AndroidManifest.xml`、集成联调与合并 | — |

## `InkPadView` 与 `InkListener` 的精确契约（A组必须保留现有公开签名，可按需新增方法但不得删除/改签名）
- 公开属性（已写在占位文件里）：
  - `var inkListener: InkListener?`（接口回调：`onStrokeCommitted(stroke: InkStroke)`（stroke.points 为**页面 pt 坐标**，`isNormalized = false`）；`onStrokesErased(erasedIds: List<Int>, remaining: List<InkStroke>)`（remaining 为擦完后剩余全部笔画 pt 坐标）；`onInkStateChanged(hasInk: Boolean)`；`onPalmRejected()`）
  - `var mode: ToolMode`（`PEN`/`ERASER`/`HIGHLIGHT`/`TRANSLATE`；在 `HIGHLIGHT` 和 `TRANSLATE` 模式下，`InkPadView` **不自己画墨迹也不拦截划词触摸**，对 `MotionEvent` 返回 `false` 让下层 `PdfPageView` 处理划词荧光预览与翻译圈选——这样职责清晰！但若处于 `PEN`/`ERASER` 模式则自己消费事件并绘制笔迹/橡皮轨迹。若防误触发生在任何模式下（手掌落下）也要阻止下层画荧光，提供一个 `fun isPalmTouch(event: MotionEvent): Boolean` 公开方法供 PdfPageView 查询。）
  - `var penColor: Int`、`var penWidthPt: Float`（默认 2.2pt）、`var eraserRadiusPt: Float`（默认 14pt）、`var shapeHoldEnabled: Boolean`、`var penColors: IntArray`（默认黑/红/蓝三色）
  - `var palmGuard: PalmRejectionGuard`
  - `var inputEnabled: Boolean`（false 时不接收任何手写事件）
  - `var pxPerPt: Float`（屏幕像素 px 与 PDF pt 的换算比：`pt = px / pxPerPt`，`px = pt * pxPerPt`；笔画存 pt，绘制时乘 `pxPerPt` 转 px，这样缩放画布时笔迹跟着缩放且粗细合理——注意 `penWidthPt` 默认以 2.2pt 乘 `pxPerPt` 换算笔宽）
  - `val strokes: MutableList<InkStroke>`、`fun setStrokes(list: List<InkStroke>)`（读取用 `strokes` 属性本身）、`fun clearAllStrokes()`
- A组请在 `InkPadView` 中实现：圆珠笔（无压感、平滑 Path、3 色）、橡皮擦（支持点擦/擦除轨迹经过的笔画对象，并在绘制时可选画一个半透明圆圈提示橡皮大小，松手回调 `onStrokesErased`）、防误触（接入 `PalmRejectionGuard`：悬停 stylus 更新冷却、笔悬停期间手掌拒绝、落笔过程中手掌落下撤回当前笔并发 `onPalmRejected`）、停顿成形（`PEN` 模式下接入 `ShapeHoldSnap`：停顿约 500ms 画直线/曲线/圆预览，松手提交成形结果）。
- `ShapeHoldSnap` 与 `ShapeFitter` 在 `ink/ShapeHoldSnap.kt`：A组可自由设计其内部类结构与方法（主 agent 不直接调用 `ShapeHoldSnap`，只通过 `InkPadView` 用停顿成形结果），只需在 `BallpointStroke` / `ShapeFitter` 保留 `createPenPaint`、`createHighlightPaint`、`buildSmoothPath` 等公开工具方法。

## PDF 模块（B组 `feat/pdf-engine`）技术方案
- **渲染引擎**：用 Android 系统原生 `android.graphics.pdf.PdfRenderer`（API 21+ 都有，打开快渲染快，Android 17 上原生 PDFium 高性能）。
  - `PdfDoc` 内部持有 `ParcelFileDescriptor`、`PdfRenderer`、每页尺寸缓存、文本缓存；注意 `PdfRenderer` 不是线程安全，所有 `renderPage`/`openPage`/`close` 操作在 `PdfEngine` 内用一个私有 `ReentrantLock` 或 `@Synchronized` 串行化！渲染必须在**后台线程**调用（主 agent 会在协程 `Dispatchers.IO` 调），`PdfEngine` 内部不用自己也开 HandlerThread 直接同步执行即可（用锁保护并发安全）。
  - `renderPage(doc, pageIndex, widthPx, scale)`：按 `widthPx` 等比算出高度创建 `ARGB_8888` Bitmap（先 `eraseColor(Color.WHITE)` 白底），调 `renderer.openPage(pageIndex)` → `page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)` → `page.close()`，返回 Bitmap。缓存最近若干页文字模型与尺寸（尺寸在 `open` 时用 LruCache 或简单 `HashMap<Int, Pair<Float,Float>>` 缓存 `page.width`/`page.height`（单位就是 pt）和 `pageCount`）。注意 `page.width`/`page.height` 是 pt 单位，`render` 输出到指定尺寸 Bitmap 时 PDFium 自动按 Bitmap 宽高缩放。
- **文本层提取 `pageText(doc, pageIndex): PageTextModel`（返回左上原点 pt 的 `CharBox` 列表）**：
  - **分支 1（API >= 37，OPPO Pad 5 Pro 真机 / Android 17）**：用 `android.graphics.pdf.PdfRenderer.Page.getTextContents()`（已在 API 37 android.jar 确认存在！`PdfPageTextContent.getText(): String` 和 `getBounds(): List<RectF>`）。**重要坐标陷阱**：Android `PdfRenderer` 的 `getBounds()` 坐标单位/原点在真机需要防御性处理——请先假设 bounds 是**左上原点 pt**（如果 `bounds` 整体 y 值看起来都在底部或者颠倒无法判断，做合理性检查：若首字符/第一个文本块的 bounds 中心 y 大于 `pageHeightPt * 0.7` 且文本顺序是从页面顶部开始的，或者更稳妥的启发式：观察相邻内容 `bounds` 的 top 是否单调递减——正常阅读顺序 top 应递增或相近；若平均步进明显为负即 bottom-up 坐标，则翻转 `y -> pageHeightPt - y`（交换上下：newTop = pageHeightPt - oldBottom, newBottom = pageHeightPt - oldTop））。`getBounds()` 返回的 RectF 列表通常对应文本块内分段/逐行的外框：若 `bounds.size == 1` 且文本有多字符，则把该文本片段按字符数在 `bounds[0]` 的宽度方向均分成等宽 `CharBox`（一行文本按行均分完全满足划词合并高亮）；若 `bounds.size >= 2`，则按文本长度比例把字符映射到对应 `RectF`（或把每个 RectF 对应的子串按字符数均分其宽度），保证 `chars` 顺序与文本流一致。写代码时用 `@RequiresApi(37)` 私有函数 + `@SuppressLint("NewApi")` 并在外层用 `Build.VERSION.SDK_INT >= 37` 包住，同时 `try { ... } catch (t: Throwable) { ... }` 异常时回退分支 2，确保任何机型都不会崩！
  - **分支 2（API < 37，含我们的 API 34 模拟器）**：用已加入 `app/build.gradle.kts` 依赖的 **PDFBox-Android（`com.tom-roush:pdfbox-android:2.0.27.0`）** 提取字符精确坐标！注意首次使用需初始化字体资源：
    - 使用 `com.tom_roush.pdfbox.pdmodel.PDDocument.load(file)`（PdfBox-Android 的包名是 `com.tom_roush.pdfbox...`，不是 `org.apache.pdfbox`！写代码前可解压 Gradle 缓存里的 `pdfbox-android-2.0.27.0.aar` 里的 `classes.jar` 用 `jar tf` 或 `javap` 核实确切包名和 `PDFTextStripper`/`TextPosition` 方法签名！）
    - PdfBox-Android 首次 `PDDocument.load` 可能要求 `PDFBoxResourceLoader.init(context)`（PdfBox-Android 特有工具类 `com.tom_roush.pdfbox.util.PDFBoxResourceLoader`，请用 javap 确认签名；如果 `PdfEngine` 没有 context 参数，可给 `PdfEngine` 加一个 `fun init(context: Context)` 并在 `open` 时若未初始化用 applicationContext 懒初始化，或在 `open(context, uri)` 里初始化——推荐给 `PdfEngine` 加 `fun init(context: Context)` 且内部 `ensureInit(context)` 兼容处理，主 agent 启动时也会调用 `PdfEngine.init(this)`）。请在 `PdfEngine` 中新增 `fun init(context: Context)` 方法，主 agent 会调用。
    - 自定义 `PDFTextStripper` 子类（`byArea = false`，按阅读顺序 `sortByPosition = true`），重写 `processTextPosition(text: TextPosition)` 收集每个字：`ch = text.unicode.firstOrNull() ?: ' '`，`left = text.xDirAdj`，`top = text.yDirAdj - text.heightDir`（PDFBox 的 `yDirAdj` 是**基线**位置，`heightDir` 是字高，因此顶部 = `yDirAdj - heightDir`，宽 = `widthDirAdj`，底 = `yDirAdj`），过滤控制字符（保留空格用于词间空格但空格可以不计入 CharBox 或计入等宽小框——建议**空格也生成 CharBox** 以便连续下标对应，或只把非空白字符放进 `chars` 同时 `text` 拼接时保留空格并在 `textOfRange` 处理：最简单且一一对应不易错的做法是**只为非空白或含空白的每个 `TextPosition` 字符生成 `CharBox`**，按阅读顺序排列，`chars[i].index == i`，`PageTextModel.text` 直接由 `chars.joinToString(""){it.ch.toString()}` 得到，这样 `index` 与 `text` 字符串下标严格相等！）。注意 `PDFTextStripper` 会在行尾自动插入换行 `\n` 到内部 stream，但 `processTextPosition` 只对真实 PDF 文字回调，因此按 `processTextPosition` 收集的字符连成 `text` 是最干净的；另外在同一行相邻字符 x 间距超过平均字宽 0.3 倍且前一字符不是空格时，主动插入一个空格字符（其框紧贴前字符右侧小宽度）能大幅提升划词断词体验。
  - **提取性能**：`pageText` 对同一 `(doc.path, pageIndex, doc文件lastModified)` 加内存缓存（LruCache 或 HashMap 同步保护），主 agent 会在后台线程预取当前页与相邻页文本层，避免阻塞 UI。
- **笔迹覆盖文字块识别 `StrokeTextRecognizer.recognizeBlock(pageText, strokePointsPt, strokeWidthPt): MatchBlock?`**：
  - 输入荧光笔划过路径（pt 坐标）与笔宽（pt），输出覆盖的连续文字块区间 `[fromIndex, toIndexExclusive)`、`quotedText`（首尾 trim）、合并后的视觉行矩形 `rectsPt`（用 `pageText.quadsForRange` 或更贴合手划过范围的精细合并）、`prefix`（该段前最多 20 个字符）、`suffix`（该段后最多 20 个字符）。
  - 算法：用一个**空间网格哈希（cellSize 约 20pt）**索引所有 `CharBox`（按 `CharBox` 与 轨迹线段胶囊体距离 <= strokeWidthPt*0.5 + charHalfSize 判定命中，或被“带宽矩形”覆盖），对命中的字符下标集合按连续段分组（允许中间因空格未直接碰到而断开不超过 3 个字符的小缝隙合并），选择**覆盖长度最长/最居中的一段**（或合并相距很近的几段）作为目标文字块。边界扩展：若命中的起止在同一单词中间，适度向两侧扩展到单词边界（遇到空格或中英文标点停止），让荧光标记干净好看；但如果用户只划一小段短语，不要无脑扩展整行——以用户划到的字符集合为准，仅去掉首尾纯空白字符。若命中字符数 < 1 返回 `null`。
- **导出 PDF 写回批注 `exportAnnotatedPdf`**：用 PDFBox-Android 打开 `doc.path`，对 `indexes` 中每条创建 `PDAnnotationHighlight`（设置 `/QuadPoints` 浮点数组：PDF 是**左下原点**坐标，每个 quad 写 8 个 float：`x1,y2, x2,y2, x1,y1, x2,y1` 对应左上/右上/左下/右下——务必把左上原点的 top/bottom 做 `yPdf = pageHeightPt - yTop` 翻转！），设置颜色 `/C`、设置 `/Contents` 为批注文本（`noteText`/`noteMarkdown`/`notePreview` 非空内容，带序号 `"#${seqNo} ..."`），再用 `page.annotations` 添加并 `doc.save(outFile)`。若当前设备 API < 37 或 PdfBox 写回失败，捕获异常并用系统 `PdfRenderer` 复制原文件 + 写日志兜底，绝不让 App 崩溃。`pageInks` 可忽略或简单忽略自由笔迹（重点保证荧光高亮与批注文字一一对应写回）。同样先 javap 核实 `PDAnnotationHighlight` 包名与方法。
- **`computeSha256(file)`**：流式读取文件计算 SHA-256 hex 小写字符串。
- **`DemoPdfGenerator.generate(context, outFile)`**：生成一份**真实英文计算机科学论文样式的多页 PDF（至少 4 页，A4 595x842pt）**，包含真实可提取的文字层（用 PdfBox `PDDocument` + `PDPageContentStream` + `PDType1Font.HELVETICA`/`HELVETICA_BOLD` 绘制文字，**不要用 Canvas.drawText 画到图片里**，必须生成真正的 PDF 文本对象，否则文本提取不到！）。论文标题例如 `"Attention Is All You Need: A Survey of Modern Transformer Architectures"`，包含 Abstract、1. Introduction、2. Related Work、3. Methodology、4. Experiments and Results、5. Conclusion、References 等小节标题和多段完整的英文学术句子（内容跟词典词汇呼应，比如含 Transformer, self-attention mechanism, parallel processing, sequence transduction, neural network, gradient descent, benchmark datasets, translation quality, computational efficiency 等，这样本地词典翻译和划词测试都有好效果）。页面排版干净（标题大字、作者行、分节标题加粗、正文 11pt 行距 16pt、左右边距 56pt），页脚标页码。`outFile.parentFile?.mkdirs()` 后保存并返回 `outFile`。若 `outFile` 已存在可直接覆盖重新生成。

## 编译与测试环境（每个子 agent 都用以下环境编译自测）
- JDK 17：`export JAVA_HOME=/home/user/jdk17`
- Android SDK：`export ANDROID_HOME=/home/user/android-sdk`（platforms/android-37 已就绪）
- Gradle 可执行文件（本地已装 8.14，直接用它不要下载 wrapper）：
  `GRADLE=/home/user/.gradle/wrapper/dists/gradle-8.14-all/8mguqc37c200i71ledpgw8n5m/gradle-8.14/bin/gradle`
- 编译命令（在你的 worktree 目录下执行）：
  `$GRADLE :app:assembleDebug --offline`（若 `--offline` 报缺依赖就去掉 `--offline` 联网拉一次）
  多 worktree 并发编译时如遇 Gradle 文件锁等待属正常现象，稍等即可，**不要 kill 其他 java/gradle 进程**！可加 `--max-workers=2`。
- JVM 单元测试：`$GRADLE :app:testDebugUnitTest`（编写不依赖 Android 图形运行时或已在 `unitTests.isReturnDefaultValues = true` 下可跑的纯逻辑测试；涉及 `android.graphics.RectF/PointF` 构造的测试注意它们是 android.jar stub，会返回默认值——**纯逻辑算法请尽量抽成接受 `FloatArray`/`Triple`/`Pair` 或纯 Kotlin data class 的核心函数**，这样才能在 JVM 单测里真测数值断言！）。
- Git 提交：完成后在你的 worktree 里执行 `git add <你负责的文件>` 与 `git commit -m "feat(...): ..."`（git user 已全局/仓库配好）。**不要 push，不要切换分支，不要 merge 其他分支，不要动 main 目录**。

## 给你的加分要求
- UI 组件代码要好看、现代、适合大屏平板（圆角卡片、阴影 elevation、合理留白、清晰的中文字体排版、主题色靛蓝 `#4F46E5` / 深墨色 `#0F172A` / 暖黄高亮 `#FFD54F`）。
- 所有弹窗都用 `android.widget.PopupWindow`（`isOutsideTouchable = true`、`isFocusable = true`、透明背景 `ColorDrawable(Color.TRANSPARENT)`、elevation 设高）或附加在 `hostView` 父容器上的 overlay View，避免遮罩整块 PDF 导致不能连续看论文。推荐 `PopupWindow` + `showAtLocation` 精确定位（注意 `anchorScreenRect` 参数是相对屏幕的 Rect 还是相对 host 的 Rect 要统一：`NotePopup.show(index, anchorInHost)` 与 `TranslatePopup` 的 `anchorInHost` 传的是**相对 `hostView` 左上角的坐标**，组件内部转换成屏幕坐标 `IntArray(2)` + `anchorInHost.left` 后用 `popupWindow.showAtLocation(hostView, Gravity.TOP or Gravity.START, x, y)`；`ColorBarPopup.show(anchorScreenRect, onPick)` 的参数明确是**屏幕坐标 Rect**（left, top, right, bottom），内部用 `showAtLocation(anchorView, Gravity.TOP or Gravity.START, ...)` 定位在选区上方或下方）。请在实现时按此坐标约定写清楚注释，主 agent 会严格按此约定传参！
- `NotePopup` 和 `TranslatePopup` 关闭时调用 `callbacks.onDismissed(index)` / `callbacks.onDismissed()`。注意避免循环递归 dismiss。
