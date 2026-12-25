package com.guzifeng.oppowrite.gpu

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class DriverCatalogLogicTest {

    private fun driversDir(): File {
        val f1 = File("src/main/assets/drivers")
        if (f1.exists()) return f1
        val f2 = File("app/src/main/assets/drivers")
        if (f2.exists()) return f2
        throw IllegalStateException("无法定位 assets/drivers 目录")
    }

    private fun loadBundledSoBytes(variant: String = "A8xx"): ByteArray {
        val manifest = File(driversDir(), "bundled_manifest.json").readText(Charsets.UTF_8)
        val list = DriverCatalogLogic.parseBundledManifest(manifest)
        val asset = list.first { it.variant == variant }
        val zipFile = File(driversDir(), asset.name)
        assertEquals("drivers/${asset.name}", asset.bundledAssetPath)
        assertTrue("内置驱动 ZIP 必须存在：${zipFile.absolutePath}", zipFile.exists())
        return ZipFile(zipFile).use { zf ->
            val entry = DriverCatalogLogic.chooseZipSoEntry(zf.entries().toList().map { it.name }, "libvulkan_freedreno.so")
            assertNotNull("ZIP 内应能选中驱动 .so", entry)
            zf.getInputStream(zf.getEntry(entry!!)).use { it.readBytes() }
        }
    }

    @Test
    fun `Adreno 840 与骁龙 8 Elite Gen 5 精确推荐 A8xx 变体`() {
        val rules = DriverCatalogLogic.DeviceRules()
        val (variant, reason) = DriverCatalogLogic.recommendVariant(
            rules = rules,
            isArm64 = true,
            gpuRenderer = "Adreno (TM) 840",
            socModel = "SM8850",
            manufacturer = "OPPO",
            brand = "OPPO"
        )
        assertEquals("A8xx", variant)
        assertTrue(reason.isNotBlank())
    }

    @Test
    fun `Adreno 740 非三星设备与 Adreno 730 推荐 Standard 而 OneUI 推荐专属变体`() {
        val rules = DriverCatalogLogic.DeviceRules()
        assertEquals("Standard", DriverCatalogLogic.recommendVariant(rules, true, "Adreno (TM) 740", "SM8550", "Xiaomi", "Xiaomi", false).first)
        assertEquals("8G2-OneUI", DriverCatalogLogic.recommendVariant(rules, true, "Adreno (TM) 740", "SM8550", "Samsung", "samsung", true).first)
        assertEquals("Standard", DriverCatalogLogic.recommendVariant(rules, true, "Adreno (TM) 730", "SM8475", "OnePlus", "OnePlus", false).first)
    }

    @Test
    fun `Mali 与非 ARM64 设备不推荐 Turnip`() {
        val rules = DriverCatalogLogic.DeviceRules()
        assertEquals("", DriverCatalogLogic.recommendVariant(rules, true, "Mali-G720", "Dimensity9300", "OPPO", "OPPO").first)
        val (nonArmVariant, nonArmReason) = DriverCatalogLogic.recommendVariant(rules, false, "Adreno (TM) 840", "SM8850", "OPPO", "OPPO")
        assertEquals("A8xx", nonArmVariant)
        assertTrue(nonArmReason.contains("非 arm64"))
    }

    @Test
    fun `内置离线驱动包全部通过官方 SHA-256 与大小校验`() {
        val manifest = File(driversDir(), "bundled_manifest.json").readText(Charsets.UTF_8)
        val list = DriverCatalogLogic.parseBundledManifest(manifest)
        assertTrue(list.size >= 3)
        for (asset in list) {
            val f = File(driversDir(), asset.name)
            assertEquals("drivers/${asset.name}", asset.bundledAssetPath)
            assertTrue("缺少内置驱动包：${asset.name}", f.exists())
            assertEquals("文件大小应与清单一致：${asset.variant}", asset.size, f.length())
            assertEquals("SHA-256 应与官方清单一致：${asset.variant}", asset.sha256, DriverCatalogLogic.sha256File(f))
        }
    }

    @Test
    fun `真实 A8xx 驱动 ELF 在 arm64 与 16KB 页下校验通过`() {
        val so = loadBundledSoBytes("A8xx")
        val err = DriverCatalogLogic.validateHostElf(so, hostPageSize = 16384L, requireArm64 = true)
        assertNull("真实的 Adreno 840 内置驱动应通过 ELF 校验，但报错：$err", err)
    }

    @Test
    fun `篡改非 ELF 字节会被 ELF 校验拦截`() {
        val fake = ByteArray(16384) { 0x42 }
        assertNotNull(DriverCatalogLogic.validateHostElf(fake, hostPageSize = 4096L, requireArm64 = true))
    }

    @Test
    fun `ZIP 选库严格拦截 zip-slip 并优先 meta json 声明库名`() {
        val entries = listOf("../evil.so", "/abs/libvulkan_freedreno.so", "libs/aarch64/libcustom_turnip.so")
        val chosen = DriverCatalogLogic.chooseZipSoEntry(entries, "libcustom_turnip.so")
        assertEquals("libs/aarch64/libcustom_turnip.so", chosen)

        val onlySlip = listOf("../escape.so", "..\\win.so")
        assertNull(DriverCatalogLogic.chooseZipSoEntry(onlySlip, "escape.so"))
    }
}
