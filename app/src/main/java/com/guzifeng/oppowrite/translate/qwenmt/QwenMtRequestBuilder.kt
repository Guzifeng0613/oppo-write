package com.guzifeng.oppowrite.translate.qwenmt

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 构造阿里云 Qwen-MT（机器翻译专用模型）OpenAI 兼容请求体，以及术语/上下文/领域纯算法。
 *
 * 官方硬约束：
 * 1. messages 必须且只能有 1 条 role="user" 的消息，严禁 system 角色、严禁多轮历史；
 * 2. 术语 terms、翻译记忆 tm_list、领域 domains 全部放在顶层 translation_options 对象内；
 * 3. domains 仅支持英文描述。
 */
object QwenMtRequestBuilder {

    /** 内置学术常用短语对照（仅注入当前文本中真实命中的短语，避免短词误伤） */
    val BUILTIN_TERMS: List<Pair<String, String>> = listOf(
        "self-attention mechanism" to "自注意力机制",
        "self-attention" to "自注意力",
        "multi-head attention" to "多头注意力",
        "attention mechanism" to "注意力机制",
        "transformer architecture" to "Transformer 架构",
        "transformer model" to "Transformer 模型",
        "positional encoding" to "位置编码",
        "feed-forward network" to "前馈神经网络",
        "feed-forward neural network" to "前馈神经网络",
        "large language model" to "大语言模型",
        "large language models" to "大语言模型",
        "pre-trained language model" to "预训练语言模型",
        "pre-trained model" to "预训练模型",
        "fine-tuning" to "微调",
        "in-context learning" to "上下文学习",
        "chain-of-thought" to "思维链",
        "retrieval-augmented generation" to "检索增强生成",
        "knowledge distillation" to "知识蒸馏",
        "reinforcement learning" to "强化学习",
        "supervised learning" to "监督学习",
        "unsupervised learning" to "无监督学习",
        "semi-supervised learning" to "半监督学习",
        "contrastive learning" to "对比学习",
        "machine learning" to "机器学习",
        "deep learning" to "深度学习",
        "neural network" to "神经网络",
        "convolutional neural network" to "卷积神经网络",
        "recurrent neural network" to "循环神经网络",
        "gradient descent" to "梯度下降",
        "stochastic gradient descent" to "随机梯度下降",
        "backpropagation" to "反向传播",
        "latent space" to "潜在空间",
        "latent variable" to "潜变量",
        "representation learning" to "表征学习",
        "feature extraction" to "特征提取",
        "dimensionality reduction" to "降维",
        "principal component analysis" to "主成分分析",
        "maximum likelihood" to "最大似然",
        "cross-entropy" to "交叉熵",
        "Monte Carlo" to "蒙特卡洛",
        "Gaussian distribution" to "高斯分布",
        "normal distribution" to "正态分布",
        "Fourier transform" to "傅里叶变换",
        "Turing machine" to "图灵机",
        "time complexity" to "时间复杂度",
        "space complexity" to "空间复杂度"
    )

    fun detectSourceLang(text: String): String {
        val letters = text.count { it in 'A'..'Z' || it in 'a'..'z' }
        val cjk = text.count { it in '\u4e00'..'\u9fff' }
        // 论文英文为主时明确指定 English（官方建议比 auto 更准），纯中文源句走 auto
        return if (letters >= 12 && letters > cjk * 2) "English" else "auto"
    }

    private fun termMatches(text: String, term: String): Boolean {
        val t = term.trim()
        if (t.isEmpty()) return false
        return if (t.any { it.code > 127 }) {
            text.contains(t, ignoreCase = true)
        } else {
            val pattern = "(?<![A-Za-z0-9])" + Regex.escape(t) + "(?![A-Za-z0-9])"
            Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
        }
    }

    /** 只挑当前待译文本里命中的词条：用户自定义优先，其次长短语优先，最多 maxCount 条 */
    fun selectTerms(
        text: String,
        customTerms: List<Pair<String, String>>,
        builtinTerms: List<Pair<String, String>> = BUILTIN_TERMS,
        maxCount: Int = 12
    ): List<Pair<String, String>> {
        val result = LinkedHashMap<String, Pair<String, String>>() // key = lowercase source
        val sortedCustom = customTerms
            .filter { it.first.isNotBlank() && it.second.isNotBlank() }
            .sortedByDescending { it.first.length }
        for (t in sortedCustom) {
            if (result.size >= maxCount) break
            if (termMatches(text, t.first)) result[t.first.trim().lowercase(Locale.ROOT)] = Pair(t.first.trim(), t.second.trim())
        }
        val sortedBuiltin = builtinTerms
            .filter { it.first.isNotBlank() && it.second.isNotBlank() }
            .sortedByDescending { it.first.length }
        for (t in sortedBuiltin) {
            if (result.size >= maxCount) break
            val k = t.first.trim().lowercase(Locale.ROOT)
            if (k !in result && termMatches(text, t.first)) {
                result[k] = Pair(t.first.trim(), t.second.trim())
            }
        }
        return result.values.toList()
    }

    /** 从最近译过的句对中挑出与当前句最相关的上下文句对（排除当前句本身与超长句） */
    fun selectTmList(
        text: String,
        recentPairs: List<Pair<String, String>>,
        maxCount: Int = 3
    ): List<Pair<String, String>> {
        val currentNorm = text.trim().replace(Regex("\\s+"), " ")
        if (currentNorm.isBlank()) return emptyList()
        val currentTokens = englishContentWords(currentNorm)
        val candidates = recentPairs.mapIndexedNotNull { idx, (src, dst) ->
            val s = src.trim()
            val d = dst.trim()
            if (!isMeaningfulTmPair(s, d)) return@mapIndexedNotNull null
            val normS = s.replace(Regex("\\s+"), " ")
            if (normS == currentNorm) return@mapIndexedNotNull null
            val overlap = englishContentWords(s).count { it in currentTokens }
            Triple(idx, overlap, Pair(s, d))
        }
        // 共享实词多的优先；重叠相同时，列表更靠前（更新近）的优先
        return candidates.sortedWith(compareByDescending<Triple<Int, Int, Pair<String, String>>> { it.second }.thenBy { it.first })
            .take(maxCount)
            .map { it.third }
    }

    private fun englishContentWords(s: String): Set<String> =
        Regex("[A-Za-z]{4,}").findAll(s).map { it.value.lowercase(Locale.ROOT) }.toSet()

    /** 生成纯英文 domains 描述：学科领域 + 论文标题 + 学术风格 + 邻近原文上下文片段 */
    fun buildDomainPrompt(docTitle: String, text: String, nearbyText: String, includeContext: Boolean, abstractSnippet: String = "", includePaperAbstract: Boolean = true): String {
        val combined = "$docTitle $text".lowercase(Locale.ROOT)
        val field = when {
            listOf("neural", "transformer", "learning", "llm", "language model", "attention", "algorithm", "training").any { it in combined } ->
                "computer science and machine learning"
            listOf("theorem", "lemma", "proof", "manifold", "topology", "algebra", "integral").any { it in combined } ->
                "pure and applied mathematics"
            listOf("quantum", "photon", "relativity", "particle", "superconductor", "hamiltonian").any { it in combined } ->
                "physics"
            listOf("protein", "cell", "gene", "clinical", "patient", "neuro", "tumor").any { it in combined } ->
                "biology and medicine"
            listOf("market", "economic", "finance", "equilibrium", "inflation", "welfare").any { it in combined } ->
                "economics"
            else -> "science and engineering"
        }
        val sb = StringBuilder("The sentence is from an academic paper in $field. Use precise and consistent academic terminology, preserve technical notation, and write formal fluent Chinese.")
        val cleanTitle = docTitle.filter { it.code in 32..126 }.trim().take(110)
        if (cleanTitle.isNotBlank()) {
            sb.append(" Paper topic title: \"").append(cleanTitle).append("\".")
        }
        if (includeContext) {
            val snippet = nearbyText.filter { it.code in 32..126 }
                .replace(Regex("\\s+"), " ").trim().take(200)
            if (snippet.isNotBlank()) {
                sb.append(" Surrounding passage context: \"").append(snippet).append("\".")
            }
        }
        if (includePaperAbstract && abstractSnippet.isNotBlank()) {
            val cleanAbs = abstractSnippet.filter { it.code in 32..126 }.replace(Regex("\\s+"), " ").trim().take(360)
            if (cleanAbs.isNotEmpty()) sb.append(" Paper abstract background: \"").append(cleanAbs).append("\".")
        }
        val maxLen = if (includePaperAbstract && abstractSnippet.isNotBlank()) 1360 else 720
        return sb.toString().take(maxLen)
    }

    fun isStreamingModel(model: String): Boolean =
        model.startsWith("qwen-mt-flash") || model.startsWith("qwen-mt-lite")

    fun buildRequestJson(
        model: String,
        text: String,
        terms: List<Pair<String, String>>,
        tmList: List<Pair<String, String>>,
        domains: String,
        stream: Boolean = isStreamingModel(model)
    ): String {
        val root = JSONObject()
        root.put("model", model)
        // 官方要求：必须且只能有一条 role=user 的消息
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "user").put("content", text))
        root.put("messages", messages)
        root.put("stream", stream)

        val opts = JSONObject()
        opts.put("source_lang", detectSourceLang(text))
        opts.put("target_lang", "Chinese")
        if (terms.isNotEmpty()) {
            val arr = JSONArray()
            terms.forEach { (s, t) -> arr.put(JSONObject().put("source", s).put("target", t)) }
            opts.put("terms", arr)
        }
        if (tmList.isNotEmpty()) {
            val arr = JSONArray()
            tmList.forEach { (s, t) -> arr.put(JSONObject().put("source", s).put("target", t)) }
            opts.put("tm_list", arr)
        }
        if (domains.isNotBlank()) opts.put("domains", domains)
        root.put("translation_options", opts)
        return root.toString()
    }

    /** 从 SSE 的 data 负载或普通 JSON 响应体里提取译文片段 */
    fun extractContentFromJsonPayload(payload: String): String? {
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return null
        val choices = obj.optJSONArray("choices") ?: return null
        if (choices.length() == 0) return null
        val first = choices.optJSONObject(0) ?: return null
        first.optJSONObject("delta")?.let { return it.optString("content", "") }
        first.optJSONObject("message")?.let { return it.optString("content", "") }
        return null
    }

    /** 缓存键包含引擎、模型与术语指纹，术语或模型变更后自动重译不命中旧缓存 */
    fun cacheKey(model: String, text: String, termsEnabled: Boolean, termsFp: Int): String =
        "v3:qwenmt:$model:${if (termsEnabled) termsFp else 0}:$text"

    /** 判断句对是否适合作为 tm_list 上下文（过滤单词碎片与超长句，避免误导句法风格） */
    fun isMeaningfulTmPair(src: String, dst: String): Boolean {
        val s = src.trim()
        val d = dst.trim()
        if (s.length < 8 || d.length < 2 || s.length > 420 || d.length > 420) return false
        val words = englishContentWords(s).size
        val cjk = s.count { it in '\u4e00'..'\u9fff' }
        return words >= 2 || cjk >= 4
    }

    /** 兼容解析整段 SSE 文本或普通非流式 JSON 响应体（应对网关不返回流式时导致空译文的问题） */
    fun extractTranslationFromRawResponse(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{")) {
            return extractContentFromJsonPayload(trimmed).orEmpty().trim()
        }
        val sb = StringBuilder()
        trimmed.lineSequence().forEach { line ->
            val l = line.trim()
            if (l.startsWith("data:")) {
                val data = l.removePrefix("data:").trim()
                if (data == "[DONE]") return@forEach
                val piece = extractContentFromJsonPayload(data)
                if (!piece.isNullOrEmpty()) sb.append(piece)
            }
        }
        return sb.toString().trim()
    }
}
