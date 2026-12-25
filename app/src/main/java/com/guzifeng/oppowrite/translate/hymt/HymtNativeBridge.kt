package com.guzifeng.oppowrite.translate.hymt

/**
 * 自研原生推理桥 [libhymtbridge.so] 的 JNI 接口。
 * 直接链接官方预编译 STQ 推理内核（libllama.so / libggml.so），但使用正确的 Hy-MT 模板与独立单轮 KV 清理。
 *
 * 线程要求：除 [nativeAbort] 可在任意线程安全调用以立即中断推理外，
 * 其余方法均必须在引擎专用的单线程调度器上串行调用。
 */
class HymtNativeBridge {
    /** 初始化 llama 后端并从 nativeLibDir 动态加载所有 CPU SIMD 内核变体。 */
    external fun nativeInit(nativeLibDir: String): Int

    /**
     * 从磁盘路径 mmap 加载权重并创建推理上下文。
     * @param nCtx 上下文长度（默认 2048，FP16 KV cache 固定约 128 MiB）
     * @return 0 成功；-2 模型格式不兼容/损坏；-3 上下文创建失败/内存不足
     */
    external fun nativeLoad(modelPath: String, nCtx: Int, nThreads: Int): Int

    /** 卸载模型与上下文，释放 sampler/batch。 */
    external fun nativeUnload()

    /** 立即请求中止当前正在进行的 decode/generate（原子标志，线程安全，可从任意线程调用）。 */
    external fun nativeAbort()

    /**
     * 开始一轮全新独立翻译（内部清 KV cache、重置 sampler、按官方 Hy 模板包裹并 prefill）。
     * @param promptUtf8 UTF-8 编码的用户提示词（不含外层 <｜hy_User｜> 等标记，由 native 自动包裹）
     * @return 0 成功；1001 表示被取消；其他负数表示输入/解码错误
     */
    external fun nativeBegin(promptUtf8: ByteArray, maxTokens: Int): Int

    /**
     * 拉取下一段完整的 UTF-8 文本字节。
     * @return 非 null 字节数组（可能长度为 0，表示多字节汉字尚未凑齐，应继续调用）；null 表示彻底结束（EOG/取消/上限）
     */
    external fun nativeNextChunk(): ByteArray?

    /** @return double[5]： [prefillMs, decodeMs, generatedTokens, promptTokens, nCtx] */
    external fun nativeStats(): DoubleArray
}
