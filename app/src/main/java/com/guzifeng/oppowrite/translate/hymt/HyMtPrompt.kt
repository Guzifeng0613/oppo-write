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
}
