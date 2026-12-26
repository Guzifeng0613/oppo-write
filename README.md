# 墨迹论文 InkIndex（oppo-write）

面向 **OPPO Pad 5 Pro + Pencil 3 Pro（目标 Android 17 / API 37）** 的 Zotero 式原生 Android 论文手写批注阅读器。

- 包名：`com.guzifeng.oppowrite`　应用名：**墨迹论文 InkIndex**
- 语言与架构：Kotlin（原生 View 绘制体系，无重型跨平台框架），`minSdk 29` / `compileSdk 37` / `targetSdk 37`
- 远端仓库：`https://github.com/Guzifeng0613/oppo-write.git`（SSH：`git@github.com:Guzifeng0613/oppo-write.git`）

## 从文库开始

[操作与截图](docs/READER_UI.md) · [导入 Zotero RDF](docs/ZOTERO.md) · [八色阅读示例包](docs/examples/Zotero-Reading-Example.zip) · [手写笔框选扫译](docs/GLOBAL_SCAN.md)

第一次使用可点「演示论文」。已有 Zotero 文库时，在电脑上导出 Zotero RDF，勾选「导出笔记」「导出文件」并在 PDF 中包含所需批注。在平板文库中点「导入 Zotero」，选整个导出目录或包含 RDF 和 `files` 的 ZIP。单独选择 RDF 也能导入题录、目录和富文本笔记，稍后可以补齐附件。

![导入后的文献库、分级目录和条目信息](docs/ui/zotero-library.png)

| 任务 | 操作 |
| --- | --- |
| 整理文献 | 选择左侧目录或标签，搜索题录、批注和已建立索引的正文。点条目信息可改题录、复制引用、设置多个所属目录和关联文献。删除后可从回收站恢复。 |
| 备份全部内容 | 在「备份与还原」点「导出全部内容」，选择 ZIP 的保存位置。还原会替换整库并自动保存还原前快照。每日快照保留七天。 |
| 导出单篇 PDF | 在「文库设置 → 导出单篇论文」选文章，通过系统分享或打开带批注的完整 PDF。图片和笔记画布的可编辑数据请用整库 ZIP 保存。 |
| 阅读与手写 | 横屏宽窗口提供左右侧栏，窄窗口用抽屉。双击缩放百分比适应宽度。页面和笔记都能手写、擦除、撤销、重做。停笔成形和手指书写可在阅读设置中调整。 |
| 标记与摘录 | 划过文字后选择八种 Zotero 标注色之一，点已有高亮写笔记。支持跨行、双栏、跨页。竖直向下划可直接标灰。 |
| 翻译 | 临时选区点「翻译」即可查词。默认使用混元 Hy-MT1.5，需另行导入或下载本地模型。千问 MT 在线引擎需要自己的百炼密钥。可在「本篇翻译参考」指定标题、摘要、关键词和术语。 |
| 扫描件 | 在「文库设置 → 全局悬浮扫译」授权后点「译」。无障碍无法读取文字时可用笔拖出矩形，点选或连划识别出的英文词块。截图识别需要 Android 11 或更高版本。 |

![正文、荧光和手写同步预览](docs/ui/annotated-previews.png)

文库保存在本机，无需文献服务器。使用千问 MT 时，选中文字与已启用的参考内容会随请求发送至百炼，可能产生费用。备份 ZIP 未加密，请保存在可信位置。应用不会把模型、API 密钥和翻译缓存打进备份。

## 分支与代码

`last-main` 已合并 `fix/uimain-hotfix-1` 的全局扫译。实现说明见 [工程架构](ARCHITECTURE.md)。

| 功能 | 核心代码 |
| --- | --- |
| 文献、目录、回收站 | `data/ReaderRepository.kt`、`data/LibraryCatalog.kt`、`data/LibraryStorage.kt`、`data/LibraryTrash.kt` |
| Zotero 导入和富文本 | `zotero/`、`ui/ZoteroTransfers.kt`、`ui/LibraryNotes.kt`、`ui/popup/NoteEditor.kt` |
| 备份和快照 | `data/LibraryArchive.kt`、`data/ArchiveRecords.kt`、`data/LibrarySnapshots.kt` |
| PDF、目录与标注 | `pdf/`、`data/ReaderIndex.kt`、`ui/PdfPageView.kt`、`ui/ReaderPageLayout.kt` |
| 文献库和阅读窗口 | `ui/LibraryShelf.kt`、`ui/ReaderWorkspace.kt`、`ui/ReaderNavigation.kt`、`ui/ReaderInspector.kt` |
| 手写与硬件 | `stylus/`、`ink/`、`gpu/` |
| 翻译、参考和扫译 | `translate/`、`ui/PaperReferenceEditor.kt`、`scan/`、`tools/ocr/` |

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
run_reader_tests --tests '*ReaderStorageTest*' --tests '*LibraryDataTest*' --tests '*LibraryArchiveTest*' --tests '*ZoteroImportTest*'
run_reader_tests --tests '*ReaderFlowTest.libraryMetadata*' --tests '*ReaderFlowTest.backupPicker*'
run_reader_tests --tests '*ReaderFlowTest.zoteroZip*' --tests '*ReaderFlowTest.downwardStroke*'
run_reader_tests --tests '*ReaderFlowTest.bothPreviews*' --tests '*ReaderFlowTest.cachedBookmarks*'
run_reader_tests --tests '*ReaderFlowTest.compactWindow*'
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

设备测试会导入样本文献，请使用独立测试设备和横屏宽窗口，连接后运行 `gradle :app:connectedDebugAndroidTest`。全局框选需要另行授权并显式开启测试，见 [验证步骤和 OCR 数据](docs/GLOBAL_SCAN.md#复测)。实体笔、混元实际推理、百炼联网请求与 Vulkan 驱动需在兼容设备上验证。

## 开源许可与致谢
本项目代码以 MIT License 开源。手写笔适配、防误触与 PDF 批注思路参考了多个优秀开源项目（OTactNote / Xnotes、PenPad 等，MIT 许可证）。详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 硬件加速与驱动中心（v1.1.0 新增）
- 从 **「文库设置 → 硬件加速与驱动」** 进入驱动管理页（`com.guzifeng.oppowrite.gpu.GpuAccelActivity`）。
- **内置离线包一键安装**：已内置 `A8xx`（适配 OPPO Pad 5 Pro 的 Adreno 840）、`Banners-AIO`、`Standard` 三个官方构建包，无需联网点一下即可安装，强制官方 SHA-256 与 ELF 16KB 页对齐校验。
- **在线商店与本地导入**：支持拉取最新/历史 Turnip 构建目录（多镜像故障转移 + SHA-256 校验），以及 SAF 本地导入 `.zip` / `.so`。
- **安全隔离自检**：在一次性 `:gpuprobe` 独立子进程内加载驱动（自动兼容 `vk_icdGetInstanceProcAddr` 与 `HMI` hwvulkan HAL 两种入口），真实执行 `vkCreateInstance` / `vkEnumeratePhysicalDevices` / `vkCreateDevice`，超时或崩溃自动杀子进程、触发 SHA-256 熔断隔离并回退原厂驱动。
- **阅读器即时加速开关**：笔迹与荧光 GPU 硬件层（`LAYER_TYPE_HARDWARE`）、最高 144Hz 高刷新率跟手、相邻页预渲染缓存。
- 详细说明与许可证边界见 [docs/GPU_ACCEL_GUIDE.md](docs/GPU_ACCEL_GUIDE.md) 与 `THIRD_PARTY_NOTICES.md`。
