package com.guzifeng.oppowrite.gpu

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * 纯 JVM 可测试的驱动目录解析、Adreno 8xx 设备推荐规则、ZIP 内 .so 选择与 ARM64 ELF 校验器。
 *
 * 架构与设备规则思想参考 Oronix（https://github.com/qrzbing/oronix，GPL-3.0）的公开文档与
 * oronix-packages/drivers/drivers.json 数据格式；此处全部用 Kotlin 独立实现，未复制其 Java 源码。
 */
object DriverCatalogLogic {

    const val ONLINE_MANIFEST_URL = "https://raw.githubusercontent.com/qrzbing/oronix-packages/master/drivers/drivers.json"
    const val UPSTREAM_TURNIP_REPO = "https://github.com/The412Banner/Banners-Turnip"
    const val MAX_ZIP_BYTES: Long = 64L * 1024 * 1024
    const val MAX_CATALOG_CHARS: Int = 2 * 1024 * 1024

    data class AdrenoRule(
        val adrenoNumbers: List<Int>,
        val minAdreno: Int,
        val maxAdreno: Int,
        val requireSamsung: Boolean,
        val requireOneUi: Boolean,
        val variant: String
    )

    data class SocRule(
        val prefixes: List<String>,
        val requireSamsung: Boolean,
        val requireOneUi: Boolean,
        val variant: String
    )

    data class UnsupportedRule(
        val id: String,
        val rendererRegex: String,
        val socPrefixes: List<String>,
        val reasonZh: String
    )

    data class DeviceRules(
        val adrenoRegex: String = "adreno[^0-9]*([6-9][0-9]{2})",
        val nonAdrenoKeywords: List<String> = listOf("mali", "immortalis", "xclipse", "powervr", "maleoon", "swiftshader"),
        val adrenoRules: List<AdrenoRule> = defaultAdrenoRules(),
        val socRules: List<SocRule> = defaultSocRules(),
        val unsupportedRules: List<UnsupportedRule> = emptyList()
    ) {
        companion object {
            fun defaultAdrenoRules() = listOf(
                AdrenoRule(listOf(740), -1, -1, true, true, "8G2-OneUI"),
                AdrenoRule(emptyList(), 800, 999, false, false, "A8xx"),
                AdrenoRule(listOf(710, 720, 722), -1, -1, false, false, "710-720-Test"),
                AdrenoRule(emptyList(), 600, 799, false, false, "Standard")
            )
            fun defaultSocRules() = listOf(
                SocRule(listOf("SM8550", "QCS8550", "QCM8550"), true, true, "8G2-OneUI"),
                SocRule(listOf("SM8750", "SM8735", "SM8850", "SM8845", "QCS8750"), false, false, "A8xx"),
                SocRule(listOf("SM6450", "SM7435", "SM7550", "SM7635", "SM7750"), false, false, "710-720-Test"),
                SocRule(listOf("SM8650", "SM8635", "SM8550", "SM8635", "SM8550", "SM8475", "SM8450", "SM8350"), false, false, "Standard")
            )
        }
    }

    data class VariantMeta(
        val variant: String,
        val slug: String,
        val descriptionZh: String,
        val fallbackOrder: List<String>
    )

    data class OnlineRelease(
        val tag: String,
        val date: String,
        val hostAssets: List<DriverAsset>
    )

    data class OnlineCatalog(
        val catalogTagUpstream: String,
        val rules: DeviceRules,
        val variants: Map<String, VariantMeta>,
        val releases: List<OnlineRelease>
    ) {
        /** 把指定版本下推为多个变体 DriverAsset（key 带版本前缀，支持多版本并存安装）。 */
        fun assetsForRelease(tag: String): List<DriverAsset> =
            releases.firstOrNull { it.tag == tag }?.hostAssets ?: emptyList()
    }

    private fun optIntList(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        val out = ArrayList<Int>()
        for (i in 0 until arr.length()) out.add(arr.optInt(i))
        return out
    }

    private fun optStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun safeLocalizedZh(obj: JSONObject?, fallback: String): String {
        if (obj == null) return fallback
        val s = obj.optString("zh-CN", "").ifEmpty { obj.optString("zh", "") }
        return s.ifEmpty { fallback }
    }

    /** 解析随 APK 内置的 bundled_manifest.json（离线包自带官方 SHA-256）。 */
    fun parseBundledManifest(jsonText: String): List<DriverAsset> {
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("bundled") ?: return emptyList()
        val out = ArrayList<DriverAsset>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val variant = o.optString("variant").trim()
            val tag = o.optString("tag").trim()
            val fileName = o.optString("fileName", o.optString("name")).trim()
            val desc = o.optString("description", "")
            if (variant.isEmpty() || fileName.isEmpty()) continue
            out.add(
                DriverAsset(
                    key = sanitizeKey("bundled_${tag}_$variant"),
                    variant = variant,
                    slug = o.optString("slug", variant.lowercase(Locale.US)),
                    name = fileName,
                    url = "",
                    sha256 = o.optString("sha256").trim().lowercase(Locale.US),
                    size = o.optLong("size", 0L),
                    tag = tag,
                    date = o.optString("date", ""),
                    isBundled = true,
                    bundledAssetPath = "drivers/$fileName",
                    description = desc
                )
            )
        }
        return out
    }

    /** 解析在线 drivers.json（schemaVersion == 1）。 */
    fun parseOnlineCatalog(jsonText: String): OnlineCatalog {
        if (jsonText.length > MAX_CATALOG_CHARS) throw IllegalArgumentException("驱动清单超过大小上限")
        val root = JSONObject(jsonText)
        require(root.optInt("schemaVersion", 1) == 1) { "不支持的驱动清单版本" }

        val dr = root.optJSONObject("deviceRules")
        val rules = if (dr != null) {
            val arrs = ArrayList<AdrenoRule>()
            dr.optJSONArray("adrenoRules")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    arrs.add(
                        AdrenoRule(
                            adrenoNumbers = optIntList(o.optJSONArray("adrenoNumbers")),
                            minAdreno = if (o.has("minAdreno")) o.optInt("minAdreno") else -1,
                            maxAdreno = if (o.has("maxAdreno")) o.optInt("maxAdreno") else -1,
                            requireSamsung = o.optBoolean("requireSamsung", false),
                            requireOneUi = o.optBoolean("requireOneUi", false),
                            variant = o.optString("variant", "")
                        )
                    )
                }
            }
            val socrs = ArrayList<SocRule>()
            dr.optJSONArray("socRules")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    socrs.add(
                        SocRule(
                            prefixes = optStringList(o.optJSONArray("prefixes")),
                            requireSamsung = o.optBoolean("requireSamsung", false),
                            requireOneUi = o.optBoolean("requireOneUi", false),
                            variant = o.optString("variant", "")
                        )
                    )
                }
            }
            val uns = ArrayList<UnsupportedRule>()
            dr.optJSONArray("unsupportedRules")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    uns.add(
                        UnsupportedRule(
                            id = o.optString("id"),
                            rendererRegex = o.optString("rendererRegex"),
                            socPrefixes = optStringList(o.optJSONArray("socPrefixes")),
                            reasonZh = safeLocalizedZh(o.optJSONObject("reason"), "该 GPU 暂不支持对应的 Vulkan 开源驱动，已阻止推荐安装以防异常。")
                        )
                    )
                }
            }
            val nk = optStringList(dr.optJSONArray("nonAdrenoKeywords"))
            DeviceRules(
                adrenoRegex = dr.optString("adrenoRegex", DeviceRules().adrenoRegex),
                nonAdrenoKeywords = if (nk.isEmpty()) DeviceRules().nonAdrenoKeywords else nk,
                adrenoRules = if (arrs.isEmpty()) DeviceRules.defaultAdrenoRules() else arrs,
                socRules = if (socrs.isEmpty()) DeviceRules.defaultSocRules() else socrs,
                unsupportedRules = uns
            )
        } else DeviceRules()

        val variantsMap = HashMap<String, VariantMeta>()
        val vObj = root.optJSONObject("variants")
        vObj?.keys()?.forEach { k ->
            val vo = vObj.optJSONObject(k)
            if (vo != null) {
                val fb = optStringList(vo.optJSONArray("fallbackOrder"))
                variantsMap[k] = VariantMeta(
                    variant = k,
                    slug = vo.optString("slug", k.lowercase(Locale.US)),
                    descriptionZh = safeLocalizedZh(vo.optJSONObject("description"), ""),
                    fallbackOrder = if (fb.isEmpty()) listOf(k) else fb
                )
            }
        }

        val releasesOut = ArrayList<OnlineRelease>()
        val relArr = root.optJSONArray("releases") ?: JSONArray()
        for (i in 0 until relArr.length()) {
            val ro = relArr.optJSONObject(i) ?: continue
            val tag = ro.optString("tag").trim()
            if (tag.isEmpty()) continue
            val date = ro.optString("date", "")
            val hostArr = ro.optJSONArray("host") ?: JSONArray()
            val assets = ArrayList<DriverAsset>()
            for (j in 0 until hostArr.length()) {
                val ho = hostArr.optJSONObject(j) ?: continue
                val variant = ho.optString("variant").trim()
                val url = ho.optString("url").trim()
                val sha = ho.optString("sha256").trim().lowercase(Locale.US)
                if (variant.isEmpty() || url.isEmpty() || sha.length != 64) continue
                val vmeta = variantsMap[variant]
                assets.add(
                    DriverAsset(
                        key = sanitizeKey("online_${tag}_$variant"),
                        variant = variant,
                        slug = ho.optString("slug", vmeta?.slug ?: variant.lowercase(Locale.US)),
                        name = ho.optString("name", "Turnip-$tag-$variant.zip"),
                        url = url,
                        sha256 = sha,
                        size = ho.optLong("size", 0L),
                        tag = tag,
                        date = date,
                        isBundled = false,
                        bundledAssetPath = "",
                        description = vmeta?.descriptionZh ?: ""
                    )
                )
            }
            if (assets.isNotEmpty()) releasesOut.add(OnlineRelease(tag, date, assets))
        }
        return OnlineCatalog(
            catalogTagUpstream = root.optString("upstreamRepo", "The412Banner/Banners-Turnip"),
            rules = rules,
            variants = variantsMap,
            releases = releasesOut
        )
    }

    /**
     * 设备驱动变体推荐（与 oronix-packages deviceRules 语义一致）：
     * OPPO Pad 5 Pro（Adreno 840 / SM8850）-> 命中 minAdreno=800..999 -> "A8xx"。
     */
    fun recommendVariant(
        rules: DeviceRules,
        isArm64: Boolean,
        gpuRenderer: String,
        socModel: String,
        manufacturer: String,
        brand: String,
        isOneUi: Boolean = false
    ): Pair<String, String> {
        val isSamsung = manufacturer.contains("samsung", ignoreCase = true) || brand.contains("samsung", ignoreCase = true)
        val gpu = gpuRenderer.trim()

        // 明确不支持的 GPU 拦截（防黑屏/误装）
        for (u in rules.unsupportedRules) {
            if (u.rendererRegex.isNotBlank() && gpu.isNotEmpty()) {
                runCatching { if (Regex(u.rendererRegex, RegexOption.IGNORE_CASE).containsMatchIn(gpu)) return "" to u.reasonZh }
            }
            if (gpu.isEmpty() && u.socPrefixes.isNotEmpty() && socMatches(u.socPrefixes, socModel)) {
                return "" to u.reasonZh
            }
        }

        if (gpu.isNotEmpty()) {
            val m = runCatching { Regex(rules.adrenoRegex, RegexOption.IGNORE_CASE).find(gpu) }.getOrNull()
            if (m != null && m.groupValues.size >= 2) {
                val adrenoNum = m.groupValues[1].toIntOrNull() ?: -1
                if (adrenoNum >= 0) {
                    for (r in rules.adrenoRules) {
                        if (r.requireSamsung && !isSamsung) continue
                        if (r.requireOneUi && !isOneUi) continue
                        val match = if (r.adrenoNumbers.isNotEmpty()) adrenoNum in r.adrenoNumbers
                            else (r.minAdreno >= 0 || r.maxAdreno >= 0) &&
                                (r.minAdreno < 0 || adrenoNum >= r.minAdreno) &&
                                (r.maxAdreno < 0 || adrenoNum <= r.maxAdreno)
                        if (match && r.variant.isNotEmpty()) {
                            val archNote = if (!isArm64) "（提示：当前测试设备非 arm64 原生环境，仅作安装存档）" else ""
                            return r.variant to "已识别 GPU：$gpu（Adreno $adrenoNum 系列 → 匹配 $r.variant 驱动分支）$archNote"
                        }
                    }
                    return "" to "识别到 $gpu，但当前规则未给出对应变体，请选择 Banners-AIO 通用合并版"
                }
            }
            val glLower = gpu.lowercase(Locale.US)
            if (!glLower.contains("adreno")) {
                return "" to "当前 GPU 渲染器为「$gpu」，非高通 Adreno 显卡，请勿安装 Turnip（会自动使用原厂驱动）"
            }
        }

        if (socModel.isNotBlank()) {
            for (r in rules.socRules) {
                if (r.requireSamsung && !isSamsung) continue
                if (r.requireOneUi && !isOneUi) continue
                if (socMatches(r.prefixes, socModel)) {
                    return r.variant to "通过 SoC 型号 $socModel 匹配推荐变体 $r.variant"
                }
            }
        }
        return "Banners-AIO" to "未识别到精确型号，提供全系合并版 Banners-AIO 供手动选择"
    }

    private fun socMatches(prefixes: List<String>, socModel: String): Boolean {
        val su = socModel.trim().uppercase(Locale.US)
        val compact = su.replace(" ", "")
        for (p in prefixes) {
            val pu = p.uppercase(Locale.US)
            if (su.startsWith(pu) || compact.startsWith(pu.replace(" ", ""))) return true
        }
        return false
    }

    fun variantFallbackOrder(variant: String, variantsMeta: Map<String, VariantMeta> = emptyMap()): List<String> {
        variantsMeta[variant]?.fallbackOrder?.let { if (it.isNotEmpty()) return it }
        return when (variant) {
            "A8xx" -> listOf("A8xx", "Banners-AIO")
            "Banners-AIO" -> listOf("Banners-AIO", "Standard")
            "8G2-OneUI" -> listOf("8G2-OneUI", "Standard", "Banners-AIO")
            "710-720-Test" -> listOf("710-720-Test", "Standard")
            "Standard" -> listOf("Standard", "Banners-AIO")
            else -> listOf(variant, "Banners-AIO", "Standard").distinct()
        }
    }

    /** 排序：推荐变体第一，其次是 fallback 顺序，再其次其他变体；保持内置列表默认顺序友好。 */
    fun orderAssetsByRecommendation(assets: List<DriverAsset>, recommendedVariant: String, variantsMeta: Map<String, VariantMeta> = emptyMap()): List<DriverAsset> {
        val order = variantFallbackOrder(recommendedVariant, variantsMeta)
        return assets.sortedWith(compareBy({ asset ->
            val idx = order.indexOfFirst { it.equals(asset.variant, ignoreCase = true) }
            if (idx >= 0) idx else 100
        }, { -it.size }))
    }

    /** 安全地从 ZIP 内选择驱动 .so（防 zip-slip、遵循 meta.json 的 libraryName 优先）。 */
    fun chooseZipSoEntry(entryNames: List<String>, metaLibraryName: String): String? {
        val wantBase = if (metaLibraryName.lowercase(Locale.US).endsWith(".so")) {
            baseName(metaLibraryName.replace('\\', '/'))
        } else ""
        var byMeta: String? = null
        var byExact: String? = null
        var byHint: String? = null
        var onlySo: String? = null
        var soCount = 0
        for (raw in entryNames) {
            if (raw.isEmpty() || raw.endsWith("/") || raw.contains('\u0000')) continue
            val norm = raw.replace('\\', '/')
            if (norm.startsWith("/") || norm == ".." || norm.startsWith("../") || norm.endsWith("/..") || norm.contains("/../")) continue
            val base = baseName(norm)
            val bl = base.lowercase(Locale.US)
            if (!bl.endsWith(".so")) continue
            soCount++
            if (onlySo == null) onlySo = raw
            if (wantBase.isNotEmpty() && base == wantBase && byMeta == null) byMeta = raw
            if ((bl == "libvulkan_freedreno.so" || bl == "libvulkan_panfrost.so") && byExact == null) byExact = raw
            if ((bl.contains("freedreno") || bl.contains("panfrost") || bl.contains("turnip") ||
                        bl.contains("panvk") || bl.contains("vulkan")) && byHint == null) byHint = raw
        }
        return byMeta ?: byExact ?: byHint ?: if (soCount == 1) onlySo else null
    }

    fun baseName(path: String): String {
        val i = path.lastIndexOf('/')
        return if (i >= 0) path.substring(i + 1) else path
    }

    data class ZipMetaInfo(val name: String, val libraryName: String, val driverVersion: String)

    fun parseZipMetaJson(text: String): ZipMetaInfo {
        val o = JSONObject(text)
        return ZipMetaInfo(
            name = o.optString("name", ""),
            libraryName = o.optString("libraryName", ""),
            driverVersion = o.optString("driverVersion", "")
        )
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, o: Int): Long = (b[o].toLong() and 0xff) or
        ((b[o + 1].toLong() and 0xff) shl 8) or ((b[o + 2].toLong() and 0xff) shl 16) or ((b[o + 3].toLong() and 0xff) shl 24)
    private fun le64(b: ByteArray, o: Int): Long {
        var r = 0L
        for (i in 7 downTo 0) r = (r shl 8) or (b[o + i].toLong() and 0xff)
        return r
    }

    /** 解析 ELF PT_DYNAMIC 的 DT_STRTAB / DT_STRSZ 精确获得 .dynstr 字符串集合；失败退回全字节串扫描。 */
    private fun extractDynamicStrings(b: ByteArray): Set<String> {
        val strings = HashSet<String>()
        try {
            val phoff = le64(b, 32)
            val phent = le16(b, 54)
            val phnum = le16(b, 56)
            if (phoff < 64 || phoff + phnum.toLong() * phent > b.size || phent < 56) return strings
            data class Seg(val off: Long, val vaddr: Long, val filesz: Long)
            val loads = ArrayList<Seg>()
            var dynOff = -1L
            var dynSize = 0L
            for (i in 0 until phnum) {
                val io = (phoff + i * phent).toInt()
                val type = le32(b, io)
                if (type == 1L) loads.add(Seg(le64(b, io + 8), le64(b, io + 16), le64(b, io + 32)))
                else if (type == 2L) { dynOff = le64(b, io + 8); dynSize = le64(b, io + 32) }
            }
            if (dynOff < 0 || dynSize <= 0 || dynOff + dynSize > b.size) return strings
            var strVaddr = -1L
            var strSize = 0L
            var off = dynOff
            while (off + 16 <= dynOff + dynSize) {
                val tag = le64(b, off.toInt())
                if (tag == 0L) break
                val v = le64(b, (off + 8).toInt())
                if (tag == 5L) strVaddr = v
                if (tag == 10L) strSize = v
                off += 16
            }
            if (strVaddr < 0 || strSize <= 0 || strSize > 16 * 1024 * 1024) return strings
            for (seg in loads) {
                if (strVaddr >= seg.vaddr && strVaddr < seg.vaddr + seg.filesz) {
                    val fileOff = seg.off + (strVaddr - seg.vaddr)
                    val len = minOf(strSize, b.size - fileOff).toInt()
                    var p = 0
                    while (p < len) {
                        var e = p
                        while (e < len && b[fileOff.toInt() + e] != 0.toByte()) e++
                        if (e > p) strings.add(String(b, fileOff.toInt() + p, e - p, Charsets.US_ASCII))
                        p = e + 1
                    }
                    break
                }
            }
        } catch (_: Throwable) {
        }
        return strings
    }

    private fun hasStr(strings: Set<String>, name: String): Boolean = name in strings

    /**
     * 校验宿主侧 Android Bionic Vulkan ICD 的 ELF 二进制合法性。
     * @param requireArm64 真机 arm64 下为 true（强制 e_machine==183）；模拟器等非 arm64 平台做安装存档时可传 false。
     * @return 返回 null 代表校验通过；非 null 为具体拒绝原因（中文）。
     */
    fun validateHostElf(bytes: ByteArray, hostPageSize: Long, requireArm64: Boolean = true): String? {
        val n = bytes.size
        if (n < 64 || bytes[0] != 0x7f.toByte() || bytes[1] != 'E'.code.toByte() || bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()) {
            return "文件不是有效的 ELF 可执行/动态库格式"
        }
        if (bytes[4].toInt() != 2 || bytes[5].toInt() != 1) return "仅支持 64 位小端 ELF64 驱动库"
        val eType = le16(bytes, 16)
        val eMachine = le16(bytes, 18)
        if (eType != 3) return "该文件不是动态共享库（ET_DYN）"
        if (requireArm64 && eMachine != 183) return "驱动架构非 arm64-v8a（e_machine=$eMachine），与当前骁龙平板架构不符"

        val reqAlign = maxOf(4096L, hostPageSize)
        val phoff = le64(bytes, 32)
        val phent = le16(bytes, 54)
        val phnum = le16(bytes, 56)
        if (phoff < 64L || phent < 56 || phnum <= 0 || phnum > 128) return "ELF 程序头表损坏"
        if (phoff + phnum.toLong() * phent > n) return "ELF 程序头表越界"

        var loadCount = 0
        for (i in 0 until phnum) {
            val io = (phoff + i * phent).toInt()
            if (le32(bytes, io) != 1L) continue // PT_LOAD
            loadCount++
            val pOffset = le64(bytes, io + 8)
            val pVaddr = le64(bytes, io + 16)
            val pAlign = le64(bytes, io + 48)
            if (pAlign < 4096L || (pAlign and (pAlign - 1L)) != 0L) return "ELF 段对齐参数非法（p_align=$pAlign）"
            if (pAlign < reqAlign) {
                return "驱动页对齐为 ${pAlign / 1024}KB，小于本机 ${reqAlign / 1024}KB 页要求（16KB 页设备需选新版驱动包）"
            }
            if (Math.floorMod(pVaddr, reqAlign) != Math.floorMod(pOffset, reqAlign)) {
                return "ELF 段虚拟地址与文件偏移不满足页对齐映射"
            }
        }
        if (loadCount == 0) return "ELF 中没有任何 PT_LOAD 可加载段"

        // 动态符号字符串检测：必须存在 Vulkan ICD 符号（vk_icdGetInstanceProcAddr 或 HMI）
        val textRegion = String(bytes, 0, minOf(n, 4 * 1024 * 1024), Charsets.ISO_8859_1)
        val hasGipa = textRegion.contains("vk_icdGetInstanceProcAddr")
        val hasHmi = hasSymbolInBinary(bytes, "HMI") || textRegion.contains("\u0000HMI\u0000")
        if (!hasGipa && !hasHmi) return "驱动库内未找到 Vulkan ICD 入口符号（vk_icdGetInstanceProcAddr / HMI）"

        val strings = extractDynamicStrings(bytes)
        val checkSet = if (strings.isNotEmpty()) strings else emptySet()
        val hasLibc6 = hasLibNamed(bytes, strings, "libc.so.6")
        val hasLdLinux = hasLibNamed(bytes, strings, "ld-linux-aarch64.so.1")
        val hasMusl = hasLibNamed(bytes, strings, "libc.musl-aarch64.so.1") || hasLibNamed(bytes, strings, "ld-musl-aarch64.so.1")
        val hasLog = hasLibNamed(bytes, strings, "liblog.so")
        val hasNw = hasLibNamed(bytes, strings, "libnativewindow.so")
        val hasAndroid = hasLibNamed(bytes, strings, "libandroid.so")
        val hasC = hasLibNamed(bytes, strings, "libc.so")

        val hasLinuxLibc = (hasLibc6 || hasLdLinux || hasMusl) && !hasLog && !hasNw
        if (hasLinuxLibc) {
            return "检测到这是 Linux glibc/musl 客户端驱动（依赖 libc.so.6），不能作为 Android 宿主驱动安装；请选择「宿主 Android 版」Turnip 包"
        }
        val hasBionic = hasLog || hasAndroid || hasNw || (hasC && !hasLibc6 && !hasMusl)
        if (strings.isNotEmpty() && !hasBionic) {
            // 放宽仅当二进制中也没扫到任何 libc 依赖
            if (!textRegion.contains("libc.so")) return "驱动库缺少 Android Bionic 运行库依赖特征"
        }
        return null
    }

    private fun hasLibNamed(bytes: ByteArray, dynStrings: Set<String>, name: String): Boolean {
        if (dynStrings.isNotEmpty() && dynStrings.contains(name)) return true
        // DT_NEEDED 存储在 .dynstr 中，形如 "... \0libc.so.6\0 ..."
        val pat = "\u0000$name\u0000".toByteArray(Charsets.US_ASCII)
        return indexOfBytes(bytes, pat) >= 0 || dynStrings.contains(name)
    }

    private fun hasSymbolInBinary(bytes: ByteArray, sym: String): Boolean {
        val pat = "\u0000$sym\u0000".toByteArray(Charsets.US_ASCII)
        return indexOfBytes(bytes, pat) >= 0
    }

    private fun indexOfBytes(src: ByteArray, pat: ByteArray): Int {
        if (pat.isEmpty() || src.size < pat.size) return -1
        val first = pat[0]
        outer@ for (i in 0..(src.size - pat.size)) {
            if (src[i] != first) continue
            for (j in 1 until pat.size) if (src[i + j] != pat[j]) continue@outer
            return i
        }
        return -1
    }

    fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256").digest(bytes)
        return md.joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xff) }
    }

    fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { ins: InputStream ->
            val buf = ByteArray(65536)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xff) }
    }

    fun normalizeSha(sha: String): String {
        val s = sha.trim().lowercase(Locale.US)
        return if (s.startsWith("sha256:")) s.removePrefix("sha256:").trim() else s
    }

    fun formatSize(bytes: Long): String = when {
        bytes <= 0L -> "未知大小"
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }

    fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(120)
}
