# 墨迹论文 InkIndex（oppo-write）

面向 **OPPO Pad 5 Pro + Pencil 3 Pro（目标 Android 17 / API 37）** 的 Zotero 式原生 Android 论文手写批注阅读器。

- 包名：`com.guzifeng.oppowrite`　应用名：**墨迹论文 InkIndex**
- 语言与架构：Kotlin（原生 View 绘制体系，无重型跨平台框架），`minSdk 29` / `compileSdk 37` / `targetSdk 37`
- 远端仓库：`https://github.com/Guzifeng0613/oppo-write.git`（SSH：`git@github.com:Guzifeng0613/oppo-write.git`）

## 功能特性
1. **手写笔与防误触（无震动反馈）**
   - 三层防误触：笔落笔/悬停后冷却窗拦截手指、掌宽（`touchMajor` 换算 mm）阈值识别、书写中途手掌落下触发 `ACTION_CANCEL` 撤回并丢弃误触段。
   - 笔身双击切「圆珠笔 ↔ 橡皮擦」：监听 ColorOS 官方广播 `com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK`（Manifest 声明 `com.oplus.ipemanager.permission.receiver.DOUBLE_CLICK`），并兼容厂商 KeyEvent `718` 与笔尾 `TOOL_TYPE_ERASER`；**不接入任何震动 SDK、无需 `AUTH_CODE`**。
2. **圆珠笔与停顿成形**
   - 无压感等宽圆珠笔（中点二次贝塞尔平滑），工具栏圆珠笔右侧紧挨 **黑 / 红 / 蓝三色圆点一键快选**（双击切回圆珠笔时记忆上次颜色），笔宽可调。
   - 停顿 **500ms** 自动成形：快速画直线、平滑曲线（贝塞尔拟合），书写移动中自动取消成形计时。
3. **PDF 快速打开与文字层提取**
   - 系统原生 `android.graphics.pdf.PdfRenderer` 渲染位图（邻页预渲染缓存）+ PDFBox 懒加载文本会话。
   - Android 17（API 37+）优先调用系统 `PdfRenderer.Page.getTextContents()`；低版本自动回退 PDFBox 字符级精确框提取，统一左上原点 pt 坐标。
4. **荧光笔划词交互（严格按需求）**
   - 划动过程中显示**淡灰色半透明预览**（标识“已标记选区”）；
   - 松手变为**默认黄色荧光**，同时弹出 **5 色选色条**（琥珀黄 / 薄荷绿 / 天空蓝 / 蜜桃粉 / 薰衣紫）可一键改色；
   - **没写笔记的高亮只显示荧光本身，不画任何小方框、编号或小图标**；**只有写入过任意一种笔记后，才在高亮第一行右端外侧显示一枚小铅笔图标**。
5. **小浮窗批注与五种独立格式**
   - 点击荧光区或小笔图标，在旁弹出 `NotePopup` 小浮窗，支持 **文本 / 富文本 / Markdown / 图片 / 手写** 五种格式标签切换，**五种格式分字段独立存储互不覆盖**，浮窗内也可一键「翻译原文」。
6. **索引列表与双向回溯（一一对应防丢失）**
   - 右侧 310dp 常驻索引栏：按序号 `#seqNo`、页码、荧光色条、原文引用 `quotedText`、笔记预览展示，有笔记时显示「✏️ 有笔记·格式」胶囊，无笔记时显示「纯荧光标注」。
   - 数据与 PDF 文件内容 **SHA-256 `docHash`** 绑定，附字符区间 + 文本哈希 + 前后缀文本锚点自愈（同内容重新导入文件路径变化也能找回）。
   - 点索引卡 → 滚动回对应页对应高亮、闪烁高亮外框并自动弹出该条笔记小浮窗；点 PDF 高亮 → 同步选中侧栏对应索引卡并弹出笔记浮窗。
7. **导出与双通道翻译**
   - 导出标准 PDF `/Highlight` 批注（带 QuadPoints 和 `/Contents` 笔记内容）+ 自由手写笔画矢量墨迹，通过系统分享面板导出。
   - 翻译支持**本地离线学术词对词词典**（含常见论文短语优先匹配与词形还原、SQLite 翻译缓存）与 **OpenAI 兼容 API 大模型翻译**（自定义 Base URL / API Key / Model，支持局域网 HTTP 明文与 `10.0.2.2` 测试端点）。

## Git Worktree 并发模块分工与分支
本项目采用 git worktree 并行开发后由主控总装合并（三个模块分支也已推送远端供审阅）：

| 分支 | Worktree 职责 | 核心文件 | 状态 |
| --- | --- | --- | --- |
| `feat/stylus-ink` | 手写笔适配、防误触、圆珠笔/荧光/橡皮笔迹、停顿成形、手写板 View | `stylus/PalmRejectionGuard.kt`、`stylus/PenToolSwitcher.kt`、`ink/*`、`ui/InkPadView.kt`、`StylusInkTest.kt` | 已合并至 `main` |
| `feat/pdf-engine` | PDF 打开渲染、双路文本层字符框提取、笔迹命中文字块、演示论文生成、PDF 批注导出 | `pdf/PdfEngine.kt`、`pdf/TextRecognition.kt`、`pdf/DemoPdfGenerator.kt`、`PdfEngineTest.kt` | 已合并至 `main` |
| `feat/notes-translate` | 选色条、五种格式笔记浮窗、Markdown 渲染、手写批注画布、翻译浮窗、本地词典 + API 翻译 | `ui/popup/*`、`translate/Translator.kt`、`NotesTranslateTest.kt` | 已合并至 `main` |
| `main`（主控） | 共享数据契约 `Models.kt` / `IndexDatabase.kt`、`PdfPageView.kt` 三层叠加、`MainActivity.kt` 总装、Manifest/权限/导出与仪器测试 | 整合层全部文件 | `main` 主干 |

## 构建与测试
- 环境：JDK 17，Android SDK `platforms;android-37`，Build-Tools `36.0.0`，Gradle `8.14`，AGP `8.13.2`，Kotlin `2.2.20`。
- 本地 JVM 单元测试（24 项全部通过，覆盖防误触/切换/几何成形/划词命中/短语优先离线翻译/Markdown 渲染/多格式独立性）：
  ```bash
  ./gradlew :app:testDebugUnitTest
  ```
- 打包 Debug APK：
  ```bash
  ./gradlew :app:assembleDebug
  # 产物：app/build/outputs/apk/debug/app-debug.apk
  ```
- 模拟器 / 真机仪器测试（需在已连接 `adb devices` 的设备上运行，验证 PDFBox 真字体环境、演示论文生成渲染、文本层字符框坐标、真实行划词识别、SQLite 五格式持久化、标准 `/Highlight` PDF 导出）：
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  # 或安装两个 APK 后：
  adb shell am instrument -w -r com.guzifeng.oppowrite.test/androidx.test.runner.AndroidJUnitRunner
  ```

## 模拟器与 OPPO 真机差异说明（重要）
- 模拟器（AOSP Android 14 / API 34）没有 ColorOS `ipemanager` 系统服务：
  - **文字层提取**在模拟器上走 PDFBox 分支，到 **OPPO Pad 5 Pro（Android 17）真机**上会自动切换到系统原生 `getTextContents()` 快路径；
  - **双击笔身广播**在 OPPO 真机上由系统广播发出（App 已声明接收权限与 IntentFilter）；在普通模拟器里可用广播或 KeyEvent 718 模拟验证 App 内切换逻辑（需发送方持对应权限或走调试入口）；
  - **Pencil 3 Pro 压感**：产品需求明确**圆珠笔不需要压感（等宽）**，因此未依赖压感曲线；防误触掌宽和笔优先级在真机 Pencil 上效果最佳。
- 首次打开 App 若书架为空，会自动生成一篇 4 页 A4 英文论文《Attention Is All You Need: Efficient Transformer Architectures for Long Sequence Transduction》供立即体验全部手写、荧光、批注、回溯与翻译功能；也可点左上角「文献库」导入本机任意文字型 PDF。

## 开源许可与致谢
本项目代码以 MIT License 开源。手写笔适配、防误触与 PDF 批注思路参考了多个优秀开源项目（OTactNote / Xnotes、PenPad 等，MIT 许可证）。详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 硬件加速与驱动中心（v1.1.0 新增）
- 工具栏点击 **「⚡ 加速」** 进入驱动管理页（`com.guzifeng.oppowrite.gpu.GpuAccelActivity`）。
- **内置离线包一键安装**：已内置 `A8xx`（适配 OPPO Pad 5 Pro 的 Adreno 840）、`Banners-AIO`、`Standard` 三个官方构建包，无需联网点一下即可安装，强制官方 SHA-256 与 ELF 16KB 页对齐校验。
- **在线商店与本地导入**：支持拉取最新/历史 Turnip 构建目录（多镜像故障转移 + SHA-256 校验），以及 SAF 本地导入 `.zip` / `.so`。
- **安全隔离自检**：在一次性 `:gpuprobe` 独立子进程内加载驱动（自动兼容 `vk_icdGetInstanceProcAddr` 与 `HMI` hwvulkan HAL 两种入口），真实执行 `vkCreateInstance` / `vkEnumeratePhysicalDevices` / `vkCreateDevice`，超时或崩溃自动杀子进程、触发 SHA-256 熔断隔离并回退原厂驱动。
- **阅读器即时加速开关**：笔迹与荧光 GPU 硬件层（`LAYER_TYPE_HARDWARE`）、最高 144Hz 高刷新率跟手、相邻页预渲染缓存。
- 详细说明与许可证边界见 [docs/GPU_ACCEL_GUIDE.md](docs/GPU_ACCEL_GUIDE.md) 与 `THIRD_PARTY_NOTICES.md`。
