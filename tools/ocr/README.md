# InkIndex 英文选区识别器

本目录可重训 APK 中的 `assets/ocr/inkindex_latin.tflite`。使用合成的随机拉丁字母、数字和标点组合训练，输入为单词的紧致灰度图。训练集不读取 PDF、设备截图、用户词库或网络资料。仓库不分发字体文件和训练检查点。使用者应当具备本机字体的使用许可。

## 重建模型

本次训练使用 Windows、Python 3.14、PyTorch 2.12.1 CPU、Pillow 11.3.0、NumPy 2.4.4、tflite 2.18.0 和 flatbuffers 26.12.11。前两个命令在项目根目录下为 27 个本机字体文件准备 29 行路径，常用字体按频次重复。其他系统可自行提供 UTF-8 文本，每行一个可读的字体文件路径。

```powershell
New-Item -ItemType Directory -Force build/ocr | Out-Null
Get-Content tools/ocr/fonts-windows.txt | ForEach-Object { Join-Path "$env:WINDIR\Fonts" $_ } | Where-Object { Test-Path -LiteralPath $_ } | Set-Content build/ocr/fonts.txt -Encoding utf8
python tools/ocr/train_ocr.py --fonts build/ocr/fonts.txt --out build/ocr/base.pt --steps 12000 --threads 4
python tools/ocr/train_ocr.py --fonts build/ocr/fonts.txt --out build/ocr/refined.pt --resume build/ocr/base.pt --steps 6000 --threads 4
python tools/ocr/export_ocr.py build/ocr/refined.pt app/src/main/assets/ocr/inkindex_latin.tflite
```

固定随机种子为 71。字体版本、并行库和浮点运算可能影响训练结果。第二阶段增加短单词、近似字形和 fi、fl 连字。训练使用宽 161 的图像，推理使用同一组全卷积权重，将序列宽度扩为 257 以容纳较长的论文术语。导出脚本合并批归一化层，输出 8 个标准 Conv2D 算子，输入为 `[1,1,257,20]`，输出为 `[1,1,129,81]`。像素值在 0 到 1 之间，背景为 0。标签 0 是 CTC 空白符，其他标签见训练脚本的 ALPHABET。改变输入、输出或字符集时应同步修改 Android 端 WordRecognizer。

## 适用范围与复核

优先处理浅底深字或深底浅字的水平英文印刷体，每次最多 42 万像素和 24 个单词。程序按行估算词间距，利用字形高度校正首字母大小写，并用不同像素采样位置复核较长的单词和含数字的标识符。对模糊、旋转、混排或超出限制的内容，使用随 APK 安装的 ML Kit 拉丁文字识别器重新读取同一选区。手写笔用于框选和点选，模型没有训练手写体。易混淆字符、数字间距、断字、上下标和公式仍需检查原文。

`EnglishOcrInstrumentedTest` 覆盖位图、JPEG 压缩样本、渲染论文、长段落与词框坐标。测试分别记录归一化词级编辑距离、包含标点与大小写的整句匹配数、快速识别比例和实际耗时。运行方法及测试边界见 [扫译验证说明](../../docs/GLOBAL_SCAN.md)。
