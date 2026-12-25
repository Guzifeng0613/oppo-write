package com.guzifeng.oppowrite.translate.hymt

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 本地已找到的模型权重引用（磁盘真实文件 或 已持久授权的 SAF Uri）。 */
data class LocalModelRef(
    val displayName: String,
    val sizeBytes: Long,
    val file: File? = null,
    val uri: Uri? = null
) {
    val locationKey: String get() = file?.absolutePath ?: uri?.toString().orEmpty()
    val isDirectFile: Boolean get() = file != null

    /** 便于 UI 展示的简短来源（不暴露冗长 /storage/emulated/0 全路径） */
    fun shortLocationLabel(): String {
        file?.let { f ->
            val parent = f.parentFile?.name
            return if (parent.isNullOrBlank()) f.name else "$parent/${f.name}"
        }
        return displayName
    }
}

/** 用于 llama.cpp mmap 加载的路径句柄：对 SAF Uri 持有 fd 直至模型卸载，保证映射安全。 */
class ResolvedModelPath(
    val loadPath: String,
    private val heldPfd: ParcelFileDescriptor?
) : AutoCloseable {
    override fun close() {
        try { heldPfd?.close() } catch (_: Throwable) {}
    }
}

class DownloadCancelledException : CancellationException("下载已取消，已下载部分已保留，可断点续传")

/**
 * 权重文件管理：
 * - 固定默认下载/存放目录：外部私有 models/（永远一致，无需存储权限即可直接 mmap 读取）
 * - 持久化记住用户手动选择的权重 Uri 与固定目录 tree Uri（重启后自动查找，不重复下载）
 * - 自动查找本机已有权重（固定目录、已授权目录、公共下载目录等）
 * - 下载前先查重；下载中写入 .part 支持断点续传；完成后校验字节数与 SHA-256 再原子改名。
 */
object HyMtModelStore {
    private const val SP = "hymt_weight_prefs"
    private const val KEY_LAST_FILE_PATH = "last_file_path"
    private const val KEY_LAST_FILE_URI = "last_file_uri"
    private const val KEY_TREE_URI = "tree_uri"
    private const val KEY_TARGET_LANG = "target_lang"

    private const val MIN_VALID_GGUF_BYTES = 100L * 1024 * 1024

    private fun sp(context: Context) = context.getSharedPreferences(SP, Context.MODE_PRIVATE)

    /** 固定默认目录（每次下载、默认打开/查找目录保持一致） */
    fun defaultModelDir(context: Context): File {
        val base = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun defaultModelFile(context: Context): File = File(defaultModelDir(context), HyMtPrompt.MODEL_FILE_NAME)

    fun getSavedTreeUri(context: Context): Uri? =
        sp(context).getString(KEY_TREE_URI, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }

    fun getSavedTreeDisplay(context: Context): String? {
        val u = getSavedTreeUri(context) ?: return null
        val seg = u.lastPathSegment ?: return u.toString()
        // tree URI 末段通常形如 primary:Download/HyMT，去掉 primary: 前缀更易读
        return seg.replace("primary:", "")
    }

    fun saveTreeUri(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Throwable) {}
        sp(context).edit().putString(KEY_TREE_URI, uri.toString()).apply()
    }

    fun saveFileUri(context: Context, uri: Uri, displayName: String) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Throwable) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Throwable) {}
        }
        sp(context).edit()
            .putString(KEY_LAST_FILE_URI, uri.toString())
            .remove(KEY_LAST_FILE_PATH)
            .apply()
    }

    fun saveFileRef(context: Context, ref: LocalModelRef) {
        val editor = sp(context).edit()
        if (ref.file != null) {
            editor.putString(KEY_LAST_FILE_PATH, ref.file.absolutePath)
            editor.remove(KEY_LAST_FILE_URI)
        } else if (ref.uri != null) {
            editor.putString(KEY_LAST_FILE_URI, ref.uri.toString())
            editor.remove(KEY_LAST_FILE_PATH)
        }
        editor.apply()
    }

    fun getTargetLangCode(context: Context): String? =
        sp(context).getString(KEY_TARGET_LANG, null)?.takeIf { it.isNotBlank() }

    fun setTargetLangCode(context: Context, code: String?) {
        val e = sp(context).edit()
        if (code.isNullOrBlank() || code == "auto") e.remove(KEY_TARGET_LANG) else e.putString(KEY_TARGET_LANG, code)
        e.apply()
    }

    /** 查询 Uri 的文件名与大小（在后台线程调用）。 */
    fun queryUriMeta(context: Context, uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "model.gguf"
        var size = -1L
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Throwable) {}
        return name to size
    }

    /** 校验是否是合法的 GGUF 文件（读取前 4 字节 magic） */
    fun checkGgufMagic(context: Context, ref: LocalModelRef): Boolean {
        return try {
            val head = ByteArray(4)
            val n: Int = if (ref.file != null) {
                FileInputStream(ref.file).use { it.read(head) }
            } else {
                context.contentResolver.openInputStream(ref.uri!!)?.use { it.read(head) } ?: -1
            }
            n == 4 && head[0] == 'G'.code.toByte() && head[1] == 'G'.code.toByte() && head[2] == 'U'.code.toByte() && head[3] == 'F'.code.toByte()
        } catch (_: Throwable) {
            false
        }
    }

    /** 将本地模型引用解析为 llama.cpp 可直接加载的路径（SAF Uri 通过 /proc/self/fd/N 映射，持有 fd 防失效） */
    fun resolveLoadPath(context: Context, ref: LocalModelRef): ResolvedModelPath {
        ref.file?.let { f ->
            if (!f.exists() || !f.canRead()) throw IOException("模型文件不可读：${f.absolutePath}")
            return ResolvedModelPath(f.absolutePath, null)
        }
        val uri = ref.uri ?: throw IOException("无效的权重路径")
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("无法打开所选权重文件（权限可能已失效，请重新选择）")
        try {
            val real = try {
                Os.readlink("/proc/self/fd/${pfd.fd}")
            } catch (_: Throwable) {
                ""
            }
            val path = if (real.isNotBlank() && real.startsWith("/") && !real.startsWith("/proc") && File(real).isFile) {
                real
            } else {
                "/proc/self/fd/${pfd.fd}"
            }
            return ResolvedModelPath(path, pfd)
        } catch (t: Throwable) {
            runCatching { pfd.close() }
            throw t
        }
    }

    /** 已持久记住的具体文件引用是否仍然有效 */
    private fun resolveRememberedRef(context: Context): LocalModelRef? {
        val prefs = sp(context)
        prefs.getString(KEY_LAST_FILE_PATH, null)?.let { path ->
            val f = File(path)
            if (f.isFile && f.canRead() && f.length() >= MIN_VALID_GGUF_BYTES) {
                return LocalModelRef(f.name, f.length(), file = f)
            }
        }
        prefs.getString(KEY_LAST_FILE_URI, null)?.let { uriStr ->
            val uri = Uri.parse(uriStr)
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    if (pfd.statSize > 0 || pfd.statSize < 0) {
                        val (name, size) = queryUriMeta(context, uri)
                        val sz = if (size > 0) size else pfd.statSize
                        if (sz < 0 || sz >= MIN_VALID_GGUF_BYTES) {
                            return LocalModelRef(name, sz.coerceAtLeast(0L), uri = uri)
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    /** 在持久授权的固定目录 Uri 中查找匹配的 .gguf（后台线程执行，单次 query 批量读取） */
    private fun findInTreeUri(context: Context, treeUri: Uri): LocalModelRef? {
        return try {
            val cr: ContentResolver = context.contentResolver
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri)
            )
            val candidates = mutableListOf<LocalModelRef>()
            cr.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null, null, null
            )?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val typeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext()) {
                    if (idIdx < 0 || nameIdx < 0) continue
                    val docId = c.getString(idIdx) ?: continue
                    val name = c.getString(nameIdx) ?: continue
                    val mime = if (typeIdx >= 0) c.getString(typeIdx) else ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                    if (HyMtPrompt.isAutoDiscoverCandidate(name, size)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        candidates.add(LocalModelRef(name, size.coerceAtLeast(0L), uri = docUri))
                    }
                }
            }
            candidates.sortedWith(compareBy({ HyMtPrompt.autoDiscoverRank(it.displayName) }, { -it.sizeBytes }))
                .firstOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun scanDirectoryFiles(dir: File): List<LocalModelRef> {
        val files = try { dir.listFiles() } catch (_: Throwable) { null } ?: return emptyList()
        return files.filter { f ->
            f.isFile && f.canRead() && HyMtPrompt.isAutoDiscoverCandidate(f.name, f.length())
        }.map { LocalModelRef(it.name, it.length(), file = it) }
    }

    /**
     * 自动查找本机已有模型（按固定顺序，找到即用，绝不重复下载）：
     * 1. 上次使用的具体权重（文件路径或 SAF Uri）
     * 2. 用户固定目录（SAF tree Uri 授权目录）下的匹配权重
     * 3. App 固定默认目录 getExternalFilesDir("models") 与内部 filesDir/models
     * 4. 系统公共 Download（含 Download/HyMT）等可访问公共目录中的官方同名权重
     */
    suspend fun findExistingModel(context: Context): LocalModelRef? = withContext(Dispatchers.IO) {
        resolveRememberedRef(context)?.let { return@withContext it }

        getSavedTreeUri(context)?.let { tree ->
            findInTreeUri(context, tree)?.let { return@withContext it }
        }

        val fixedDirs = listOf(
            defaultModelDir(context),
            File(context.filesDir, "models")
        )
        for (dir in fixedDirs) {
            val list = scanDirectoryFiles(dir)
                .sortedWith(compareBy({ HyMtPrompt.autoDiscoverRank(it.displayName) }, { -it.sizeBytes }))
            list.firstOrNull()?.let { return@withContext it }
        }

        // 公共 Download 目录（部分 ROM 可直接路径访问；无权限时 listFiles 为 null 自动跳过）
        val publicDirs = mutableListOf<File>()
        try {
            publicDirs.add(File("/storage/emulated/0/Download/HyMT"))
            publicDirs.add(File("/storage/emulated/0/Download"))
            publicDirs.add(File("/storage/emulated/0/Documents"))
            publicDirs.add(File("/storage/emulated/0"))
        } catch (_: Throwable) {}
        try {
            context.getExternalFilesDir(null)?.let { publicDirs.add(File(it.parentFile, "")) }
        } catch (_: Throwable) {}

        for (dir in publicDirs.distinctBy { it.absolutePath }) {
            val list = scanDirectoryFiles(dir)
                .filter { HyMtPrompt.isAutoDiscoverCandidate(it.displayName, it.sizeBytes) }
                .sortedBy { HyMtPrompt.autoDiscoverRank(it.displayName) }
            list.firstOrNull()?.let { return@withContext it }
        }
        null
    }

    /** 固定默认目录中是否已有完整官方模型（下载前去重核心判断之一） */
    fun findOfficialInDefaultDir(context: Context): File? {
        val dir = defaultModelDir(context)
        for (name in HyMtPrompt.OFFICIAL_FILE_NAMES) {
            val f = File(dir, name)
            if (f.isFile && f.length() == HyMtPrompt.MODEL_SIZE_BYTES) return f
        }
        val main = File(dir, HyMtPrompt.MODEL_FILE_NAME)
        if (main.isFile && main.length() == HyMtPrompt.MODEL_SIZE_BYTES) return main
        return null
    }

    fun describeSearchScope(context: Context): String {
        val sb = StringBuilder()
        sb.append("• 固定目录：").append(defaultModelDir(context).absolutePath).append('\n')
        getSavedTreeDisplay(context)?.let { sb.append("• 已授权目录：").append(it).append('\n') }
        sb.append("• 系统 Download / Documents 目录中可读取的同名权重")
        return sb.toString()
    }

    private fun computeSha256(file: File, isCancelled: () -> Boolean): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                if (isCancelled()) throw DownloadCancelledException()
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 下载官方权重到固定默认目录（断点续传 + 大小与 SHA-256 校验 + 原子改名）。
     * 调用方需先在 IO 协程调用，并在下载前自行查重或传入 forceDownload=false 让内部再次查重。
     */
    suspend fun downloadOfficialModel(
        context: Context,
        onProgress: (downloadedBytes: Long, totalBytes: Long, speedBps: Double) -> Unit,
        isCancelled: () -> Boolean
    ): File = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        // 1. 固定目录已有完整官方模型直接返回，绝不重复下载
        findOfficialInDefaultDir(context)?.let { return@withContext it }

        val target = defaultModelFile(context)
        val part = File(defaultModelDir(context), "${HyMtPrompt.MODEL_FILE_NAME}.part")
        if (part.exists() && part.length() > HyMtPrompt.MODEL_SIZE_BYTES) part.delete()

        val urls = listOf(HyMtPrompt.DOWNLOAD_URL_MODELSCOPE, HyMtPrompt.DOWNLOAD_URL_HF)
        var lastError: Throwable? = null

        for ((index, urlStr) in urls.withIndex()) {
            if (isCancelled()) throw DownloadCancelledException()
            var conn: HttpURLConnection? = null
            try {
                val existing = if (part.exists()) part.length() else 0L
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "InkIndex-Android/1.2")
                    if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IOException("HTTP $code")
                }
                val resumed = code == 206 && existing > 0L
                val startBytes = if (resumed) existing else 0L
                val contentLen = conn.contentLengthLong
                val total = when {
                    contentLen > 0 && resumed -> contentLen + existing
                    contentLen > 0 -> contentLen
                    else -> HyMtPrompt.MODEL_SIZE_BYTES
                }
                val append = resumed
                FileOutputStream(part, append).use { out ->
                    conn.inputStream.use { input ->
                        val buf = ByteArray(256 * 1024)
                        var downloaded = startBytes
                        var lastReport = SystemClock.elapsedRealtime()
                        var windowStart = lastReport
                        var windowBytes = 0L
                        var speedBps = 0.0
                        while (true) {
                            if (isCancelled()) throw DownloadCancelledException()
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            windowBytes += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastReport >= 200L) {
                                val dt = ((now - windowStart).coerceAtLeast(1L)) / 1000.0
                                val instSpeed = windowBytes / dt
                                speedBps = if (speedBps <= 0.0) instSpeed else speedBps * 0.5 + instSpeed * 0.5
                                onProgress(downloaded, total, speedBps)
                                lastReport = now
                                windowStart = now
                                windowBytes = 0L
                            }
                        }
                        out.fd.sync()
                        onProgress(downloaded, total, speedBps)
                    }
                }

                val finalSize = part.length()
                if (finalSize != HyMtPrompt.MODEL_SIZE_BYTES) {
                    // 若是大小不符且非取消，删除不完整文件防止下次误续传（跨源差异时重下）
                    if (part.length() > HyMtPrompt.MODEL_SIZE_BYTES || index == urls.lastIndex) {
                        // 保留文件便于诊断或重下，但小于预期且是最后一源时抛明确异常
                    }
                    throw IOException("下载大小不完整（当前 $finalSize 字节，应为 ${HyMtPrompt.MODEL_SIZE_BYTES} 字节），请重试续传")
                }

                // SHA-256 完整性校验（后台线程，约 1 秒）
                val sha = computeSha256(part, isCancelled)
                if (!sha.equals(HyMtPrompt.MODEL_SHA256, ignoreCase = true)) {
                    part.delete()
                    throw IOException("权重文件校验和不匹配（文件可能损坏），已清除损坏文件，请重新下载")
                }

                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    throw IOException("无法将下载文件保存到目标目录")
                }
                return@withContext target
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                lastError = t
                // 切换到下一个备用下载源前若是网络/HTTP 错误可继续；大小不符则直接报出
                if (t is IOException && t.message?.contains("下载大小不完整") == true && index == urls.lastIndex) {
                    throw t
                }
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        throw IOException(lastError?.message ?: "模型下载失败，请检查网络连接后重试")
    }

    /**
     * 将 SAF Uri 权重导入到 App 固定目录（当系统目录权限导致直接 mmap 打开失败时的自动回退）。
     * - 若固定目录中已有同名且同大小的完整文件，直接复用不重复写入；
     * - 先写 .import.part 临时文件完成后原子 rename，进度实时回调。
     */
    suspend fun importUriToDefaultDir(
        context: Context,
        uri: Uri,
        displayName: String,
        onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit,
        isCancelled: () -> Boolean
    ): File = withContext(Dispatchers.IO) {
        val dir = defaultModelDir(context)
        val safeName = if (displayName.endsWith(".gguf", true)) displayName else "$displayName.gguf"
        val dest = File(dir, safeName)
        val (qName, qSize) = queryUriMeta(context, uri)
        val expectedSize = if (qSize > 0L) qSize else {
            try { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L }
            catch (_: Throwable) { -1L }
        }
        if (dest.isFile && dest.length() >= MIN_VALID_GGUF_BYTES && (expectedSize <= 0L || dest.length() == expectedSize)) {
            return@withContext dest
        }

        val part = File(dir, "$safeName.import.part")
        if (part.exists()) part.delete()
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("无法读取所选权重文件")
        input.use { ins ->
            FileOutputStream(part).use { out ->
                val buf = ByteArray(512 * 1024)
                var copied = 0L
                var lastReport = SystemClock.elapsedRealtime()
                while (true) {
                    if (isCancelled()) throw DownloadCancelledException()
                    coroutineContext.ensureActive()
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReport >= 200L) {
                        onProgress(copied, if (expectedSize > 0L) expectedSize else copied)
                        lastReport = now
                    }
                }
                out.fd.sync()
                onProgress(copied, if (expectedSize > 0L) expectedSize else copied)
            }
        }
        if (part.length() < MIN_VALID_GGUF_BYTES) {
            part.delete()
            throw IOException("所选文件内容不完整，不是有效的 GGUF 权重")
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("导入保存到固定目录失败")
        dest
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "未知大小"
        val mb = bytes / 1024.0 / 1024.0
        return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(java.util.Locale.US, "%.1f MB", mb)
    }
}
