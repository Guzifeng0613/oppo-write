# 第三方开源项目致谢与许可证声明（Third-Party Notices）

本工程在设计与部分手写笔适配、几何算法、文本层命中逻辑上借鉴了以下开源项目的公开实现思路，并按各自许可证保留版权声明。PDF 批注导出与渲染管线为本项目基于 Android SDK 与 PDFBox-Android 的独立实现（未复制 GPLv3 项目的源代码文件，避免许可证污染）。

## 1. OTactNote（O触墨）与上游 Xnotes — MIT License
- OTactNote 仓库：https://github.com/CoderTylor/OTactNote
- Xnotes 上游仓库：https://github.com/shardulvs/xnotes-android
- 借鉴范围：OPPO 双击笔身官方广播与权限模型（`com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK`）、跨通道防重门控、停顿 dwell 成形参数、防误触笔优先级策略、PDF 字符框文本选择/命中合并思想。
- 版权：
  - Copyright (c) OTactNote contributors
  - Copyright (c) Shardul Vikram Singh (Xnotes)
- License: MIT License（允许自由使用、修改、分发，须保留版权与许可声明）。

## 2. PenPad（coloros-stylus-penpad） — MIT License
- 仓库：https://github.com/fellnessme/coloros-stylus-penpad
- 借鉴范围：基于触点物理宽度 `touchMajor`（约 9mm 阈值）的掌部误触识别、手掌撤回笔画思路。
- License: MIT License。

## 3. PdfBox-Android（Tom Roush） — Apache License 2.0
- 依赖坐标：`com.tom-roush:pdfbox-android:2.0.27.0`
- 用途：Android 17 以下系统无 `getTextContents()` 时的 PDF 文本字符框提取、演示论文 PDF 生成、导出标准 `/Highlight` 批注。
- License: Apache License, Version 2.0（含其依赖的字体 AFM 资源，遵循各自开源许可）。

## 4. 已调研但未引入源码的开源项目（避免 GPLv3 传染）
- MJ PDF Reader（https://gitlab.com/mudlej_android/mj_pdf_reader）：整体 GPLv3 许可证，本项目仅借鉴「高亮与笔记按 groupKey 分组」的产品交互概念，**未复制其 GPLv3 源代码**。

## 5. Mesa Turnip 开源 Adreno Vulkan 驱动（随包内置的二进制） — MIT License
- 上游项目：https://gitlab.freedesktop.org/mesa/mesa
- 构建发布仓库：https://github.com/The412Banner/Banners-Turnip
- 许可证：MIT License
- 使用方式：应用内 `app/src/main/assets/drivers/` 内置了 `A8xx`、`Banners-AIO`、`Standard` 三款社区预构建安装包（含 `A8xx` 专属适配 Adreno 840），并支持在线拉取最新版本或用户本地导入。驱动二进制版权归 Mesa 项目与对应构建者所有，包内 `meta.json` 保留其原始元数据。

## 6. Oronix 与 oronix-packages（驱动目录索引与技术原理参考） — 代码未复制声明
- 驱动索引目录：https://github.com/qrzbing/oronix-packages（`drivers.json`）
- 原始参考项目：https://github.com/qrzbing/oronix
- 参考内容：驱动商店清单 JSON 数据格式、Adreno 型号与 SoC 型号到驱动变体的映射规则思想，以及「预加载 libhardware 桩库 + dlopen 自定义驱动 + 通过 HMI HAL 或 ICD GIPA 获取 Vulkan 入口」的技术原理。
- 代码许可证说明：Oronix 主仓源代码采用 GPL-3.0-only / 商业双许可证。本项目**未复制、未修改、未链接 Oronix 的任何源代码文件**，本模块所有 Kotlin 与 C 代码（含 `gpuprobe_core.c`、`hwstub.c`、ELF 校验、SHA-256 校验与独立子进程隔离协调器）均为基于公开 Vulkan 规范、ELF 规范与 Android 平台 ABI 的独立实现，不会将本项目许可证传染为 GPL-3.0。
