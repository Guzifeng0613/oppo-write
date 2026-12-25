package com.guzifeng.oppowrite.gpu

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GpuDriverStoreInstallTest {

    private fun driversDir(): File {
        val f1 = File("src/main/assets/drivers")
        if (f1.exists()) return f1
        val f2 = File("app/src/main/assets/drivers")
        if (f2.exists()) return f2
        throw IllegalStateException("无法定位 assets/drivers 目录")
    }

    private fun storeSource(): String {
        val f1 = File("src/main/java/com/guzifeng/oppowrite/gpu/GpuDriverStore.kt")
        if (f1.exists()) return f1.readText(Charsets.UTF_8)
        val f2 = File("app/src/main/java/com/guzifeng/oppowrite/gpu/GpuDriverStore.kt")
        if (f2.exists()) return f2.readText(Charsets.UTF_8)
        throw IllegalStateException("无法定位 GpuDriverStore.kt")
    }

    /** 花括号配对提取指定函数的完整函数体文本，用于静态校验调用图无环 */
    private fun extractFunctionBody(src: String, funSignature: String): String {
        val start = src.indexOf(funSignature)
        assertTrue("未找到函数定义：$funSignature", start >= 0)
        val openBrace = src.indexOf('{', start)
        assertTrue("函数缺少花括号方法体：$funSignature", openBrace >= 0)
        var depth = 0
        for (i in openBrace until src.length) {
            val c = src[i]
            if (c == '{') depth++
            else if (c == '}') {
                depth--
                if (depth == 0) return src.substring(openBrace, i + 1)
            }
        }
        throw AssertionError("函数大括号未闭合：$funSignature")
    }

    @Test
    fun `公开安装入口绝不互相调用 私有终端也不回调公开入口`() {
        val src = storeSource()
        val fromAssetBody = extractFunctionBody(src, "suspend fun installFromAsset(")
        val onlineWithProgressBody = extractFunctionBody(src, "suspend fun installOnlineWithProgress(")
        val bundledInternalBody = extractFunctionBody(src, "private suspend fun installBundledInternal(")
        val onlineInternalBody = extractFunctionBody(src, "private suspend fun installOnlineInternal(")

        // 历史上 installFromAsset -> installOnlineWithProgress -> installFromAsset 形成死循环导致 StackOverflowError(stack size 4107KB)
        assertFalse("installFromAsset 不得调用 installOnlineWithProgress", fromAssetBody.contains("installOnlineWithProgress("))
        assertFalse("installOnlineWithProgress 不得调用 installFromAsset", onlineWithProgressBody.contains("installFromAsset("))

        assertFalse(bundledInternalBody.contains("installOnlineWithProgress("))
        assertFalse(bundledInternalBody.contains("installFromAsset("))
        assertFalse(onlineInternalBody.contains("installOnlineWithProgress("))
        assertFalse(onlineInternalBody.contains("installFromAsset("))

        // 统一公开入口只分发到私有终端实现
        assertTrue(fromAssetBody.contains("installBundledInternal("))
        assertTrue(onlineWithProgressBody.contains("installBundledInternal("))
    }

    @Test
    fun `三个真实内置驱动包端到端安装落盘与重复覆盖安装全部通过`() = runBlocking {
        val manifest = File(driversDir(), "bundled_manifest.json").readText(Charsets.UTF_8)
        val assets = DriverCatalogLogic.parseBundledManifest(manifest)
        assertTrue(assets.size >= 3)

        val tempRoot = Files.createTempDirectory("gpu_install_test_").toFile()
        try {
            for (asset in assets) {
                val t0 = System.currentTimeMillis()
                val zipFile = File(driversDir(), asset.name)
                assertTrue("内置 ZIP 必须存在：${asset.name}", zipFile.isFile)
                assertEquals(asset.size, zipFile.length())
                assertEquals(asset.sha256, DriverCatalogLogic.sha256File(zipFile))

                val (metaInfo, soBytes) = GpuDriverStore.unpackZipSo(zipFile)
                assertTrue("解压出的驱动库非空", soBytes.size > 1024 * 1024)

                val stages = ArrayList<Pair<String, Int>>()
                val installed = GpuDriverStore.installSoBytesCore(
                    soBytes = soBytes,
                    asset = asset,
                    labelName = metaInfo.name,
                    driverVersionLabel = metaInfo.driverVersion,
                    rootDir = tempRoot,
                    hostPageSize = 4096L,
                    isArm64 = true,
                    onStage = { s, p -> stages.add(Pair(s, p)) },
                    onResetBreaker = {}
                )

                assertTrue("必须有完成 100% 阶段回调", stages.any { it.second == 100 && it.first.contains("安装完成") })
                assertTrue("落盘 .so 文件存在", File(installed.soPath).isFile)
                assertEquals(soBytes.size.toLong(), File(installed.soPath).length())
                assertEquals(DriverCatalogLogic.sha256Hex(soBytes), installed.realSha256)
                assertTrue("icd.json 存在", File(installed.icdJsonPath).isFile)
                assertTrue("metaDriverVersion 有值", installed.metaDriverVersion.isNotBlank())
                assertFalse("初始状态未自检", installed.probeVerified)

                // 重复安装同一驱动（覆盖更新分支）
                val second = GpuDriverStore.installSoBytesCore(
                    soBytes = soBytes,
                    asset = asset,
                    labelName = metaInfo.name,
                    driverVersionLabel = metaInfo.driverVersion,
                    rootDir = tempRoot,
                    hostPageSize = 4096L,
                    isArm64 = true,
                    onStage = { _, _ -> },
                    onResetBreaker = {}
                )
                assertEquals(installed.realSha256, second.realSha256)
                val leftoverStageOrBak = tempRoot.listFiles()?.filter { it.name.startsWith(".stage_") || it.name.startsWith(".bak_") }
                assertTrue("安装完成后不得残留暂存或备份目录", leftoverStageOrBak.isNullOrEmpty())

                val costMs = System.currentTimeMillis() - t0
                assertTrue("安装单次耗时异常过长：$costMs ms（疑似存在死循环）", costMs < 20000L)
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `变体推荐原因简洁且不包含数据类 toString 字面量`() {
        val rules = DriverCatalogLogic.DeviceRules()
        val (v1, r1) = DriverCatalogLogic.recommendVariant(
            rules, true, "Adreno (TM) 840", "SM8850P", "OPPO", "OPPO"
        )
        assertEquals("A8xx", v1)
        assertTrue(r1.contains("A8xx"))
        assertFalse("不得泄漏 AdrenoRule(...) data class toString", r1.contains("AdrenoRule("))
        assertFalse("不得出现未插值的 .variant 字面量", r1.contains(".variant"))
        assertFalse(r1.contains("\$r"))

        val (v2, r2) = DriverCatalogLogic.recommendVariant(
            rules, true, "", "SM8850P", "OPPO", "OPPO"
        )
        assertEquals("A8xx", v2)
        assertFalse(r2.contains("AdrenoRule("))
        assertFalse(r2.contains(".variant"))
        assertFalse(r2.contains("\$r"))
    }
}
