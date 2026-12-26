package com.guzifeng.oppowrite.pdf

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.io.File

/**
 * 内置演示论文生成器：使用 PdfBox 生成 4 页真实可提取文字层（非图片）的英文学术论文 PDF。
 * 主题：Transformer 与自注意力机制综述，方便直接测试荧光划词、本地学术词典翻译和 API 翻译。
 */
object DemoPdfGenerator {

    fun generate(context: Context, outFile: File): File {
        if (!PDFBoxResourceLoader.isReady()) {
            try { PDFBoxResourceLoader.init(context.applicationContext) } catch (_: Throwable) {}
        }
        return generateToFile(outFile)
    }

    fun generateToFile(outFile: File): File {
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()

        val pageW = PDRectangle.A4.width
        val pageH = PDRectangle.A4.height
        val margin = 56f
        val contentWidth = pageW - margin * 2

        val regular = PDType1Font.HELVETICA
        val bold = PDType1Font.HELVETICA_BOLD
        val italic = PDType1Font.HELVETICA_OBLIQUE

        PDDocument().use { doc ->
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            fun bookmark(name: String, target: PDPage, y: Float) {
                outline.addLast(PDOutlineItem().apply {
                    title = name
                    destination = PDPageXYZDestination().apply {
                        page = target
                        top = y.toInt()
                    }
                })
            }
            // 页面 1
            run {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val cs = PDPageContentStream(doc, page)
                cs.use { stream ->
                    var y = pageH - 58f
                    // 顶部会议/期刊细栏装饰线
                    stream.setStrokingColor(79f / 255f, 70f / 255f, 229f / 255f)
                    stream.setLineWidth(2f)
                    stream.moveTo(margin, y + 14f)
                    stream.lineTo(pageW - margin, y + 14f)
                    stream.stroke()

                    // 论文标题（16pt 加粗，自动换行居中感左对齐）
                    y -= 12f
                    y = drawWrapped(stream, "Attention Is All You Need: Efficient Transformer Architectures for Long Sequence Transduction", bold, 16f, margin, y, contentWidth, 21f)
                    y -= 8f
                    y = drawTextLine(stream, "A Survey of Self-Attention Mechanisms, Parallel Training and Inference Optimization", italic, 11f, margin, y) - 20f

                    y = drawTextLine(stream, "Wei Zhang, Guzifeng Research Group, Future Talent OPC Community", regular, 10.5f, margin, y) - 8f
                    y = drawTextLine(stream, "Department of Artificial Intelligence, Paper Reading & Annotation Lab", regular, 10.5f, margin, y) - 26f

                    bookmark("Abstract", page, pageH)
                    y = drawTextLine(stream, "Abstract", bold, 12f, margin, y) - 15f
                    val abstract = "The dominant sequence transduction models are based on complex recurrent or convolutional neural networks that include an encoder and a decoder. In this paper, we propose a simple network architecture based solely on the attention mechanism, dispensing with recurrence and convolutions entirely. Experiments on two machine translation tasks show that these models are superior in translation quality, while being more parallelizable and requiring significantly less time to train. Our model achieves state-of-the-art results on benchmark datasets and demonstrates higher computational efficiency during both training and inference."
                    y = drawWrapped(stream, abstract, regular, 10.5f, margin, y, contentWidth, 15f) - 18f

                    bookmark("1. Introduction", page, y + 18f)
                    y = drawSectionTitle(stream, "1. Introduction", bold, y)
                    val intro1 = "Recurrent neural networks, long short-term memory networks and gated recurrent neural networks have been firmly established as state-of-the-art approaches in sequence modeling and transduction problems such as language modeling and machine translation. However, the sequential nature of recurrent computation inherently precludes parallelization within training examples, which becomes critical at longer sequence lengths."
                    y = drawWrapped(stream, intro1, regular, 11f, margin, y, contentWidth, 16f) - 10f

                    val intro2 = "Attention mechanisms allow modeling of dependencies without regard to their distance in the input or output sequences. In this work, we present the Transformer, a model architecture eschewing recurrence and instead relying entirely on an attention mechanism to draw global dependencies between input and output. The Transformer allows for significantly more parallel processing and can be trained in a fraction of the GPU hours required by traditional models."
                    y = drawWrapped(stream, intro2, regular, 11f, margin, y, contentWidth, 16f) - 8f

                    drawFooter(stream, regular, pageW, 1)
                }
            }

            // 页面 2
            run {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val cs = PDPageContentStream(doc, page)
                cs.use { stream ->
                    var y = pageH - 56f
                    bookmark("2. Related Work", page, y + 18f)
                    y = drawSectionTitle(stream, "2. Related Work", bold, y)
                    val rw1 = "Self-attention, sometimes called intra-attention, is an attention mechanism relating different positions of a single sequence in order to compute a representation of the sequence. Self-attention has been used successfully in a variety of tasks including reading comprehension, abstractive summarization, textual entailment and learning task-independent sentence representations."
                    y = drawWrapped(stream, rw1, regular, 11f, margin, y, contentWidth, 16f) - 10f
                    val rw2 = "End-to-end memory networks are based on a recurrent attention mechanism instead of sequence-aligned recurrence and have been shown to perform well on simple-language question answering and language modeling tasks. To the best of our knowledge, however, the Transformer is the first transduction model relying entirely on self-attention to compute representations of its input and output without using sequence-aligned RNNs or convolution."
                    y = drawWrapped(stream, rw2, regular, 11f, margin, y, contentWidth, 16f) - 18f

                    bookmark("3. Model Architecture", page, y + 18f)
                    y = drawSectionTitle(stream, "3. Model Architecture", bold, y)
                    val arch1 = "Most competitive neural sequence transduction models have an encoder-decoder structure. Here, the encoder maps an input sequence of symbol representations (x1, ..., xn) to a sequence of continuous representations z = (z1, ..., zn). Given z, the decoder then generates an output sequence (y1, ..., ym) of symbols one element at a time. At each step the model is auto-regressive, consuming the previously generated symbols as additional input when generating the next."
                    y = drawWrapped(stream, arch1, regular, 11f, margin, y, contentWidth, 16f) - 12f

                    bookmark("3.1 Self-Attention and Scaled Dot-Product Attention", page, y + 18f)
                    y = drawSectionTitle(stream, "3.1 Self-Attention and Scaled Dot-Product Attention", bold, y, fontSize = 11.5f)
                    val sa = "An attention function can be described as mapping a query and a set of key-value pairs to an output, where the query, keys, values, and output are all vectors. We compute the dot products of the query with all keys, divide each by the square root of the dimension of the keys, and apply a softmax function to obtain the weights on the values. Scaled dot-product attention is fast and requires only matrix multiplication with optimized BLAS libraries."
                    y = drawWrapped(stream, sa, regular, 11f, margin, y, contentWidth, 16f) - 12f

                    bookmark("3.2 Multi-Head Attention", page, y + 18f)
                    y = drawSectionTitle(stream, "3.2 Multi-Head Attention", bold, y, fontSize = 11.5f)
                    val mha = "Multi-head attention allows the model to jointly attend to information from different representation subspaces at different positions. With a single attention head, averaging inhibits this ability. We linearly project the queries, keys and values h times with different, learned linear projections to dimensions dk, dk and dv, respectively. Positional encoding using sine and cosine functions of different frequencies is added to the input embeddings at the bottoms of the encoder and decoder stacks."
                    drawWrapped(stream, mha, regular, 11f, margin, y, contentWidth, 16f)

                    drawFooter(stream, regular, pageW, 2)
                }
            }

            // 页面 3
            run {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val cs = PDPageContentStream(doc, page)
                cs.use { stream ->
                    var y = pageH - 56f
                    bookmark("4. Experiments and Results", page, y + 18f)
                    y = drawSectionTitle(stream, "4. Experiments and Results", bold, y)
                    val exp1 = "On the WMT 2014 English-to-German translation task, the big transformer model outperforms the best previously reported models, including ensembles, by more than 2.0 BLEU, establishing a new state-of-the-art BLEU score of 28.4. Training took 3.5 days on eight P100 GPUs. Even our base model surpasses all previously published models and ensembles, at a fraction of the training cost of any of the competitive models."
                    y = drawWrapped(stream, exp1, regular, 11f, margin, y, contentWidth, 16f) - 14f

                    // 画一个简洁规范的实验对比表格
                    y = drawTextLine(stream, "Table 1: Translation quality and training cost comparison on benchmark datasets", italic, 9.5f, margin, y) - 12f
                    val tableX = margin
                    val colW = floatArrayOf(168f, 95f, 95f, 125f)
                    val tableW = colW.sum()
                    val headers = arrayOf("Model Architecture", "BLEU Score", "Training Hours", "Parameters (M)")
                    val rows = arrayOf(
                        arrayOf("ByteNet (RNN)", "23.75", "45.0", "92.4"),
                        arrayOf("ConvS2S (CNN)", "25.16", "32.5", "84.1"),
                        arrayOf("GNMT + RL (RNN)", "24.60", "76.0", "380.0"),
                        arrayOf("Transformer (base)", "27.30", "12.0", "65.0"),
                        arrayOf("Transformer (big)", "28.40", "84.0 (8 GPUs)", "213.0")
                    )
                    val rowH = 22f
                    stream.setNonStrokingColor(0.94f, 0.95f, 1f)
                    stream.fillRect(tableX, y - rowH + 6f, tableW, rowH)
                    stream.setNonStrokingColor(0f, 0f, 0f)

                    var cx = tableX
                    for (i in headers.indices) {
                        y = drawTextInCell(stream, headers[i], bold, 9.5f, cx + 6f, y)
                        cx += colW[i]
                    }
                    // 表头横线
                    y -= 3f
                    stream.setStrokingColor(0.6f, 0.62f, 0.7f)
                    stream.setLineWidth(0.8f)
                    stream.moveTo(tableX, y + 14f)
                    stream.lineTo(tableX + tableW, y + 14f)
                    stream.stroke()

                    for (row in rows) {
                        y -= rowH - 4f
                        cx = tableX
                        for (i in row.indices) {
                            drawTextAt(stream, row[i], if (row[0].startsWith("Transformer")) bold else regular, 9.5f, cx + 6f, y)
                            cx += colW[i]
                        }
                        stream.setLineWidth(0.3f)
                        stream.moveTo(tableX, y - 6f)
                        stream.lineTo(tableX + tableW, y - 6f)
                        stream.stroke()
                    }

                    y -= 38f
                    val analysis = "The results indicate that self-attention layers are faster than recurrent layers whenever the sequence length is smaller than the representation dimensionality, which is most often the case with state-of-the-art machine translation models. Furthermore, the learned attention weights provide meaningful insights into syntactic and semantic dependency structures within sentences."
                    y = drawWrapped(stream, analysis, regular, 11f, margin, y, contentWidth, 16f) - 18f

                    bookmark("5. Ablation Study and Regularization", page, y + 18f)
                    y = drawSectionTitle(stream, "5. Ablation Study and Regularization", bold, y)
                    val reg = "We applied dropout to the output of each sub-layer before it is added to the sub-layer input and normalized. We also applied dropout to the attention weights. During training, our base model employs label smoothing of value 0.1, which hurts perplexity as the model learns to be more unsure, but improves accuracy and BLEU score. Optimization uses the Adam optimizer with a custom learning rate schedule combining linear warmup and inverse square root decay."
                    drawWrapped(stream, reg, regular, 11f, margin, y, contentWidth, 16f)

                    drawFooter(stream, regular, pageW, 3)
                }
            }

            // 页面 4
            run {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val cs = PDPageContentStream(doc, page)
                cs.use { stream ->
                    var y = pageH - 56f
                    bookmark("6. Conclusion and Future Directions", page, y + 18f)
                    y = drawSectionTitle(stream, "6. Conclusion and Future Directions", bold, y)
                    val con1 = "In this work, we presented the Transformer, the first sequence transduction model based entirely on attention, replacing the recurrent layers most commonly used in encoder-decoder architectures with multi-headed self-attention. For translation tasks, the Transformer can be trained significantly faster than architectures based on recurrent or convolutional layers."
                    y = drawWrapped(stream, con1, regular, 11f, margin, y, contentWidth, 16f) - 10f
                    val con2 = "We are excited about the future of attention-based models and plan to apply them to other tasks. We plan to investigate local, restricted attention mechanisms to handle large inputs and outputs such as images, audio and video. Making generation less sequential is another research goal of ours. Large language models built upon stacked attention layers have since demonstrated remarkable generalization across diverse benchmarks."
                    y = drawWrapped(stream, con2, regular, 11f, margin, y, contentWidth, 16f) - 22f

                    bookmark("References", page, y + 18f)
                    y = drawSectionTitle(stream, "References", bold, y)
                    val refs = listOf(
                        "[1] Vaswani, A., Shazeer, N., Parmar, N., et al. Attention is all you need. In Advances in Neural Information Processing Systems (NeurIPS), pp. 5998-6008, 2017.",
                        "[2] Bahdanau, D., Cho, K., and Bengio, Y. Neural machine translation by jointly learning to align and translate. In International Conference on Learning Representations (ICLR), 2015.",
                        "[3] Devlin, J., Chang, M.-W., Lee, K., and Toutanova, K. BERT: Pre-training of deep bidirectional transformers for language understanding. In NAACL-HLT, pp. 4171-4186, 2019.",
                        "[4] Brown, T. B., Mann, B., Ryder, N., et al. Language models are few-shot learners. In Advances in Neural Information Processing Systems (NeurIPS), pp. 1877-1901, 2020.",
                        "[5] Dosovitskiy, A., Beyer, L., Kolesnikov, A., et al. An image is worth 16x16 words: Transformers for image recognition at scale. In ICLR, 2021."
                    )
                    for (r in refs) {
                        y = drawWrapped(stream, r, regular, 9.5f, margin, y, contentWidth, 14f) - 6f
                    }

                    drawFooter(stream, regular, pageW, 4)
                }
            }

            doc.documentInformation.title = "Attention Is All You Need: Efficient Transformer Architectures"
            doc.documentInformation.author = "InkIndex Demo Paper"
            doc.save(outFile)
        }
        return outFile
    }

    private fun drawTextAt(stream: PDPageContentStream, text: String, font: PDType1Font, size: Float, x: Float, baselineY: Float) {
        stream.beginText()
        stream.setFont(font, size)
        stream.newLineAtOffset(x, baselineY)
        stream.showText(text)
        stream.endText()
    }

    private fun drawTextLine(stream: PDPageContentStream, text: String, font: PDType1Font, size: Float, x: Float, topY: Float): Float {
        val baseline = topY - size
        drawTextAt(stream, text, font, size, x, baseline)
        return baseline
    }

    private fun drawTextInCell(stream: PDPageContentStream, text: String, font: PDType1Font, size: Float, x: Float, topY: Float): Float {
        drawTextAt(stream, text, font, size, x, topY - size - 1f)
        return topY - 20f
    }

    private fun drawSectionTitle(stream: PDPageContentStream, text: String, font: PDType1Font, topY: Float, fontSize: Float = 12.5f): Float {
        val baseline = topY - fontSize
        drawTextAt(stream, text, font, fontSize, marginOf(stream), baseline)
        return baseline - 15f
    }

    private fun marginOf(stream: PDPageContentStream): Float = 56f

    private fun drawWrapped(
        stream: PDPageContentStream,
        text: String,
        font: PDType1Font,
        fontSize: Float,
        left: Float,
        topY: Float,
        maxWidth: Float,
        leading: Float
    ): Float {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return topY
        val lines = ArrayList<String>()
        val sb = StringBuilder()
        for (w in words) {
            val candidate = if (sb.isEmpty()) w else "$sb $w"
            val widthPt = font.getStringWidth(candidate) / 1000f * fontSize
            if (widthPt <= maxWidth) {
                sb.clear()
                sb.append(candidate)
            } else {
                if (sb.isNotEmpty()) lines.add(sb.toString())
                // 极端长单词硬切保护
                if (font.getStringWidth(w) / 1000f * fontSize > maxWidth) {
                    val chunk = StringBuilder()
                    for (c in w) {
                        val test = "$chunk$c"
                        if (font.getStringWidth(test) / 1000f * fontSize > maxWidth && chunk.isNotEmpty()) {
                            lines.add(chunk.toString())
                            chunk.clear()
                        }
                        chunk.append(c)
                    }
                    sb.clear().append(chunk)
                } else {
                    sb.clear().append(w)
                }
            }
        }
        if (sb.isNotEmpty()) lines.add(sb.toString())

        var baseline = topY - fontSize
        for (line in lines) {
            drawTextAt(stream, line, font, fontSize, left, baseline)
            baseline -= leading
        }
        return baseline
    }

    private fun drawFooter(stream: PDPageContentStream, font: PDType1Font, pageW: Float, pageNum: Int) {
        val label = "InkIndex Sample Paper  ·  Page $pageNum of 4"
        val w = font.getStringWidth(label) / 1000f * 9f
        drawTextAt(stream, label, font, 9f, (pageW - w) / 2f, 32f)
    }
}
