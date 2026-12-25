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
