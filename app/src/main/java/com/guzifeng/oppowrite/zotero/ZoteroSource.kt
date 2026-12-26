package com.guzifeng.oppowrite.zotero

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private const val GIB = 1024L * 1024 * 1024
private const val MAX_ENTRIES = 150_000

/** Only read siblings under the selected RDF directory. Never resolve URLs or file: URIs on the device. */
internal class ZoteroSource private constructor(
    private val document: () -> InputStream,
    private val lookup: (String) -> InputStream?
) {
    private var remainingBytes = 24 * GIB

    fun read(): ZoteroBatch = document().buffered().use { stream ->
        ZoteroRdf.read(object : FilterInputStream(stream) {
            private var bytes = 0L
            private fun tracked(n: Int) {
                if (n > 0) bytes += n
                require(bytes <= 96L * 1024 * 1024) { "RDF 超过 96 MB，请按目录分批导出" }
            }
            override fun read(): Int = super.read().also { if (it != -1) tracked(1) }
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also(::tracked)
        })
    }

    fun copy(path: String, target: File, image: Boolean = false): Boolean {
        val name = relative(path) ?: return false
        val source = lookup(name) ?: return false
        val bytes = source.use { it.copyBounded(target, minOf(remainingBytes, if (image) 48L * 1024 * 1024 else 4 * GIB)) }
        remainingBytes -= bytes
        return bytes != 0L
    }

    companion object {
        /** Old exports sometimes have absolute file: paths. Retain only the path from files/ onwards. */
        internal fun relative(raw: String): String? {
            if (raw.length !in 1..4096) return null
            var path = Uri.decode(raw.trim()).replace('\\', '/').removePrefix("./")
            if (path.startsWith("file:", true) || path.startsWith('/') || path.getOrNull(1) == ':') {
                val anchor = path.lastIndexOf("/files/", ignoreCase = true)
                if (anchor < 0) return null
                path = path.substring(anchor + 1)
            }
            return path.takeIf { safeSegments(it) }
        }

        private fun safeSegments(path: String): Boolean {
            if (path.length !in 1..4096 || ':' in path || path.any { it.isISOControl() }) return false
            val parts = path.split('/')
            return parts.size <= 32 && parts.all { it.isNotBlank() && it != "." && it != ".." }
        }

        private fun InputStream.copyBounded(file: File, limit: Long): Long {
            var bytes = 0L
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = read(buffer)
                    if (count < 0) break
                    bytes += count
                    require(bytes <= limit) { "附件或导出包过大，请按目录分批导出" }
                    output.write(buffer, 0, count)
                }
            }
            return bytes
        }

        fun <T> fromUri(context: Context, uri: Uri, tree: Boolean, action: (ZoteroSource) -> T): T {
            val resolver = context.contentResolver
            if (tree) return action(fromTree(resolver, uri))
            // ZipFile needs random access. A content provider may supply a pipe, not a seekable FD.
            val file = File.createTempFile("zotero-", ".source", context.cacheDir)
            try {
                checkNotNull(resolver.openInputStream(uri)) { "无法打开文件" }.use { it.copyBounded(file, 16 * GIB) }
                return fromFile(file, action)
            } finally {
                file.delete()
            }
        }

        fun <T> fromFile(file: File, action: (ZoteroSource) -> T): T {
            val zipped = file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
            if (!zipped) return action(ZoteroSource({ file.inputStream() }) { null })
            return ZipFile(file).use { zip ->
                require(zip.size() <= MAX_ENTRIES) { "ZIP 文件数量过多" }
                val entries = HashMap<String, ZipEntry>()
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/').removePrefix("./")
                    if (name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith("._")) continue
                    require(safeSegments(name) && entries.put(name, entry) == null) { "ZIP 包含不安全或重复的路径" }
                }
                val names = entries.keys.filter { it.endsWith(".rdf", true) }
                    .groupBy { it.count { ch -> ch == '/' } }.minByOrNull { it.key }?.value.orEmpty()
                val rdf = names.singleOrNull() ?: error("请选择只含一份 Zotero RDF 和对应 files 目录的 ZIP")
                val prefix = rdf.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                action(ZoteroSource({ zip.getInputStream(entries.getValue(rdf)) }) { name ->
                    entries[prefix + name]?.let { zip.getInputStream(it) }
                })
            }
        }

        private data class Child(val id: String, val dir: Boolean)

        private fun fromTree(resolver: ContentResolver, tree: Uri): ZoteroSource {
            val root = DocumentsContract.getTreeDocumentId(tree)
            val folders = mutableMapOf<String, Map<String, Child>>()
            var count = 0
            fun children(id: String) = folders.getOrPut(id) {
                val result = mutableMapOf<String, Child>()
                val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
                val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
                checkNotNull(resolver.query(uri, columns, null, null, null)) { "无法读取所选目录" }.use { c ->
                    while (c.moveToNext()) {
                        require(++count <= MAX_ENTRIES) { "目录内文件过多" }
                        val name = c.getString(0) ?: continue
                        if ('/' !in name && !name.startsWith("._"))
                            result[name] = Child(c.getString(1), c.getString(2) == Document.MIME_TYPE_DIR)
                    }
                }
                result
            }
            val rdf = children(root).filter { (name, child) -> !child.dir && name.endsWith(".rdf", true) }
                .values.singleOrNull() ?: error("请选择直接包含一份 .rdf 文件和 files 目录的 Zotero 导出文件夹")
            fun open(child: Child) = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, child.id))
            return ZoteroSource({ checkNotNull(open(rdf)) { "无法读取 RDF 文件" } }) lookup@{ name ->
                var child = Child(root, true)
                for (part in name.split('/')) {
                    if (!child.dir) return@lookup null
                    child = children(child.id)[part] ?: return@lookup null
                }
                if (child.dir) null else open(child)
            }
        }
    }
}
