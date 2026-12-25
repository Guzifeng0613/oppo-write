package com.guzifeng.oppowrite.gpu

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 骁龙 GPU Turnip 驱动商店与本地安装管理器（多槽位并存 + 官方 SHA-256 强校验 + ELF 合法性校验 + 原子替换）。
 *
 * 存储目录：context.filesDir/gpu_drivers/<asset.key>/
 *   - libvulkan_driver.so
 *   - icd.json （标准 Vulkan ICD manifest，指向上述 .so）
 *   - meta.json
 */
object GpuDriverStore {

    private const val PREF_NAME = "inkindex_gpu_drivers"
    private const val KEY_ACTIVE = "active_driver_key"
    private const val KEY_BLOCKED_SHAS = "blocked_so_sha256_set"
    private const val KEY_PENDING_PROBE = "pending_probe_sha256"
    private const val KEY_CATALOG_ETAG = "catalog_etag"

    private const val CACHE_MANIFEST_FILE = "inkindex_drivers_catalog.json"
    private const val CACHE_TTL_MS = 10L * 60L * 1000L

    private val SO_FILE_NAME = "libvulkan_driver.so"
    private val META_FILE_NAME = "meta.json"
    private val ICD_FILE_NAME = "icd.json"

    interface ProgressListener {
        suspend fun onStage(stage: String, percent: Int)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun rootDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "gpu_drivers")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /* ======================== 内置离线驱动包 ======================== */

    fun listBundledAssets(context: Context): List<DriverAsset> {
        return try {
            val txt = context.applicationContext.assets.open("drivers/bundled_manifest.json")
                .bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            DriverCatalogLogic.parseBundledManifest(txt)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /* ======================== 在线驱动目录（缓存 + 镜像故障转移） ======================== */

    private fun manifestCandidateUrls(): List<String> {
        val direct = DriverCatalogLogic.ONLINE_MANIFEST_URL
        return listOf(
            direct,
            "https://ghfast.top/$direct",
            "https://gh-proxy.com/$direct"
        )
    }

    private fun assetCandidateUrls(originalUrl: String): List<String> {
        val out = LinkedHashSet<String>()
        // 先尝试国内公共加速镜像（海外直连可能超时），同时保留直连最终兜底；镜像只负责传输，哈希由官方 SHA-256 强校验
        out.add("https://ghfast.top/$originalUrl")
        out.add(originalUrl)
        out.add("https://gh-proxy.com/$originalUrl")
        return out.toList()
    }

    suspend fun fetchOnlineCatalog(
        context: Context,
        forceRefresh: Boolean = false
    ): Pair<DriverCatalogLogic.OnlineCatalog, Boolean> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val cacheFile = File(app.cacheDir, CACHE_MANIFEST_FILE)
        val now = System.currentTimeMillis()
        val cacheFresh = cacheFile.isFile && (now - cacheFile.lastModified()) < CACHE_TTL_MS

        if (!forceRefresh && cacheFresh) {
            runCatching {
                val txt = cacheFile.readText(StandardCharsets.UTF_8)
                val cat = DriverCatalogLogic.parseOnlineCatalog(txt)
                GpuDeviceProbe.latestDeviceRules = cat.rules
                return@withContext Pair(cat, true)
            }
        }

        var lastError: Exception? = null
        for (urlStr in manifestCandidateUrls()) {
            try {
                val body = httpGetText(urlStr, timeoutConnect = 12000, timeoutRead = 18000)
                val cat = DriverCatalogLogic.parseOnlineCatalog(body)
                GpuDeviceProbe.latestDeviceRules = cat.rules
                writeTextAtomic(cacheFile, body)
                return@withContext Pair(cat, true)
            } catch (e: Exception) {
                lastError = e
            }
        }

        // 网络全失败 -> 尝试过期缓存兜底
        if (cacheFile.isFile) {
            runCatching {
                val cat = DriverCatalogLogic.parseOnlineCatalog(cacheFile.readText(StandardCharsets.UTF_8))
                GpuDeviceProbe.latestDeviceRules = cat.rules
                return@withContext Pair(cat, false)
            }
        }
        throw (lastError ?: IOException("无法连接驱动目录服务器"))
    }

    private fun httpGetText(urlStr: String, timeoutConnect: Int, timeoutRead: Int): String {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeoutConnect
            conn.readTimeout = timeoutRead
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json, */*;q=0.8")
            conn.setRequestProperty("User-Agent", "InkIndex-GpuStore/1.0")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code ($urlStr)")
            val ins = conn.inputStream
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var total = 0
            ins.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > DriverCatalogLogic.MAX_CATALOG_CHARS * 2) throw IOException("清单过大")
                    bos.write(buf, 0, n)
                }
            }
            return bos.toString(StandardCharsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }

    /* ======================== 下载与安装 ======================== */

    suspend fun installFromAsset(
        context: Context,
        asset: DriverAsset,
        progress: ProgressListener
    ): InstalledDriver = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (asset.isBundled) installBundledInternal(app, asset, progress)
        else installOnlineInternal(app, asset, progress)
    }

    /** 带分块回调的下载（内部回调同步调用挂起阶段更新，保证 UI 实时进度）。 */
    private suspend fun downloadUrlToFileSuspend(
        urlStr: String,
        dst: File,
        expectedSize: Long,
        progress: ProgressListener
    ) {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 12000
            conn.readTimeout = 45000
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "InkIndex-GpuStore/1.0")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val contentLen = conn.contentLengthLong
            val denom = if (expectedSize > 0) expectedSize else if (contentLen > 0) contentLen else 1L
            conn.inputStream.use { ins ->
                FileOutputStream(dst).use { fos ->
                    val buf = ByteArray(32768)
                    var done = 0L
                    var lastPct = 4
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > DriverCatalogLogic.MAX_ZIP_BYTES) throw IOException("驱动包超过 64MB 安全上限")
                        fos.write(buf, 0, n)
                        val pct = if (denom > 0) (5 + (done * 78L / denom).toInt()).coerceIn(5, 83) else 40
                        if (pct >= lastPct + 2) {
                            lastPct = pct
                            val srcLabel = if (urlStr.contains("github.com") && !urlStr.contains("gh")) "GitHub 直连" else "加速镜像"
                            progress.onStage("正在下载 ${DriverCatalogLogic.formatSize(done)} / ${DriverCatalogLogic.formatSize(denom)}（$srcLabel）…", pct)
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 内置离线包私有安装实现（终端节点，绝不调用任何公开安装入口，杜绝互相递归）。
     * 流程：复制 assets zip 到临时文件 -> 大小与 SHA-256 校验 -> 解压提交落盘。
     */
    private suspend fun installBundledInternal(
        app: Context,
        asset: DriverAsset,
        progress: ProgressListener
    ): InstalledDriver {
        val relPath = asset.bundledAssetPath.trim()
        if (relPath.isEmpty() || !relPath.startsWith("drivers/") || relPath.contains("..")) {
            throw IOException("内置驱动包路径无效：$relPath")
        }
        val tmpZip = File(app.cacheDir, "gpu_asset_${DriverCatalogLogic.sanitizeKey(asset.key)}_${System.nanoTime()}.zip.part")
        try {
            progress.onStage("正在读取内置驱动包（无需网络）…", 6)
            val totalExpected = asset.size
            app.assets.open(relPath).use { ins ->
                FileOutputStream(tmpZip).use { fos ->
                    val buf = ByteArray(65536)
                    var done = 0L
                    var lastPct = 6
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > DriverCatalogLogic.MAX_ZIP_BYTES) throw IOException("内置驱动包大小异常")
                        fos.write(buf, 0, n)
                        val pct = if (totalExpected > 0) (6 + (done * 44L / totalExpected).toInt()).coerceIn(6, 50) else 30
                        if (pct > lastPct) {
                            lastPct = pct
                            progress.onStage("正在读取内置驱动包 ${DriverCatalogLogic.formatSize(done)}…", pct)
                        }
                    }
                    fos.fd.sync()
                    if (totalExpected > 0 && done != totalExpected) {
                        throw IOException("内置驱动包不完整（期望 $totalExpected 字节，实读 $done 字节）")
                    }
                }
            }
            progress.onStage("正在校验 SHA-256 完整性…", 60)
            val expectedSha = DriverCatalogLogic.normalizeSha(asset.sha256)
            if (expectedSha.length == 64) {
                val actualSha = DriverCatalogLogic.sha256File(tmpZip)
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    throw IOException("内置驱动包 SHA-256 不匹配，安装已中止以保护设备")
                }
            }
            progress.onStage("正在解压驱动库…", 75)
            return commitZipToStore(app, tmpZip, asset, progress)
        } finally {
            tmpZip.delete()
        }
    }

    /** 在线包私有下载安装实现（终端分支，绝不回调公开入口）。 */
    private suspend fun installOnlineInternal(
        app: Context,
        asset: DriverAsset,
        progress: ProgressListener
    ): InstalledDriver {
        val expectedSha = DriverCatalogLogic.normalizeSha(asset.sha256)
        require(expectedSha.length == 64) { "驱动资产缺少官方 SHA-256，拒绝安装" }
        val tmpZip = File(app.cacheDir, "gpu_dl_${asset.key}_${System.nanoTime()}.zip.part")
        try {
            val cands = assetCandidateUrls(asset.url)
            var lastErr: Exception? = null
            var ok = false
            for ((idx, u) in cands.withIndex()) {
                tmpZip.delete()
                try {
                    progress.onStage("连接下载源 ${idx + 1}/${cands.size}…", 3)
                    downloadUrlToFileSuspend(u, tmpZip, asset.size, progress)
                    if (!isZipHeader(tmpZip)) throw IOException("下载结果不是有效 ZIP 压缩包")
                    progress.onStage("正在执行 SHA-256 强校验…", 85)
                    val actual = DriverCatalogLogic.sha256File(tmpZip)
                    if (actual != expectedSha) throw IOException("SHA-256 不匹配（实际 ${actual.take(12)}…），已丢弃并切换下载源")
                    ok = true
                    break
                } catch (e: Exception) {
                    lastErr = e
                    tmpZip.delete()
                }
            }
            if (!ok) throw (lastErr ?: IOException("所有下载源均失败，请检查网络或稍后再试"))
            return commitZipToStore(app, tmpZip, asset, progress)
        } finally {
            tmpZip.delete()
        }
    }

    /** 统一公开入口：根据是否内置分发到各自私有终端实现（严禁与 installFromAsset 互调）。 */
    suspend fun installOnlineWithProgress(
        context: Context,
        asset: DriverAsset,
        progress: ProgressListener
    ): InstalledDriver = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (asset.isBundled) installBundledInternal(app, asset, progress)
        else installOnlineInternal(app, asset, progress)
    }

    private suspend fun commitZipToStore(
        app: Context,
        zipFile: File,
        asset: DriverAsset,
        progress: ProgressListener
    ): InstalledDriver {
        progress.onStage("正在解压并读取 meta.json 与驱动库…", 88)
        val (metaInfo, soBytes) = unpackZipSo(zipFile)
        val profile = GpuDeviceProbe.probe(app)
        return installSoBytesCore(
            soBytes = soBytes,
            asset = asset.copy(
                description = if (metaInfo.name.isNotEmpty()) asset.description else metaInfo.name
            ),
            labelName = metaInfo.name.ifEmpty { "${asset.variant} (${asset.tag})" },
            driverVersionLabel = metaInfo.driverVersion,
            rootDir = rootDir(app),
            hostPageSize = GpuDeviceProbe.hostPageSize(),
            isArm64 = profile.isArm64,
            onStage = { st, pct -> progress.onStage(st, pct) },
            onResetBreaker = { sha -> resetBreakerForSha(app, sha) }
        )
    }

    /** 纯 Kotlin + java.io 解压核心（无 Context 依赖，可在 JVM 单测中端到端运行）。 */
    fun unpackZipSo(zipFile: File): Pair<DriverCatalogLogic.ZipMetaInfo, ByteArray> {
        try {
            ZipFile(zipFile).use { zf ->
                val entries = ArrayList<String>()
                var metaEntryName: String? = null
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (!e.isDirectory) {
                        entries.add(e.name)
                        if (metaEntryName == null && DriverCatalogLogic.baseName(e.name.replace('\\', '/')).equals("meta.json", ignoreCase = true)) {
                            metaEntryName = e.name
                        }
                    }
                }
                var metaInfoTmp = DriverCatalogLogic.ZipMetaInfo("", "", "")
                if (metaEntryName != null) {
                    runCatching {
                        val txt = zf.getInputStream(zf.getEntry(metaEntryName)).use { ins ->
                            val bos = ByteArrayOutputStream()
                            val buf = ByteArray(4096)
                            var total = 0
                            while (true) {
                                val r = ins.read(buf)
                                if (r < 0) break
                                total += r
                                if (total > 65536) break
                                bos.write(buf, 0, r)
                            }
                            bos.toString(StandardCharsets.UTF_8.name())
                        }
                        metaInfoTmp = DriverCatalogLogic.parseZipMetaJson(txt)
                    }
                }
                val chosen = DriverCatalogLogic.chooseZipSoEntry(entries, metaInfoTmp.libraryName)
                    ?: throw IOException("驱动压缩包内未找到可识别的 Vulkan 驱动 .so 文件")
                val ze = zf.getEntry(chosen) ?: throw IOException("ZIP 条目不存在：$chosen")
                val soBytes = zf.getInputStream(ze).use { readAllBounded(it, DriverCatalogLogic.MAX_ZIP_BYTES) }
                return Pair(metaInfoTmp, soBytes)
            }
        } catch (ze: ZipException) {
            throw IOException("驱动 ZIP 包损坏或解压失败：${ze.message}", ze)
        }
    }

    private suspend fun installSoBytesInternal(
        app: Context,
        soBytes: ByteArray,
        asset: DriverAsset,
        labelName: String,
        driverVersionLabel: String,
        progress: ProgressListener
    ): InstalledDriver {
        val profile = GpuDeviceProbe.probe(app)
        return installSoBytesCore(
            soBytes = soBytes,
            asset = asset,
            labelName = labelName,
            driverVersionLabel = driverVersionLabel,
            rootDir = rootDir(app),
            hostPageSize = GpuDeviceProbe.hostPageSize(),
            isArm64 = profile.isArm64,
            onStage = { st, pct -> progress.onStage(st, pct) },
            onResetBreaker = { sha -> resetBreakerForSha(app, sha) }
        )
    }

    /**
     * 纯文件与 ELF 校验提交核心（无 Android Context 依赖，可在 JVM 单测中直接验证安装与覆盖安装全流程）。
     */
    suspend fun installSoBytesCore(
        soBytes: ByteArray,
        asset: DriverAsset,
        labelName: String,
        driverVersionLabel: String,
        rootDir: File,
        hostPageSize: Long,
        isArm64: Boolean,
        onStage: suspend (String, Int) -> Unit,
        onResetBreaker: (String) -> Unit
    ): InstalledDriver {
        onStage("正在校验 ARM64 ELF 架构与页对齐…", 93)
        val elfErr = DriverCatalogLogic.validateHostElf(
            bytes = soBytes,
            hostPageSize = hostPageSize,
            requireArm64 = isArm64
        )
        if (elfErr != null) throw IOException(elfErr)

        val realSha = DriverCatalogLogic.sha256Hex(soBytes)
        val safeKey = DriverCatalogLogic.sanitizeKey(asset.key.ifEmpty { "drv_$realSha" })
        if (!rootDir.exists() && !rootDir.mkdirs()) throw IOException("无法创建驱动存储根目录")
        val destDir = File(rootDir, safeKey)
        val stageDir = File(rootDir, ".stage_${safeKey}_${System.nanoTime()}")
        val backupDir = File(rootDir, ".bak_${safeKey}_${System.nanoTime()}")
        if (!stageDir.mkdirs()) throw IOException("无法创建安装暂存目录")

        var movedBackup = false
        try {
            val stageSo = File(stageDir, SO_FILE_NAME)
            writeBytesAtomic(stageSo, soBytes)
            stageSo.setReadable(true, true)
            stageSo.setWritable(false, true)

            val finalSoPath = File(destDir, SO_FILE_NAME).absolutePath
            val stageIcd = File(stageDir, ICD_FILE_NAME)
            writeTextAtomic(stageIcd, buildIcdJson(finalSoPath))
            writeTextAtomic(File(stageDir, "ink_loader_manifest.json"), buildLoaderManifestJson(finalSoPath, soBytes))

            val finalMetaObj = asset.toMetaJson().apply {
                put("key", safeKey)
                put("realSoSha256", realSha)
                put("labelName", labelName)
                put("driverVersionLabel", driverVersionLabel)
                put("installedAtMs", System.currentTimeMillis())
                put("probeVerified", false)
                put("probeDeviceName", "")
                put("probeApiVersion", "")
                put("probeSummary", "")
            }
            writeTextAtomic(File(stageDir, META_FILE_NAME), finalMetaObj.toString(2))

            onStage("正在原子提交到驱动目录…", 98)
            if (destDir.exists()) {
                movedBackup = destDir.renameTo(backupDir)
            }
            if (!stageDir.renameTo(destDir)) {
                if (movedBackup) backupDir.renameTo(destDir)
                throw IOException("驱动目录原子重命名失败")
            }
            if (movedBackup) backupDir.deleteRecursively()
            onResetBreaker(realSha)
            onStage("安装完成！", 100)

            return readInstalledFromDir(destDir) ?: throw IOException("安装后读取元数据失败")
        } finally {
            if (stageDir.exists()) stageDir.deleteRecursively()
        }
    }

    /** 从本地 SAF Uri 导入 AdrenoTools .zip 或单个 .so 文件。 */
    suspend fun importLocalUri(
        context: Context,
        uri: Uri,
        displayName: String?,
        progress: ProgressListener
    ): InstalledDriver = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val tmpFile = File(app.cacheDir, "import_gpu_${System.nanoTime()}.tmp")
        try {
            progress.onStage("正在读取本地驱动文件…", 10)
            val ins = app.contentResolver.openInputStream(uri) ?: throw IOException("无法打开所选文件")
            val sha = copyStreamSha256({ ins }, tmpFile, DriverCatalogLogic.MAX_ZIP_BYTES) { _, _ -> }
            val head = ByteArray(4)
            FileInputStream(tmpFile).use { it.read(head) }
            val nameHint = displayName ?: tmpFile.name
            val label = nameHint.substringBeforeLast('.').ifBlank { "本地导入驱动" }
            val localKey = DriverCatalogLogic.sanitizeKey("local_${sha.take(12)}")
            val asset = DriverAsset(
                key = localKey,
                variant = "本地导入",
                slug = "local",
                name = nameHint,
                url = uri.toString(),
                sha256 = sha,
                size = tmpFile.length(),
                tag = "local",
                date = "",
                isBundled = false,
                bundledAssetPath = "",
                description = "用户本地导入：$nameHint"
            )
            if (isZipHeader(tmpFile)) {
                commitZipToStore(app, tmpFile, asset, progress)
            } else {
                val bytes = tmpFile.readBytes()
                installSoBytesInternal(app, bytes, asset, label, "自定义", progress)
            }
        } finally {
            tmpFile.delete()
        }
    }

    private fun buildLoaderManifestJson(absSoPath: String, soBytes: ByteArray): String {
        // 读取 ELF 动态字符串表前 512KB 作为近似判断（仅作元数据提示，真实判断由 dlopen+dlsym 在隔离子进程完成）
        val hasGipaExport = findAscii(soBytes, "vk_icdGetInstanceProcAddr")
        val hasHmi = findAscii(soBytes, "HMI")
        val entryKind = if (hasGipaExport) "icd_gipa" else if (hasHmi) "hwvulkan_hmi" else "unknown"
        val safe = absSoPath.replace("\\", "\\\\").replace("\"", "\\\"")
        return "{\n  \"schema\": \"inkindex-gpu-driver-v1\",\n  \"library_path\": \"$safe\",\n  \"entry_kind_hint\": \"$entryKind\",\n  \"hal_module_id\": \"vk0\"\n}\n"
    }

    private fun findAscii(data: ByteArray, needle: String): Boolean {
        val n = needle.toByteArray(StandardCharsets.US_ASCII)
        if (n.isEmpty() || data.size < n.size) return false
        outer@ for (i in 0..data.size - n.size) {
            for (j in n.indices) if (data[i + j] != n[j]) continue@outer
            return true
        }
        return false
    }

    private fun buildIcdJson(absSoPath: String): String {
        val safe = absSoPath.replace("\\", "\\\\").replace("\"", "\\\"")
        return "{\n  \"file_format_version\": \"1.0.0\",\n  \"ICD\": {\n    \"library_path\": \"$safe\",\n    \"api_version\": \"1.1.0\"\n  }\n}\n"
    }

    /* ======================== 查询、切换、删除与持久化元数据 ======================== */

    fun listInstalled(context: Context): List<InstalledDriver> {
        val root = rootDir(context)
        val dirs = root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") } ?: emptyArray()
        return dirs.mapNotNull { readInstalledFromDir(it) }
            .sortedByDescending { it.installedAtMs }
    }

    fun getInstalledByKey(context: Context, key: String): InstalledDriver? {
        if (key.isBlank()) return null
        val safe = DriverCatalogLogic.sanitizeKey(key)
        return readInstalledFromDir(File(rootDir(context), safe))
    }

    private fun readInstalledFromDir(dir: File): InstalledDriver? {
        try {
            val metaFile = File(dir, META_FILE_NAME)
            val soFile = File(dir, SO_FILE_NAME)
            val icdFile = File(dir, ICD_FILE_NAME)
            if (!metaFile.isFile || !soFile.isFile) return null
            val o = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
            val asset = DriverAsset.fromMetaJson(o)
            return InstalledDriver(
                key = o.optString("key", dir.name),
                asset = asset.copy(key = o.optString("key", dir.name)),
                dirPath = dir.absolutePath,
                soPath = soFile.absolutePath,
                icdJsonPath = icdFile.absolutePath,
                realSha256 = o.optString("realSoSha256", "").ifEmpty { DriverCatalogLogic.sha256File(soFile) },
                metaDriverName = o.optString("labelName", asset.name),
                metaDriverVersion = o.optString("driverVersionLabel", ""),
                installedAtMs = o.optLong("installedAtMs", dir.lastModified()),
                probeVerified = o.optBoolean("probeVerified", false),
                probeDeviceName = o.optString("probeDeviceName", ""),
                probeApiVersion = o.optString("probeApiVersion", ""),
                probeSummary = o.optString("probeSummary", "")
            )
        } catch (_: Throwable) {
            return null
        }
    }

    fun updateProbeResult(context: Context, key: String, verified: Boolean, deviceName: String, apiVersion: String, summary: String) {
        val dir = File(rootDir(context), DriverCatalogLogic.sanitizeKey(key))
        val metaFile = File(dir, META_FILE_NAME)
        if (!metaFile.isFile) return
        runCatching {
            val o = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
            o.put("probeVerified", verified)
            o.put("probeDeviceName", deviceName)
            o.put("probeApiVersion", apiVersion)
            o.put("probeSummary", summary)
            writeTextAtomic(metaFile, o.toString(2))
        }
    }

    fun getActiveKey(context: Context): String = prefs(context).getString(KEY_ACTIVE, "") ?: ""

    fun setActiveKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_ACTIVE, key).commit()
    }

    fun getActiveDriver(context: Context): InstalledDriver? {
        val k = getActiveKey(context)
        if (k.isBlank()) return null
        val d = getInstalledByKey(context, k)
        if (d == null) setActiveKey(context, "")
        return d
    }

    fun deleteInstalled(context: Context, key: String) {
        if (getActiveKey(context) == key) setActiveKey(context, "")
        val dir = File(rootDir(context), DriverCatalogLogic.sanitizeKey(key))
        if (dir.exists()) dir.deleteRecursively()
    }

    /** 一键删除所有本地安装目录中的驱动并恢复原厂（供清理测试用）。 */
    fun deleteAllInstalled(context: Context) {
        setActiveKey(context, "")
        val root = rootDir(context)
        root.listFiles()?.forEach { if (it.isDirectory) it.deleteRecursively() }
    }

    /* ======================== 崩溃/失败熔断保护 ======================== */

    fun isBlockedSha(context: Context, sha: String): Boolean {
        if (sha.isBlank()) return false
        val set = prefs(context).getStringSet(KEY_BLOCKED_SHAS, emptySet()) ?: emptySet()
        return sha in set
    }

    fun markBlockedSha(context: Context, sha: String) {
        if (sha.isBlank()) return
        val cur = HashSet(prefs(context).getStringSet(KEY_BLOCKED_SHAS, emptySet()) ?: emptySet())
        cur.add(sha)
        prefs(context).edit().putStringSet(KEY_BLOCKED_SHAS, cur).apply()
    }

    fun resetBreakerForSha(context: Context, sha: String) {
        val cur = HashSet(prefs(context).getStringSet(KEY_BLOCKED_SHAS, emptySet()) ?: emptySet())
        if (cur.remove(sha)) prefs(context).edit().putStringSet(KEY_BLOCKED_SHAS, cur).apply()
        clearPendingProbeSha(context)
    }

    fun clearAllBlocked(context: Context) {
        prefs(context).edit().putStringSet(KEY_BLOCKED_SHAS, emptySet()).apply()
        clearPendingProbeSha(context)
    }

    fun setPendingProbeSha(context: Context, sha: String) {
        prefs(context).edit().putString(KEY_PENDING_PROBE, sha).commit()
    }

    fun getPendingProbeSha(context: Context): String =
        prefs(context).getString(KEY_PENDING_PROBE, "") ?: ""

    fun clearPendingProbeSha(context: Context) {
        prefs(context).edit().remove(KEY_PENDING_PROBE).commit()
    }

    /* ======================== 文件与流工具 ======================== */

    private fun copyStreamSha256(
        opener: () -> InputStream,
        dst: File,
        maxBytes: Long,
        onBytes: (Long, Long) -> Unit
    ): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var total = 0L
        opener().use { ins ->
            FileOutputStream(dst).use { fos ->
                val buf = ByteArray(32768)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("文件超过 64MB 安全上限")
                    md.update(buf, 0, n)
                    fos.write(buf, 0, n)
                    onBytes(total, maxBytes)
                }
            }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xff) }
    }

    private fun downloadUrlToFile(urlStr: String, dst: File, expectedSize: Long, cb: (Long, Long) -> Unit) {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 12000
            conn.readTimeout = 45000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "InkIndex-GpuStore/1.0")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.use { ins ->
                FileOutputStream(dst).use { fos ->
                    val buf = ByteArray(32768)
                    var done = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > DriverCatalogLogic.MAX_ZIP_BYTES) throw IOException("超过 64MB 上限")
                        fos.write(buf, 0, n)
                        cb(done, expectedSize)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun readAllBounded(ins: InputStream, maxBytes: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(65536)
        var total = 0L
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("文件超过大小安全上限")
            bos.write(buf, 0, n)
        }
        return bos.toByteArray()
    }

    private fun isZipHeader(f: File): Boolean {
        if (!f.isFile || f.length() < 4) return false
        val h = ByteArray(4)
        FileInputStream(f).use { if (it.read(h) < 4) return false }
        return h[0] == 'P'.code.toByte() && h[1] == 'K'.code.toByte()
    }

    private fun writeBytesAtomic(dst: File, data: ByteArray) {
        if (dst.parentFile?.exists() != true) dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, ".${dst.name}.${System.nanoTime()}.part")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(data)
                fos.fd.sync()
            }
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun writeTextAtomic(dst: File, text: String) =
        writeBytesAtomic(dst, text.toByteArray(StandardCharsets.UTF_8))

    private fun shortHost(url: String): String {
        return try {
            URL(url).host ?: url.take(24)
        } catch (_: Throwable) {
            url.take(24)
        }
    }

    /**
     * 用于真正需要挂起更新 UI 进度的下载安装封装（公开给 UI 层调用，避免回调闭包非挂起限制）。
     */

}
