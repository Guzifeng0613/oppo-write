package com.guzifeng.oppowrite.translate.hymt

/** 支持的目标/源语言（与腾讯官方 Hy-MT Demo 语言表一致）。 */
data class MtLanguage(
    val code: String,
    val displayName: String,
    val promptName: String,
    val chineseName: String
)

/**
 * Hy-MT 提示词与权重文件识别的纯逻辑核心（不依赖 Android Framework，可直接在 JVM 单测中运行）。
 */
object HyMtPrompt {

    const val MODEL_FILE_NAME = "Hy-MT1.5-1.8B-1.25bit.gguf"
    const val MODEL_DISPLAY_NAME = "混元 Hy-MT1.5 (1.25bit)"
    /** ModelScope 主权重真实字节数（440.52 MiB） */
    const val MODEL_SIZE_BYTES = 461860800L
    /** 仓库内另一个 STQ1_0 命名权重文件的字节数 */
    const val MODEL_ALT_SIZE_BYTES = 461860704L
    const val MODEL_SHA256 = "53056802fa65c7c7b4563d82dac5d89a8b195cd7e94dd32c571bda4bb5a165eb"

    const val DOWNLOAD_URL_MODELSCOPE =
        "https://modelscope.cn/models/AngelSlim/Hy-MT1.5-1.8B-1.25bit-GGUF/resolve/master/Hy-MT1.5-1.8B-1.25bit.gguf"
    const val DOWNLOAD_URL_HF =
        "https://huggingface.co/AngelSlim/Hy-MT1.5-1.8B-1.25bit-GGUF/resolve/main/Hy-MT1.5-1.8B-1.25bit.gguf"

    /**
     * 与内置官方运行时（STQ_0 内核，GGUF tensor type=40）兼容的权重文件名。
     * 注意：仓库内另一个 `Hy-MT1.5-1.8B-STQ1_0.gguf` 内部 type=42，属于后续 PR 重编号版本，与本运行时不同。
     */
    val OFFICIAL_FILE_NAMES = listOf(
        "Hy-MT1.5-1.8B-1.25bit.gguf",
        "HY1.8B-MT-1.25bit.gguf" // 官方 Demo 下载后落地保存的文件名
    )

    val LANGUAGES: List<MtLanguage> = listOf(
        MtLanguage("zh", "中文", "Chinese", "中文"),
        MtLanguage("en", "英语", "English", "英语"),
        MtLanguage("fr", "法语", "French", "法语"),
        MtLanguage("pt", "葡萄牙语", "Portuguese", "葡萄牙语"),
        MtLanguage("es", "西班牙语", "Spanish", "西班牙语"),
        MtLanguage("ja", "日语", "Japanese", "日语"),
        MtLanguage("tr", "土耳其语", "Turkish", "土耳其语"),
        MtLanguage("ru", "俄语", "Russian", "俄语"),
        MtLanguage("ar", "阿拉伯语", "Arabic", "阿拉伯语"),
        MtLanguage("ko", "韩语", "Korean", "韩语"),
        MtLanguage("th", "泰语", "Thai", "泰语"),
        MtLanguage("it", "意大利语", "Italian", "意大利语"),
        MtLanguage("de", "德语", "German", "德语"),
        MtLanguage("vi", "越南语", "Vietnamese", "越南语"),
        MtLanguage("ms", "马来语", "Malay", "马来语"),
        MtLanguage("id", "印尼语", "Indonesian", "印尼语"),
        MtLanguage("zh-Hant", "繁体中文", "Traditional Chinese", "繁体中文"),
        MtLanguage("pl", "波兰语", "Polish", "波兰语"),
        MtLanguage("cs", "捷克语", "Czech", "捷克语"),
        MtLanguage("nl", "荷兰语", "Dutch", "荷兰语"),
        MtLanguage("uk", "乌克兰语", "Ukrainian", "乌克兰语")
    )

    fun languageByCode(code: String): MtLanguage =
        LANGUAGES.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: LANGUAGES[1]

    /**
     * 官方 Demo 提示词格式：
     * - 源语言为中文：「请将以下内容翻译为{目标中文名}：\n\n{text}」
     * - 源语言非中文：「Please translate to {TargetEnglishName}:\n\n{text}」
     */
    fun buildPrompt(text: String, source: MtLanguage, target: MtLanguage): String {
        val trimmed = text.trim()
        // 采用 Hy-MT1.5 官方模型卡（README）原生指令格式；已用真实权重实测输出干净准确、遇 EOG 自动停止。
        return "Translate the following segment into ${target.promptName}, without additional explanation.\n$trimmed"
    }

    /**
     * 学术阅读场景自动方向判断（无需用户手动切换语言）：
     * - 中文为主 → 英译方向（翻成英语）
     * - 日/韩/俄文字符特征 → 对应源语言翻成中文
     * - 其他（默认英文论文） → 英译中
     */
    fun autoDirection(text: String): Pair<MtLanguage, MtLanguage> {
        val zh = LANGUAGES[0]
        val en = LANGUAGES[1]
        if (text.isBlank()) return en to zh
        var cjk = 0
        var latin = 0
        var kana = 0
        var hangul = 0
        var cyrillic = 0
        for (ch in text) {
            when (ch) {
                in '\u4e00'..'\u9fff' -> cjk++
                in '\u3040'..'\u30ff' -> kana++
                in '\uac00'..'\ud7af' -> hangul++
                in '\u0400'..'\u04ff' -> cyrillic++
                else -> if (ch.isLetter() && ch.code < 128) latin++
            }
        }
        if (kana >= 2) return languageByCode("ja") to zh
        if (hangul >= 2) return languageByCode("ko") to zh
        if (cyrillic >= 2) return languageByCode("ru") to zh
        if (cjk >= 2 && cjk * 2 >= latin) return zh to en
        return en to zh
    }

    /** 已知官方配套权重大小（字节）精确匹配 */
    fun isExactOfficialSize(sizeBytes: Long): Boolean =
        sizeBytes == MODEL_SIZE_BYTES

    /**
     * 是否与内置 STQ_0（GGUF tensor type=40）运行时明确不兼容的文件名（如后上传重编号的 STQ1_0）。
     * 这类文件加载后张量类型无法识别或输出乱码，自动扫描与手动选择时均需明确拦截提示。
     */
    fun isIncompatibleNamedFile(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.contains("stq1_0") || lower.contains("stq1-0")
    }

    /**
     * 自动扫描目录时判断候选文件：
     * - 必须是 .gguf 后缀，且非已知的 STQ1_0 重编号不兼容文件；
     * - 官方已知文件名 + 大小匹配直接命中；
     * - 其他文件名要求含 hy/mt 或 1.25 特征且大小在合理区间（400MB ~ 560MB），避免误载其它模型。
     */
    fun isAutoDiscoverCandidate(fileName: String, sizeBytes: Long): Boolean {
        if (!fileName.endsWith(".gguf", ignoreCase = true)) return false
        if (isIncompatibleNamedFile(fileName)) return false
        val lower = fileName.lowercase()
        val officialName = OFFICIAL_FILE_NAMES.any { it.equals(fileName, ignoreCase = true) }
        if (officialName) {
            // 若大小已知且非 0，必须在官方尺寸（允许少量差异不超过 2MB 的同类版本）
            if (sizeBytes > 0L) {
                return sizeBytes in (440L * 1024 * 1024)..(445L * 1024 * 1024)
            }
            return true
        }
        val nameHint = (lower.contains("hy") && lower.contains("mt")) ||
            lower.contains("1.25")
        if (!nameHint) return false
        if (sizeBytes <= 0L) return true
        return sizeBytes in (400L * 1024 * 1024)..(560L * 1024 * 1024)
    }

    /** 自动扫描候选的优先级（数值越小越优先）。 */
    fun autoDiscoverRank(fileName: String): Int {
        OFFICIAL_FILE_NAMES.forEachIndexed { index, name ->
            if (name.equals(fileName, ignoreCase = true)) return index
        }
        return OFFICIAL_FILE_NAMES.size + 1
    }

    /** 清理模型输出中可能残留的模板特殊 token 文本与多余空白。 */
    fun cleanOutput(raw: String): String {
        var s = raw.replace("<|im_start|>assistant", "").replace("<|im_start|>", "").replace("<|im_end|>", "")
        s = s.trim()
        val specialTokens = listOf(
            "<｜hy_place▁holder▁no▁2｜>",
            "<｜hy_place▁holder▁no▁3｜>",
            "<｜hy_place▁holder▁no▁8｜>",
            "<｜hy_begin▁of▁sentence｜>",
            "<｜hy_end▁of▁sentence｜>",
            "<｜hy_User｜>",
            "<｜hy_Assistant｜>",
            "<｜endoftext｜>",
            "</s>",
            "<|im_end|>",
            "<|endoftext|>"
        )
        for (tok in specialTokens) {
            s = s.replace(tok, "")
        }
        return s.trim()
    }

    /** 依据原文长度估算最大生成 token 数（中文一字约 1 token，英文单词被拆为若干 token）。 */
    fun estimatePredictLength(text: String): Int {
        val len = text.trim().length
        return (len * 2).coerceIn(64, 1024)
    }

    /** 本地混元术语与上下文增强输入（配合 HY-MT1.5 官方专用提示词模板使用） */
    data class EnhancementInput(
        val terms: List<Pair<String, String>> = emptyList(),
        val contextText: String = ""
    )

    /**
     * HY-MT1.5 官方模型卡原生术语干预与上下文翻译模板：
     * - 仅术语：「参考下面的翻译：\n{src} 翻译成 {dst}\n将以下文本翻译为{目标中文名}，注意只需要输出翻译后的结果，不要额外解释：\n{text}」
     * - 仅上下文：「{context}\n参考上面的信息，把下面的文本翻译成{目标中文名}，注意不需要翻译上文，也不要额外解释：\n{text}」
     * - 两者同时存在：前缀合并放上方，收尾统一用「参考上面的信息…注意不需要翻译上文」，防止 1.8B 小模型把术语表或摘要也翻译输出。
     * - 两者皆空：回退基础官方 buildPrompt。
     */
    fun buildEnhancedPrompt(text: String, source: MtLanguage, target: MtLanguage, enhancement: EnhancementInput): String {
        val trimmed = text.trim()
        val cleanTerms = enhancement.terms
            .filter { it.first.isNotBlank() && it.second.isNotBlank() }
            .take(6)
        val cleanContext = truncateAtLastSentence(enhancement.contextText.trim(), 740)
        if (cleanTerms.isEmpty() && cleanContext.isEmpty()) {
            return buildPrompt(trimmed, source, target)
        }
        val targetName = target.chineseName
        val termsBlock = if (cleanTerms.isNotEmpty()) {
            val lines = cleanTerms.map { (s, t) ->
                s.replace('\n', ' ').trim() + " 翻译成 " + t.replace('\n', ' ').trim()
            }
            "参考下面的翻译：\n" + lines.joinToString("\n")
        } else ""
        // 严格对齐 tencent/HY-MT1.5 官方模型卡 README 原始字节模板：
        // 术语模板：参考下面的翻译：\n{src} 翻译成 {dst}\n\n将以下文本翻译为{target}，注意只需要输出翻译后的结果，不要额外解释：\n{text}
        // 上下文模板：{context}\n参考上面的信息，把下面的文本翻译成{target}，注意不需要翻译上文，也不要额外解释：\n{text}
        return when {
            cleanTerms.isNotEmpty() && cleanContext.isNotEmpty() ->
                "$termsBlock\n\n$cleanContext\n参考上面的信息，把下面的文本翻译成${targetName}，注意不需要翻译上文，也不要额外解释：\n$trimmed"
            cleanTerms.isNotEmpty() ->
                "$termsBlock\n\n将以下文本翻译为${targetName}，注意只需要输出翻译后的结果，不要额外解释：\n$trimmed"
            else ->
                "$cleanContext\n参考上面的信息，把下面的文本翻译成${targetName}，注意不需要翻译上文，也不要额外解释：\n$trimmed"
        }
    }

    /** 超长时只在最后一个英文句号边界截断，绝不硬切半句（找不到句号则返回空串） */
    fun truncateAtLastSentence(text: String, maxChars: Int): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val sub = clean.substring(0, maxChars)
        val lastDot = sub.lastIndexOf(". ")
        return if (lastDot >= maxChars / 4) sub.substring(0, lastDot + 1) else ""
    }

    /** 提取第一个完整句作为背景兜底（无句号时截到 maxChars 并补句号保证完整句形态） */
    fun firstCompleteSentence(text: String, maxChars: Int = 220): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return ""
        val m = Regex(""".*?[.!?](?:\s|$)""").find(clean)
        if (m != null) return m.value.trim().take(maxChars)
        val sub = clean.take(maxChars).trimEnd(',', ';', ':', '-')
        return if (sub.isNotEmpty() && !sub.endsWith('.')) "$sub." else sub
    }

    /** 保守估算 prompt token 数：CJK 约 1.2 token/字，拉丁字符约 0.34 token/字符 */
    fun estimatePromptTokens(text: String): Int {
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch.code >= 0x2E80) cjk++ else other++
        }
        return (cjk * 1.2 + other * 0.34 + 0.999).toInt() + 32
    }

    /** n_ctx = 2048 下的 maxTokens 预算保护：确保 prompt 估算 token + maxTok 留出充足余量 */
    fun computeLocalMaxTokens(trimmed: String, prompt: String, enhanced: Boolean): Int {
        val base = estimatePredictLength(trimmed)
        if (!enhanced) return base.coerceIn(64, 1536)
        val budgetCap = (1820 - estimatePromptTokens(prompt)).coerceIn(160, 1100)
        return base.coerceIn(64, budgetCap)
    }

    /** 本地小模型上下文预算压缩：摘要首句 + 前后原文片段，总长限制 maxChars（默认 740 字符），避免超出 n_ctx=2048 */
    fun compactContextForLocal(abstractSnippet: String, nearbyText: String, maxChars: Int = 740): String {
        val cleanAbs = abstractSnippet.replace(Regex("\\s+"), " ").replace(Regex("""\[[0-9,\s–\-]+\]"""), " ")
            .filter { it.code in 32..126 }.trim()
        val cleanNear = nearbyText.replace(Regex("\\s+"), " ").replace(Regex("""\[[0-9,\s–\-]+\]"""), " ")
            .filter { it.code in 32..126 }.trim()
        val absFirstSent = cleanAbs.split(Regex("(?<=\\.)\\s+")).take(2).joinToString(" ").take(220)
        val combined = if (absFirstSent.isNotBlank()) "$absFirstSent $cleanNear" else cleanNear
        val limit = maxChars.coerceIn(160, 760)
        if (combined.length <= limit) return combined
        val cut = combined.substring(0, limit)
        val lastDot = cut.lastIndexOf(". ")
        return if (lastDot >= limit / 2) cut.substring(0, lastDot + 1) else cut.trimEnd() + "."
    }
}
