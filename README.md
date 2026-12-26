# 墨迹论文 InkIndex（oppo-write）

面向 **OPPO Pad 5 Pro + Pencil 3 Pro（目标 Android 17 / API 37）** 的 Zotero 式原生 Android 论文手写批注阅读器。

- 包名：`com.guzifeng.oppowrite`　应用名：**墨迹论文 InkIndex**
- 语言与架构：Kotlin（原生 View 绘制体系，无重型跨平台框架），`minSdk 29` / `compileSdk 37` / `targetSdk 37`
- 远端仓库：`https://github.com/Guzifeng0613/oppo-write.git`（SSH：`git@github.com:Guzifeng0613/oppo-write.git`）

## 阅读界面

[查看分级文献库、横竖屏预览和操作指南](docs/READER_UI.md)

打开应用进入文献库，选中目录后导入 PDF，或点「演示论文」开始阅读。横屏宽窗口默认显示左侧目录、中间正文和右侧笔记。竖屏和窄分屏以文档为主，侧栏按需滑出。

**划过文字 → 松笔保留淡灰选区 → 点颜色立即高亮 → 再点高亮写笔记**。只需查词时，在淡灰选区上点「翻译」即可，文档中不会多出一条高亮。

![松笔时的淡灰选区和五个色点](docs/ui/selection.png)

## 功能特性

- **本地文献库**支持多级目录、移动、标题搜索、阅读进度和从其他应用打开 PDF。根据文件内容识别重复导入，SQLite 保存笔记、批注、纸面笔迹和阅读位置。
- **PDF 阅读**使用系统 PdfRenderer 和邻页缓存。优先读取内嵌书签，无书签时尝试从文字层提取章节。划词优先使用 PDFBox 字符框，API 37 上可回退至系统文字接口。无文字层的扫描件支持页面浏览和自由书写。
- **选区与高亮**支持五色标注、跨行、双栏和相邻两页划词。跨页翻译会按阅读顺序合并原文，点色则按页保存。取消或翻译会清除临时选区。添加笔记后高亮旁显示小铅笔。
- **笔记**默认使用富文本。手写画布支持笔尾擦除、橡皮擦和撤销，新笔迹随画布等比缩放。更多菜单保留纯文本、Markdown 和图片。横屏在右栏编辑，竖屏在覆盖式抽屉内编辑。
- **纸面批注**支持黑、红、蓝等宽圆珠笔、可调笔宽、停顿成形、橡皮擦和防误触。支持 OPPO Pencil 双击广播、按键 718 和笔尾橡皮事件。
- **翻译**默认使用混元 Hy-MT1.5，本地模型需按提示导入或下载。可在「阅读设置 → 翻译设置」配置自定义术语，或用自己的百炼密钥启用 Qwen-MT。在线翻译会向百炼发送选中文字和已启用的辅助内容，可能产生费用。
- **全局悬浮扫译**在「阅读设置 → 全局悬浮扫译」开启。授权后点悬浮球「译」翻译其他应用的可读文字，长按可勾选段落。图片和未开放无障碍文字的界面无法取词。
- **导出**生成含标准 PDF `/Highlight` 和 `/Ink` 批注的文件，通过系统分享。图片和笔记手写画布在 PDF 中以数量摘要表示。

## 分支与代码

`last-main` 基于 `UI-main`，包含 `main` 的原生阅读、手写、翻译和驱动模块。应用使用本地 Kotlin 与 SQLite，无需部署文献服务器。

| 功能 | 核心代码 |
| --- | --- |
| 文献导入、去重、存储 | `data/ReaderRepository.kt`、`data/IndexDatabase.kt`、`data/Folder.kt` |
| PDF 渲染、目录与导出 | `pdf/PdfEngine.kt`、`pdf/PdfOutline.kt`、`pdf/PdfAnnotations.kt` |
| 文献库与自适应阅读 | `ui/LibraryShelf.kt`、`ui/ReaderWorkspace.kt`、`ui/ReaderNavigation.kt`、`ui/ReaderInspector.kt` |
| 划词、选色与编辑 | `pdf/ReadingFlowCore.kt`、`pdf/TextRecognition.kt`、`ui/PdfPageView.kt`、`ui/popup/` |
| 手写与硬件 | `stylus/`、`ink/`、`gpu/` |
| 翻译与设置 | `translate/hymt/`、`translate/qwenmt/`、`ui/TranslationSettings.kt` |
| 全局悬浮扫译 | `scan/`、`ui/GlobalScanSettings.kt` |

## 构建与测试

使用 JDK 17、Android SDK 37、Build-Tools 36.0.0 和 Gradle 8.14.3。项目使用 AGP 8.13.2 和 Kotlin 2.2.20。

```bash
gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

调试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。附加的 Android 17 主机测试使用 Robolectric 和 JDK 21。下面的命令分批执行，适合内存较小的机器。将 `JAVA21_HOME` 指向 JDK 21 的安装目录。

```bash
run_reader_tests() {
    gradle -PreaderTests -PreaderTestJava="$JAVA21_HOME/bin/java" :app:testDebugUnitTest "$@"
}
run_reader_tests --tests '*ReaderStorageTest*'
run_reader_tests --tests '*ReaderFlowTest.rich*' --tests '*ReaderFlowTest.folder*'
run_reader_tests --tests '*ReaderFlowTest.translate*' --tests '*ReaderFlowTest.portrait*'
run_reader_tests --tests '*ReaderFlowTest.highlight*' --tests '*ReaderFlowTest.panel*'
run_reader_tests --tests '*ReaderFlowTest.settings*' --tests '*ReaderFlowTest.every*'
run_reader_tests --tests '*ReaderFlowTest.later*' --tests '*ReaderFlowTest.recolour*'
run_reader_tests --tests '*ReaderFlowTest.crossPage*'
run_reader_tests --tests '*ReaderFlowTest.inkBoard*' --tests '*ReaderFlowTest.coldSettings*'
run_reader_tests --tests '*ReaderFlowTest.librarySettings*'
run_reader_tests --tests '*GlobalScanServiceTest*' --tests '*ReaderFlowTest.globalScan*'
```

主机测试通过 PDFBox 绘制实际 PDF，截图写到 `app/build/reports/reader/`。该测试代码仅在启用 `-PreaderTests` 时编译，不进入 APK。已准备 Robolectric 离线依赖时，可加 `-PreaderSdkDir=/path/to/jars`。

设备测试使用独立测试设备和横屏宽窗口，连接后运行 `gradle :app:connectedDebugAndroidTest`。系统 PdfRenderer、实体笔双击与手掌触控、模型实际推理和 Vulkan 探测需要在兼容设备上另行验证。

## 开源许可与致谢
本项目代码以 MIT License 开源。手写笔适配、防误触与 PDF 批注思路参考了多个优秀开源项目（OTactNote / Xnotes、PenPad 等，MIT 许可证）。详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 硬件加速与驱动中心（v1.1.0 新增）
- 从 **「阅读设置 → 硬件加速与驱动」** 进入驱动管理页（`com.guzifeng.oppowrite.gpu.GpuAccelActivity`）。
- **内置离线包一键安装**：已内置 `A8xx`（适配 OPPO Pad 5 Pro 的 Adreno 840）、`Banners-AIO`、`Standard` 三个官方构建包，无需联网点一下即可安装，强制官方 SHA-256 与 ELF 16KB 页对齐校验。
- **在线商店与本地导入**：支持拉取最新/历史 Turnip 构建目录（多镜像故障转移 + SHA-256 校验），以及 SAF 本地导入 `.zip` / `.so`。
- **安全隔离自检**：在一次性 `:gpuprobe` 独立子进程内加载驱动（自动兼容 `vk_icdGetInstanceProcAddr` 与 `HMI` hwvulkan HAL 两种入口），真实执行 `vkCreateInstance` / `vkEnumeratePhysicalDevices` / `vkCreateDevice`，超时或崩溃自动杀子进程、触发 SHA-256 熔断隔离并回退原厂驱动。
- **阅读器即时加速开关**：笔迹与荧光 GPU 硬件层（`LAYER_TYPE_HARDWARE`）、最高 144Hz 高刷新率跟手、相邻页预渲染缓存。
- 详细说明与许可证边界见 [docs/GPU_ACCEL_GUIDE.md](docs/GPU_ACCEL_GUIDE.md) 与 `THIRD_PARTY_NOTICES.md`。
