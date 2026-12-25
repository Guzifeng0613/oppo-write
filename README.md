# 墨迹论文 InkIndex（oppo-write）

面向 **OPPO Pad 5 Pro + Pencil 3 Pro（Android 17）** 的 Zotero 式原生论文手写批注阅读器 APK。

## 功能
- Pencil 防误触（掌宽识别、笔尖悬停冷却、落笔撤回）、双击笔身切圆珠笔/橡皮（**无震动反馈**）
- 等宽圆珠笔（无压感）+ 黑/红/蓝三色快选 + 停顿画直线/曲线自动成形
- PDF 快速渲染（系统原生 PdfRenderer）+ 文字层提取（Android 17 原生 `getTextContents` / API 34 PDFBox 字符框兜底）
- 荧光划词：划过淡灰预览 → 松手黄色高亮 + 弹选色条；无笔记只显荧光，写入笔记后高亮旁显示小笔图标
- 点击高亮弹出小浮窗批注（文本 / 富文本 / Markdown / 图片 / 手写五种格式独立存储），一键翻译原文
- 侧边索引列表与 PDF 高亮双向回溯（内容 SHA-256 绑定 + 三重文本锚点 + 页码坐标），支持写回标准 PDF 批注导出
- 本地离线学术词典 / OpenAI 兼容 API 大模型双通道翻译（带本地缓存）

## 构建
- JDK 17，Android SDK platform 37，Gradle 8.14 + AGP 8.13.2
- `./gradlew :app:assembleDebug`（或本地 Gradle 8.14 执行 `:app:assembleDebug`）
