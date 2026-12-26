package com.guzifeng.oppowrite.translate.hymt

import android.content.Context
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

enum class HyMtPhase {
    IDLE,           // 刚启动，尚未查找
    SEARCHING,      // 正在查找本机权重
    LOADING,        // 正在加载权重到内存
    WARMING,        // 正在预热（首跑推理热内核）
    READY,          // 已就绪可翻译
    TRANSLATING,    // 正在推理翻译
    DOWNLOADING,    // 正在下载权重
    IMPORTING,      // 正在把外部 Uri 权重导入固定目录
    MISSING,        // 未找到权重
    ERROR           // 加载或运行出错
}

data class HyMtStatus(
    val phase: HyMtPhase = HyMtPhase.IDLE,
    val message: String = "本地模型未加载",
    val modelName: String? = null,
    val modelSizeBytes: Long = 0L,
    val locationLabel: String? = null,
    val loadMs: Long = 0L,
    val warmMs: Long = 0L,
    val inferMs: Long = 0L,
    val tokensPerSec: Double = 0.0,
    val processPssMb: Long = 0L,
    val modelPssDeltaMb: Long = 0L,
    val errorDetail: String? = null
)

data class HyMtDownloadState(
    val active: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = HyMtPrompt.MODEL_SIZE_BYTES,
    val speedBps: Double = 0.0,
    val message: String = ""
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

class HyMtModelNotFoundException(message: String) : Exception(message)
class HyMtNativeUnavailableException(message: String) : Exception(message)
class HyMtIncompatibleModelException(message: String) : Exception(message)
class HyMtAbortedException(message: String = "翻译已取消") : CancellationException(message)

data class HyMtResult(
    val text: String,
    val elapsedMs: Long,
    val generatedTokens: Int,
    val tokensPerSec: Double,
    val targetLabel: String,
    val prefillMs: Double = 0.0,
    val decodeMs: Double = 0.0
)

/** 测试翻译报告：用于「测试翻译」成功结果弹窗，向用户清晰展示模型大小、速度、耗时与真机实测内存。 */
data class HyMtTestReport(
    val modelName: String,
    val modelSizeMbText: String,
    val locationLabel: String,
    val loadMs: Long,
    val warmMs: Long,
    val prefillMs: Double,
    val decodeMs: Double,
    val generatedTokens: Int,
    val tokensPerSec: Double,
    val modelPssDeltaMb: Long,
    val processPssMb: Long,
    val testSource: String,
    val testOutput: String
)

/**
 * 腾讯混元 Hy-MT1.5 1.25bit 本地离线推理引擎（全局单例）。
 *
 * 调用方式与线程管理（严格不阻塞主线程）：
 * - 底层是自研 [HymtNativeBridge]（libhymtbridge.so）+ 官方 STQ 推理内核（libllama.so / libggml.so）。
 * - 所有 JNI 调用全部固定在专用单线程 [inferenceDispatcher]（线程名 "hymt-inference"）串行执行，
 *   与 C++ 内部 OpenMP 线程组模型完全匹配，绝不跨线程并发进入 llama_decode。
 * - 取消机制双保险：Kotlin 协程取消 + [abortCurrentTranslation] 直接置 C++ 原子取消位（触发 llama_decode 原生中止回调），
 *   连续划词、关闭弹窗、切换权重时均可在毫秒级中断当前推理，绝不卡住后续任务。
 * - 每次翻译在 native 层先执行 `llama_memory_clear` + `llama_sampler_reset`，
 *   完全独立单轮对话，翻译几十段也不会累积上下文导致变慢或串台。
 */
object HyMtLocalEngine {
    private const val TAG = "HyMtLocalEngine"
    private const val DEFAULT_N_CTX = 2048 // 2048 上下文对应 FP16 KV cache 精确 128 MiB，对段落翻译充裕

    private val inferenceDispatcher: CoroutineDispatcher by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "hymt-inference").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    private val opMutex = Mutex()
    private val _status = MutableStateFlow(HyMtStatus())
    val status: StateFlow<HyMtStatus> = _status.asStateFlow()

    private val _download = MutableStateFlow(HyMtDownloadState())
    val download: StateFlow<HyMtDownloadState> = _download.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var nativeInited = false
    @Volatile private var modelLoaded = false
    @Volatile private var loadedLocationKey: String? = null
    @Volatile private var downloadCancelFlag = false
    /** 标记当前翻译是否因外部主动 abort 而中止（与用户取消区分业务结果） */
    @Volatile private var manualAbortRequested = false

    private var bridge: HymtNativeBridge? = null
    private var currentModelRef: LocalModelRef? = null
    private var heldSafHandle: ResolvedModelPath? = null
    private var downloadJob: Job? = null
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun ctx(): Context =
        appContext ?: throw IllegalStateException("HyMtLocalEngine 尚未初始化 Context")

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    fun isReady(): Boolean = _status.value.phase == HyMtPhase.READY && modelLoaded

    fun targetLangCode(): String? = appContext?.let { HyMtModelStore.getTargetLangCode(it) }

    fun setTargetLangCode(code: String?) {
        appContext?.let { HyMtModelStore.setTargetLangCode(it, code) }
    }

    private fun currentPssKb(): Long = try { Debug.getPss() } catch (_: Throwable) { 0L }

    /** 立即中止当前正在进行的推理（可从主线程直接调用，不等待互斥锁）。 */
    fun abortCurrentTranslation() {
        manualAbortRequested = true
        try { bridge?.nativeAbort() } catch (_: Throwable) {}
    }

    /**
     * App 启动自动预加载/预热入口（建议在 onCreate 后延迟约 1 秒于协程中调用，不与首帧渲染争抢 CPU/IO）。
     * - 找到手机已有权重：后台自动 mmap 加载 + 跑一次短推理预热；
     * - 未找到：静默进入 MISSING（不弹窗打扰阅读，在设置和点翻译时给出引导）。
     */
    suspend fun preloadOnStartup(context: Context) {
        init(context)
        if (_status.value.phase == HyMtPhase.READY) return
        try {
            reloadModel(context, explicitRef = null, forceReload = false)
        } catch (_: Throwable) {
            // 启动预热失败只反映在状态里，不抛给主线程
        }
    }

    /** 手动触发：查找并加载/预热指定权重（设置里「自动查找」「选择文件」「重新预热」共用）。 */
    suspend fun reloadModel(
        context: Context,
        explicitRef: LocalModelRef? = null,
        forceReload: Boolean = true
    ): Result<HyMtStatus> = withContext(Dispatchers.Default) {
        init(context)
        opMutex.withLock {
            try {
                val ref = explicitRef ?: run {
                    if (!modelLoaded || forceReload) {
                        _status.update { it.copy(phase = HyMtPhase.SEARCHING, message = "正在查找本地模型权重…") }
                    }
                    HyMtModelStore.findExistingModel(ctx())
                }
                if (ref == null) {
                    val s = HyMtStatus(
                        phase = HyMtPhase.MISSING,
                        message = "未找到权重（约 440.5 MB）",
                        locationLabel = HyMtModelStore.defaultModelDir(ctx()).absolutePath
                    )
                    _status.value = s
                    return@withLock Result.failure(HyMtModelNotFoundException("未在本机找到可用的混元权重文件"))
                }
                if (HyMtPrompt.isIncompatibleNamedFile(ref.displayName)) {
                    throw HyMtIncompatibleModelException(
                        "所选文件是 STQ1_0 版本，与内置运行时格式不兼容，请选择 Hy-MT1.5-1.8B-1.25bit.gguf（约 440.5 MB）"
                    )
                }
                val st = loadAndWarmUpLocked(ref, forceReload = forceReload)
                Result.success(st)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val s = _status.value.copy(
                    phase = if (modelLoaded) HyMtPhase.READY else HyMtPhase.ERROR,
                    message = if (modelLoaded) "已就绪" else "模型加载失败",
                    errorDetail = friendlyError(t)
                )
                _status.value = s
                Result.failure(t)
            }
        }
    }

    /** 核心加载与预热逻辑：必须在持有 [opMutex] 时调用 */
    private suspend fun loadAndWarmUpLocked(ref: LocalModelRef, forceReload: Boolean = false): HyMtStatus {
        if (!forceReload && modelLoaded && loadedLocationKey == ref.locationKey && _status.value.phase == HyMtPhase.READY) {
            return _status.value
        }

        // 非本地直接文件（SAF Uri）先验一下 GGUF 魔数，提前拦截用户误选的 zip/pdf 等文件
        if (!HyMtModelStore.checkGgufMagic(ctx(), ref)) {
            throw HyMtIncompatibleModelException("所选文件不是有效的 GGUF 模型文件（文件头校验未通过）")
        }

        _status.update {
            it.copy(
                phase = HyMtPhase.LOADING,
                message = "正在加载模型权重…",
                modelName = ref.displayName,
                modelSizeBytes = ref.sizeBytes,
                locationLabel = ref.shortLocationLabel(),
                errorDetail = null
            )
        }

        val pssBefore = currentPssKb()
        var loadMs = 0L
        var warmMs = 0L

        try {
            withContext(inferenceDispatcher) {
                val b = ensureBridgeLocked(ctx())

                var resolved = try {
                    HyMtModelStore.resolveLoadPath(ctx(), ref)
                } catch (t: Throwable) {
                    throw IOException("无法打开权重文件：${t.message ?: t.javaClass.simpleName}")
                }

                // 先干净卸载上一个模型
                unloadNativeLocked(b)
                closeHeldSafHandle()

                var rc = tryNativeLoad(b, resolved.loadPath)
                var loadedViaFallback = false

                // SAF Uri 在部分 ROM 上直接 mmap 因目录 FUSE 权限失败 → 自动回退导入到 App 固定目录一次
                if (rc != 0 && ref.file == null && ref.uri != null) {
                    resolved.close()
                    loadedViaFallback = true
                    try {
                        withContext(Dispatchers.IO) {
                            HyMtModelStore.importUriToDefaultDir(
                                context = ctx(),
                                uri = ref.uri,
                                displayName = ref.displayName,
                                onProgress = { done, total ->
                                    val msg = if (total > done) {
                                        "导入权重到固定目录 ${done * 100 / total}%…"
                                    } else "导入完成，准备加载…"
                                    _status.update { it.copy(phase = HyMtPhase.IMPORTING, message = msg) }
                                },
                                isCancelled = { manualAbortRequested }
                            )
                        }
                    } catch (t: Throwable) {
                        throw IOException("直接读取所选目录受限，尝试导入固定目录也失败：${friendlyError(t)}")
                    }
                    val importedFile = HyMtModelStore.defaultModelDir(ctx()).let { dir ->
                        File(dir, if (ref.displayName.endsWith(".gguf", true)) ref.displayName else "${ref.displayName}.gguf")
                    }
                    resolved = ResolvedModelPath(importedFile.absolutePath, null)
                    _status.update { it.copy(phase = HyMtPhase.LOADING, message = "正在加载已导入的模型权重…") }
                    rc = tryNativeLoad(b, resolved.loadPath)
                }

                if (rc != 0) {
                    resolved.close()
                    when (rc) {
                        -2 -> throw HyMtIncompatibleModelException(
                            "权重格式与内置运行时（STQ_0）不兼容或文件已损坏（代码 -2）。\n请使用官方配套的 Hy-MT1.5-1.8B-1.25bit.gguf（440.5 MB），点击「下载权重」可一键获取正确版本。"
                        )
                        -3 -> throw IOException("模型运行内存分配失败（代码 -3）。请关闭后台其他大型应用后再试。")
                        else -> throw IOException("模型加载失败（代码 $rc）。请确认文件完整未损坏。")
                    }
                }

                modelLoaded = true
                loadedLocationKey = ref.locationKey
                loadMs = lastLoadMs
                // 若通过 Uri 导入到了固定目录，后续持久化记住导入后的真实文件路径（下次秒开）
                val effectiveRef = if (loadedViaFallback && ref.uri != null) {
                    val f = File(HyMtModelStore.defaultModelDir(ctx()), ref.displayName)
                    if (f.isFile) LocalModelRef(f.name, f.length(), file = f) else ref
                } else ref
                if (resolved.loadPath.startsWith("/proc/self/fd/")) {
                    // /proc/self/fd/N 路径必须在整个模型生命周期内持有原文件描述符，防止 mmap 缺页读取失效
                    synchronized(this@HyMtLocalEngine) {
                        heldSafHandle = resolved
                    }
                } else {
                    // 磁盘真实路径 mmap 映射已建立，关闭临时 fd 安全
                    resolved.close()
                }
                currentModelRef = effectiveRef
                HyMtModelStore.saveFileRef(ctx(), effectiveRef)

                // 预热：跑一句极短翻译，触发权重 mmap 页驻留、STQ 内核代码路径与 CPU 频率爬升
                _status.update {
                    it.copy(
                        phase = HyMtPhase.WARMING,
                        message = "正在预热本地模型…",
                        modelName = effectiveRef.displayName,
                        locationLabel = effectiveRef.shortLocationLabel(),
                        loadMs = loadMs
                    )
                }
                val warmT0 = SystemClock.elapsedRealtime()
                val warmPrompt = HyMtPrompt.buildPrompt(
                    "Propositional variables take values 1 or 0.",
                    HyMtPrompt.LANGUAGES[1],
                    HyMtPrompt.LANGUAGES[0]
                )
                runInferenceLocked(b, warmPrompt, maxTokens = 48, onPartial = null, checkCoroutine = null)
                warmMs = SystemClock.elapsedRealtime() - warmT0

                // 预热后清空 KV 与 sampler（下一次 begin 也会自动清空，双保险）
                val pssAfter = currentPssKb()
                val deltaMb = ((pssAfter - pssBefore) / 1024L).coerceAtLeast(0L)

                val ready = HyMtStatus(
                    phase = HyMtPhase.READY,
                    message = "已就绪（加载 ${loadMs}ms · 预热 ${warmMs}ms）",
                    modelName = effectiveRef.displayName,
                    modelSizeBytes = if (effectiveRef.sizeBytes > 0) effectiveRef.sizeBytes else ref.sizeBytes,
                    locationLabel = effectiveRef.shortLocationLabel(),
                    loadMs = loadMs,
                    warmMs = warmMs,
                    processPssMb = pssAfter / 1024L,
                    modelPssDeltaMb = deltaMb
                )
                _status.value = ready
            }
        } catch (t: Throwable) {
            withContext(inferenceDispatcher) {
                unloadNativeLocked(bridge)
                closeHeldSafHandle()
            }
            throw t
        }
        return _status.value
    }

    private var lastLoadMs = 0L

    private fun tryNativeLoad(b: HymtNativeBridge, path: String): Int {
        val t0 = SystemClock.elapsedRealtime()
        val rc = try {
            b.nativeLoad(path, DEFAULT_N_CTX, 4)
        } catch (u: UnsatisfiedLinkError) {
            throw HyMtNativeUnavailableException("本地推理库加载异常（需 arm64 设备）：${u.message}")
        }
        lastLoadMs = SystemClock.elapsedRealtime() - t0
        return rc
    }

    private fun ensureBridgeLocked(context: Context): HymtNativeBridge {
        if (nativeInited) return bridge ?: throw IllegalStateException("bridge null")
        val loaded = try {
            // 先显式加载依赖库并映射到 nativeLibraryDir，确保 libhymtbridge 的 DT_NEEDED 全部就绪
            for (lib in listOf("omp", "ggml-base", "ggml", "llama", "hymtbridge")) {
                System.loadLibrary(lib)
            }
            true
        } catch (e: UnsatisfiedLinkError) {
            throw HyMtNativeUnavailableException("当前设备架构不支持内置本地推理（需 arm64-v8a 真机）：${e.message}")
        }
        if (!loaded) throw HyMtNativeUnavailableException("本地推理库初始化失败")

        val b = HymtNativeBridge()
        val dir = context.applicationInfo.nativeLibraryDir
        val rc = try {
            b.nativeInit(dir)
        } catch (u: UnsatisfiedLinkError) {
            throw HyMtNativeUnavailableException("本地推理 JNI 符号链接失败：${u.message}")
        }
        if (rc != 0) throw IOException("本地推理后端初始化失败（代码 $rc）")
        bridge = b
        nativeInited = true
        return b
    }

    private fun unloadNativeLocked(b: HymtNativeBridge?) {
        try { b?.nativeUnload() } catch (_: Throwable) {}
        modelLoaded = false
        loadedLocationKey = null
    }

    private fun closeHeldSafHandle() {
        synchronized(this) {
            runCatching { heldSafHandle?.close() }
            heldSafHandle = null
        }
    }

    /**
     * 非 suspend 的纯推理执行循环（在 inferenceDispatcher 线程上调用）。
     * 通过桥接库拉取完整 UTF-8 字节片段拼装成字符串；遇到 EOG 自动停止。
     */
    private fun runInferenceLocked(
        b: HymtNativeBridge,
        prompt: String,
        maxTokens: Int,
        onPartial: ((String) -> Unit)?,
        checkCoroutine: (() -> Unit)?
    ): Pair<String, Int> {
        val promptBytes = prompt.toByteArray(Charsets.UTF_8)
        val rc = b.nativeBegin(promptBytes, maxTokens)
        if (rc != 0) {
            if (rc == 1001 || manualAbortRequested) throw HyMtAbortedException("翻译已取消")
            throw IOException("模型输入预处理失败（代码 $rc）")
        }

        val sb = StringBuilder()
        var stepsGuard = 0
        val hardGuard = maxTokens * 3 + 256
        var lastCallbackAt = SystemClock.elapsedRealtime()
        var emittedChars = 0

        while (true) {
            if (manualAbortRequested) {
                b.nativeAbort()
                throw HyMtAbortedException("翻译已取消")
            }
            checkCoroutine?.invoke()

            val chunk = b.nativeNextChunk() ?: break
            stepsGuard++
            if (chunk.isNotEmpty()) {
                sb.append(String(chunk, Charsets.UTF_8))
            }
            val now = SystemClock.elapsedRealtime()
            if (onPartial != null && (sb.length - emittedChars >= 4) && (now - lastCallbackAt >= 60L)) {
                val cleaned = HyMtPrompt.cleanOutput(sb.toString())
                if (cleaned.isNotEmpty()) {
                    emittedChars = sb.length
                    lastCallbackAt = now
                    onPartial(cleaned)
                }
            }
            if (stepsGuard >= hardGuard) break
        }
        if (manualAbortRequested) {
            throw HyMtAbortedException("翻译已取消")
        }
        val cleanedFinal = HyMtPrompt.cleanOutput(sb.toString())
        val st = try { b.nativeStats() } catch (_: Throwable) { DoubleArray(5) }
        val genTokens = if (st.size >= 3 && st[2] > 0) st[2].toInt() else stepsGuard
        return cleanedFinal to genTokens
    }

    /**
     * 执行本地翻译（协程挂起函数，主线程调用完全不卡顿）。
     * - 若模型未就绪：自动查找并加载/预热（期间 status Flow 持续更新可见状态）
     * - 若未找到权重：抛出 [HyMtModelNotFoundException]（UI 捕获后引导下载或选择权重）
     * - onPartial：流式部分译文回调（在后台推理线程触发，UI 侧需 post 回主线程）
     */
    suspend fun translate(
        context: Context,
        text: String,
        onPartial: ((String) -> Unit)? = null,
        enhancement: HyMtPrompt.EnhancementInput? = null
    ): HyMtResult = withContext(Dispatchers.Default) {
        init(context)
        val trimmed = text.trim()
        if (trimmed.isBlank()) return@withContext HyMtResult("", 0L, 0, 0.0, "中文")
        coroutineScope {
            opMutex.withLock {
                manualAbortRequested = false
                // 用 ensureActive 在循环里检查协程取消，并注册取消时回调 nativeAbort
                val job = coroutineContext[Job]
                val handle = job?.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        manualAbortRequested = true
                        try { bridge?.nativeAbort() } catch (_: Throwable) {}
                    }
                }

                try {
                    if (!modelLoaded) {
                        _status.update { it.copy(phase = HyMtPhase.SEARCHING, message = "正在查找本地模型权重…") }
                        val ref = HyMtModelStore.findExistingModel(ctx())
                        if (ref == null) {
                            _status.update {
                                it.copy(phase = HyMtPhase.MISSING, message = "未找到权重（约 440.5 MB）")
                            }
                            throw HyMtModelNotFoundException("尚未安装本地混元模型权重")
                        }
                        loadAndWarmUpLocked(ref, forceReload = false)
                    }

                    val b = bridge ?: throw IllegalStateException("推理引擎未就绪")
                    val langCode = targetLangCode()
                    val (source, target) = if (langCode.isNullOrBlank() || langCode == "auto") {
                        HyMtPrompt.autoDirection(trimmed)
                    } else {
                        val tgt = HyMtPrompt.languageByCode(langCode)
                        val src = if (tgt.code == "zh") HyMtPrompt.LANGUAGES[1] else HyMtPrompt.LANGUAGES[0]
                        src to tgt
                    }
                    val prompt = if (enhancement != null) {
                        HyMtPrompt.buildEnhancedPrompt(trimmed, source, target, enhancement)
                    } else {
                        HyMtPrompt.buildPrompt(trimmed, source, target)
                    }
                    // n_ctx 固定 2048：按 prompt 实际长度估算 token 动态收紧输出上限，防止超长选句+前缀超窗
                    val maxTok = HyMtPrompt.computeLocalMaxTokens(trimmed, prompt, enhancement != null)

                    withContext(inferenceDispatcher) inference@{
                        ensureBridgeLocked(ctx())
                        manualAbortRequested = false
                        _status.update {
                            it.copy(
                                phase = HyMtPhase.TRANSLATING,
                                message = "正在本地翻译…",
                                modelName = currentModelRef?.displayName ?: it.modelName,
                                locationLabel = currentModelRef?.shortLocationLabel() ?: it.locationLabel
                            )
                        }
                        val pssStartKb = currentPssKb()
                        val t0 = SystemClock.elapsedRealtime()
                        val (out, genTokens) = runInferenceLocked(b, prompt, maxTok, onPartial) {
                            if (!coroutineContext.isActive) throw CancellationException("翻译已取消")
                        }
                        val dtMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                        val st = try { b.nativeStats() } catch (_: Throwable) { DoubleArray(5) }
                        val decodeMs = if (st.size >= 2 && st[1] > 0.0) st[1] else dtMs.toDouble()
                        val prefillMs = if (st.size >= 1) st[0] else 0.0
                        val tps = if (decodeMs > 0) genTokens * 1000.0 / decodeMs else 0.0

                        if (out.isBlank()) {
                            throw IOException("模型未返回有效译文，请重试或检查权重版本")
                        }
                        val pssAfterKb = currentPssKb()
                        val peakDeltaMb = ((pssAfterKb - pssStartKb) / 1024L).coerceAtLeast(0L)
                        _status.value = _status.value.copy(
                            phase = HyMtPhase.READY,
                            message = "已就绪（上次 ${dtMs}ms · ${String.format(Locale.US, "%.1f", tps)} tok/s）",
                            inferMs = dtMs,
                            tokensPerSec = tps,
                            processPssMb = pssAfterKb / 1024L,
                            modelPssDeltaMb = maxOf(_status.value.modelPssDeltaMb, peakDeltaMb)
                        )
                        return@inference HyMtResult(out, dtMs, genTokens, tps, target.displayName, prefillMs, decodeMs)
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) {
                        // 取消不污染状态为 ERROR，恢复为就绪/未找到状态供下次立即翻译
                        _status.update {
                            it.copy(
                                phase = if (modelLoaded) HyMtPhase.READY else HyMtPhase.MISSING,
                                message = if (modelLoaded) "已就绪" else "未安装权重"
                            )
                        }
                        throw t
                    }
                    _status.update {
                        it.copy(
                            phase = if (modelLoaded) HyMtPhase.READY else HyMtPhase.ERROR,
                            message = if (modelLoaded) "已就绪" else "本地翻译失败",
                            errorDetail = friendlyError(t)
                        )
                    }
                    throw t
                } finally {
                    handle?.dispose()
                }
            }
        }
    }

    /**
     * 设置页「测试翻译」：确保模型已加载就绪，然后翻译一句内置学术英文，汇总速度、耗时、内存报告。
     */
    suspend fun runTestTranslation(context: Context): Result<HyMtTestReport> = withContext(Dispatchers.Default) {
        init(context)
        try {
            manualAbortRequested = false
            val ensureRes = reloadModel(context, explicitRef = null, forceReload = false)
            ensureRes.getOrElse { e -> return@withContext Result.failure(e) }
            val sample = "Propositional variables take values 1 (true) or 0 (false)."
            val r = translate(context, sample, onPartial = null)
            val st = _status.value
            Result.success(
                HyMtTestReport(
                    modelName = st.modelName ?: HyMtPrompt.MODEL_FILE_NAME,
                    modelSizeMbText = HyMtModelStore.formatSize(if (st.modelSizeBytes > 0) st.modelSizeBytes else HyMtPrompt.MODEL_SIZE_BYTES),
                    locationLabel = st.locationLabel ?: "",
                    loadMs = st.loadMs,
                    warmMs = st.warmMs,
                    prefillMs = r.prefillMs,
                    decodeMs = r.decodeMs,
                    generatedTokens = r.generatedTokens,
                    tokensPerSec = r.tokensPerSec,
                    modelPssDeltaMb = st.modelPssDeltaMb,
                    processPssMb = st.processPssMb,
                    testSource = sample,
                    testOutput = r.text
                )
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    /**
     * 下载权重到固定目录（自动查重：手机已有兼容模型直接使用，不重复下载）。
     * 返回 Result<(HyMtStatus, 是否新下载了权重)>。
     */
    suspend fun ensureDownloadedAndLoad(
        context: Context,
        onProgress: ((HyMtDownloadState) -> Unit)? = null
    ): Result<Pair<HyMtStatus, Boolean>> = withContext(Dispatchers.Default) {
        init(context)
        // 下载前先查重：手机中已有兼容模型（固定目录/已选目录/已授权目录）则直接加载使用，绝不重复下载！
        val existing = try { HyMtModelStore.findExistingModel(ctx()) } catch (_: Throwable) { null }
        if (existing != null && (
                    existing.file == null || existing.file.length() == HyMtPrompt.MODEL_SIZE_BYTES ||
                        HyMtPrompt.isAutoDiscoverCandidate(existing.displayName, existing.sizeBytes)
                    )
        ) {
            val r = reloadModel(context, explicitRef = existing, forceReload = false)
            if (r.isSuccess) return@withContext r.map { it to false }
            // 若已有文件加载不兼容（例如损坏或非官方结构），继续走官方权重下载兜底
        }
        HyMtModelStore.findOfficialInDefaultDir(context)?.let { f ->
            val ref = LocalModelRef(f.name, f.length(), file = f)
            val r = reloadModel(context, explicitRef = ref, forceReload = false)
            if (r.isSuccess) return@withContext r.map { it to false }
        }

        downloadCancelFlag = false
        manualAbortRequested = false
        _download.value = HyMtDownloadState(active = true, message = "准备下载…")
        _status.update { it.copy(phase = HyMtPhase.DOWNLOADING, message = "准备下载权重…") }

        val dlResult = runCatching {
            try {
                HyMtModelStore.downloadOfficialModel(
                    context = ctx(),
                    onProgress = { done, total, speed ->
                        val st = HyMtDownloadState(
                            active = true,
                            downloadedBytes = done,
                            totalBytes = total,
                            speedBps = speed,
                            message = "下载中 ${if (total > 0) done * 100 / total else 0}%"
                        )
                        _download.value = st
                        onProgress?.invoke(st)
                        val pct = st.percent
                        _status.update {
                            it.copy(
                                phase = HyMtPhase.DOWNLOADING,
                                message = "下载中 $pct%（${HyMtModelStore.formatSize(done)} / ${HyMtModelStore.formatSize(total)}）· ${String.format(Locale.US, "%.1f", speed / 1024.0 / 1024.0)} MB/s"
                            )
                        }
                    },
                    isCancelled = { downloadCancelFlag }
                )
            } finally {
                _download.update { it.copy(active = false, message = if (downloadCancelFlag) "已取消下载（已保留进度）" else "下载结束") }
            }
        }

        dlResult.fold(
            onSuccess = { file ->
                val ref = LocalModelRef(file.name, file.length(), file = file)
                val r = reloadModel(context, explicitRef = ref, forceReload = true)
                r.map { it to true }
            },
            onFailure = { e ->
                if (e is CancellationException && !downloadCancelFlag) throw e
                _status.update {
                    it.copy(
                        phase = if (modelLoaded) HyMtPhase.READY else HyMtPhase.MISSING,
                        message = if (downloadCancelFlag) "下载已取消（已下载部分保留，可续传）" else "下载失败",
                        errorDetail = if (downloadCancelFlag) null else friendlyError(e)
                    )
                }
                Result.failure(e)
            }
        )
    }

    fun startDownloadInBackground(context: Context, onFinished: (Result<Pair<HyMtStatus, Boolean>>) -> Unit) {
        init(context)
        if (downloadJob?.isActive == true) return
        downloadJob = backgroundScope.launch {
            try {
                onFinished(ensureDownloadedAndLoad(context))
            } catch (t: Throwable) {
                Log.w(TAG, "download job exception", t)
                onFinished(Result.failure(t))
            }
        }
    }

    fun cancelDownload() {
        downloadCancelFlag = true
        downloadJob?.cancel()
        downloadJob = null
        _download.update { it.copy(active = false, message = "已取消下载（已下载部分保留，可续传）") }
        if (_status.value.phase == HyMtPhase.DOWNLOADING) {
            _status.update {
                it.copy(
                    phase = if (modelLoaded) HyMtPhase.READY else HyMtPhase.MISSING,
                    message = if (modelLoaded) "已就绪" else "下载已取消（已保留进度，可续传）"
                )
            }
        }
    }

    fun friendlyError(t: Throwable): String {
        val msg = t.message ?: t.javaClass.simpleName
        return when {
            t is HyMtModelNotFoundException -> "手机中未找到混元本地权重，可点击「下载权重」在线获取（约 440.5 MB），或点击「选择文件」使用本机已有文件。"
            t is HyMtIncompatibleModelException -> msg
            t is HyMtNativeUnavailableException -> msg
            msg.contains("HTTP") || msg.contains("connect", ignoreCase = true) || msg.contains("timeout", ignoreCase = true) ->
                "网络连接异常（$msg），请检查网络后重试；支持断点续传。"
            else -> msg
        }
    }
}
