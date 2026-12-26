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


## 7. 腾讯混元翻译模型 Hy-MT1.5-1.8B-1.25bit（本地推理权重） — Tencent HY Community License Agreement
- 上游项目：https://github.com/Tencent-Hunyuan/Hy-MT （权重仓库 https://modelscope.cn/models/AngelSlim/Hy-MT1.5-1.8B-1.25bit-GGUF）
- 模型权重版权与商标：Copyright © 2025 Tencent. All Rights Reserved.
- 许可证全文随包内置于 `app/src/main/assets/licenses/Tencent_HY_License.txt`。
- 依照协议第 3.a / 3.c / 3.d 条附带 Notice 原文：
  "Tencent HY is licensed under the Tencent HY Community License Agreement, Copyright © 2025 Tencent. All Rights Reserved. The trademark rights of “Tencent HY” are owned by Tencent or its affiliate."
- 使用方式：应用内本地离线推理调用该模型权重（模型权重由用户在设置中主动下载或选择本机已有文件加载）。

## 8. llama.cpp 推理引擎内核（libllama.so / libggml.so 等） — MIT License
- 上游项目：https://github.com/ggml-org/llama.cpp （预编译 STQ 内核二进制取自 AngelSlim 官方 Demo 附带的运行时）
- License: MIT License（Copyright (c) 2023-2024 The ggml authors）
- 随附 llama.cpp 自定义 C++ 桥接源码见 `native/hymt_bridge.cpp`。

## Zotero 笔记导入

使用 [jsoup](https://jsoup.org/) 1.21.2 在本地解析和过滤笔记 HTML。该依赖的 MIT 许可全文保留在 APK 的 `META-INF/jsoup/LICENSE`。导入器根据 [Zotero RDF 的字段约定](https://github.com/zotero/translators/blob/master/Zotero%20RDF.js) 独立实现，八种标注色见 [Zotero Reader 调色板](https://github.com/zotero/reader/blob/master/src/common/defines.js)。

## 选区英文识别

- [Google ML Kit Text Recognition v2](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) 使用随 APK 安装的拉丁文字识别组件 `com.google.mlkit:text-recognition:16.0.1`，用于本机复核。
- [Google AI Edge LiteRT](https://github.com/google-ai-edge/LiteRT) 使用 `com.google.ai.edge.litert:litert:1.4.1` 运行本项目的英文识别网络。
- `inkindex_latin.tflite` 使用本地合成字形训练，源代码与生成步骤见 [tools/ocr](tools/ocr/README.md)。应用不打包训练时使用的系统字体。

## Lucide / Feather

[Lucide Static 0.468.0](https://lucide.dev/) 图标已转换为 Android VectorDrawable，并调整描边。

ISC License

Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part of Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2022.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
