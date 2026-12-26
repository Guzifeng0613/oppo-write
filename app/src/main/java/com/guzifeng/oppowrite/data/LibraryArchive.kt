package com.guzifeng.oppowrite.data

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** ZIP contains only portable library data. Never unzip a supplied name into the file system. */
internal object LibraryArchive {
    const val MIME = "application/zip"
    private const val FORMAT = "InkIndex.Library"
    private const val VERSION = 2
    private const val MANIFEST = "manifest.json"
    private const val RECORDS = "library.ndjson"
    private const val MAX_MANIFEST = 12 * 1024 * 1024
    private const val MAX_FILES = 50_000
    private const val MAX_SIZE = 64L * 1024 * 1024 * 1024
    private val paper = Regex("papers/[a-f0-9]{64}[.]pdf")
    private val image = Regex("images/[1-9][0-9]*[.]jpg")
    private val attachment = Regex("attachments/[a-f0-9]{64}[.]bin")

    internal val lock = Any()

    data class Summary(val papers: Int, val notes: Int, val images: Int)

    private fun summary(counts: JSONObject, files: Set<String>) =
        Summary(counts.getInt("documents"), counts.getInt("ink_index"), files.count { image.matches(it) })

    private fun validName(name: String) = name == RECORDS || paper.matches(name) || image.matches(name) || attachment.matches(name)

    private fun copy(input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
            require(total <= limit) { "备份大小超过限制" }
            digest?.update(buffer, 0, count)
            output.write(buffer, 0, count)
        }
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    fun export(context: Context, uri: Uri): Summary {
        val output = requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选目录" }
        return output.use { write(context, it) }
    }

    fun write(context: Context, output: OutputStream, recovered: Map<String, File> = emptyMap()): Summary = synchronized(lock) {
        val rows = File.createTempFile("library-", ".ndjson", context.cacheDir)
        try {
            val files = linkedMapOf(RECORDS to rows)
            val counts = ArchiveRecords.write(IndexDatabase.get(context).writableDatabase, rows, files)
            require(files.size <= MAX_FILES)
            val manifest = JSONObject()
            var total = 0L
            ZipOutputStream(output.buffered(64 * 1024)).use { zip ->
                zip.setLevel(Deflater.BEST_SPEED)
                for ((path, original) in files) {
                    require(validName(path))
                    // A pre-restore checkpoint can reuse a verified copy of a missing content-addressed file.
                    // Image ordinals are local to each ZIP and must never be matched across backups.
                    val replacement = if (paper.matches(path) || attachment.matches(path)) recovered[path] else null
                    val file = if (replacement != null && (!original.isFile || original.length() == 0L))
                        replacement else original
                    require(file.isFile) { "缺少文献、附件或图片，无法生成完整备份" }
                    zip.putNextEntry(ZipEntry(path))
                    val hash = MessageDigest.getInstance("SHA-256")
                    val size = file.inputStream().use { copy(it, zip, MAX_SIZE - total, hash) }
                    val digest = hash.hex()
                    require(!paper.matches(path) || path == "papers/$digest.pdf") { "论文原文件已变更" }
                    require(!attachment.matches(path) || path == "attachments/$digest.bin") { "附件原文件已变更" }
                    manifest.put(path, JSONObject().put("size", size).put("sha256", digest))
                    total += size
                    zip.closeEntry()
                }
                val bytes = JSONObject().put("format", FORMAT).put("version", VERSION)
                    .put("createdAt", System.currentTimeMillis()).put("records", counts).put("files", manifest)
                    .toString().toByteArray()
                require(bytes.size <= MAX_MANIFEST)
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(bytes)
                zip.closeEntry()
            }
            summary(counts, files.keys)
        } finally {
            rows.delete()
        }
    }

    fun restore(context: Context, uri: Uri): Summary {
        val local = File.createTempFile("restore-", ".zip", context.cacheDir)
        try {
            requireNotNull(context.contentResolver.openInputStream(uri)) { "无法读取备份" }.use { stream ->
                local.outputStream().use { copy(stream, it, minOf(MAX_SIZE, local.usableSpace)) }
            }
            return restore(context, local)
        } finally {
            local.delete()
        }
    }

    private fun stage(context: Context, source: File, rows: File, files: MutableMap<String, File>): JSONObject {
        ZipFile(source).use { zip ->
            require(zip.size() in 2..MAX_FILES + 1)
            val names = zip.entries().asSequence().map { it.name }.toSet()
            require(names.size == zip.size() && RECORDS in names && MANIFEST in names) { "备份目录不完整" }
            val header = zip.getEntry(MANIFEST)!!
            require(header.size in 1..MAX_MANIFEST.toLong())
            val manifest = zip.getInputStream(header).use { input ->
                val bytes = java.io.ByteArrayOutputStream()
                copy(input, bytes, MAX_MANIFEST.toLong())
                JSONObject(bytes.toString("UTF-8"))
            }
            require(manifest.getString("format") == FORMAT && manifest.getInt("version") in 1..VERSION) { "不支持的备份版本" }
            val descriptors = manifest.getJSONObject("files")
            require(descriptors.keys().asSequence().toSet() == names - MANIFEST)
            var space = minOf(context.filesDir.usableSpace, MAX_SIZE)
            for (name in names - MANIFEST) {
                require(validName(name)) { "备份包含未知文件" }
                val entry = zip.getEntry(name)!!
                val descriptor = descriptors.getJSONObject(name)
                require(entry.size >= 0 && entry.size == descriptor.getLong("size")) { "备份文件大小异常" }
                require(entry.size <= space) { "可用空间不足，无法还原文库" }
                space -= entry.size
                val file = if (name == RECORDS) rows else {
                    val pdf = paper.matches(name)
                    val (directory, suffix) = when {
                        pdf -> "imported_pdfs" to ".pdf"
                        attachment.matches(name) -> "attachments" to ".bin"
                        else -> "note_images" to ".jpg"
                    }
                    val folder = File(context.filesDir, directory).apply { mkdirs() }
                    File.createTempFile("restored-", suffix, folder).also { files[name] = it }
                }
                val hash = MessageDigest.getInstance("SHA-256")
                val size = zip.getInputStream(entry).use { input ->
                    file.outputStream().use { output -> copy(input, output, entry.size, hash) }
                }
                val digest = hash.hex()
                require(size == entry.size && digest == descriptor.getString("sha256") &&
                    (!attachment.matches(name) || name == "attachments/$digest.bin") &&
                    (!paper.matches(name) || name == "papers/$digest.pdf")) { "备份文件校验失败" }
            }
            return manifest.getJSONObject("records")
        }
    }

    /** Every file gets a fresh path. Only the transaction publishes them to the reader. */
    fun restore(context: Context, source: File): Summary = synchronized(lock) {
        val rows = File.createTempFile("library-", ".ndjson", context.cacheDir)
        val staged = linkedMapOf<String, File>()
        var committed = false
        try {
            val counts = stage(context, source, rows, staged)
            val result = summary(counts, staged.keys)
            LibrarySnapshots.checkpoint(context, staged)
            val oldFiles = ArchiveRecords.replace(IndexDatabase.get(context).writableDatabase, rows, staged, counts)
            committed = true
            runCatching { context.removeOrphans(oldFiles) }
            result
        } finally {
            rows.delete()
            if (!committed) staged.values.forEach { it.delete() }
        }
    }
}
