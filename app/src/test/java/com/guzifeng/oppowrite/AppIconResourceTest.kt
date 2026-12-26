package com.guzifeng.oppowrite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.ByteArrayInputStream
import java.util.zip.InflaterInputStream
import java.nio.ByteBuffer
import kotlin.math.hypot

/** 简页正式应用图标资源与自适应图标安全圆契约单测。 */
class AppIconResourceTest {

    private fun resFile(rel: String): File {
        val a = File(rel)
        if (a.exists()) return a
        return File("app/$rel")
    }

    @Test
    fun manifestPointsToOfficialMipmapIcons() {
        val manifest = File("src/main/AndroidManifest.xml")
        val m = if (manifest.exists()) manifest else File("app/src/main/AndroidManifest.xml")
        val s = m.readText()
        assertTrue(s.contains("android:icon=\"@mipmap/ic_launcher\""))
        assertTrue(s.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""))
        assertFalse(resFile("src/main/res/drawable/ic_launcher.xml").exists())
    }

    @Test
    fun adaptiveIconXmlAndLegacyMipmapsExistForAllDensities() {
        for (name in listOf("ic_launcher.xml", "ic_launcher_round.xml")) {
            val xml = resFile("src/main/res/mipmap-anydpi-v26/$name").readText()
            assertTrue(xml.contains("@drawable/ic_launcher_background"))
            assertTrue(xml.contains("@mipmap/ic_launcher_foreground"))
        }
        assertTrue(resFile("src/main/res/drawable/ic_launcher_background.xml").exists())
        for (d in listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")) {
            for (f in listOf("ic_launcher.png", "ic_launcher_round.png", "ic_launcher_foreground.png")) {
                val file = resFile("src/main/res/mipmap-$d/$f")
                assertTrue("$d/$f should exist", file.exists() && file.length() > 0)
            }
        }
    }

    @Test
    fun foregroundPixelsStayInsideAdaptiveSafeCircle() {
        val sizes = mapOf("mdpi" to 108, "hdpi" to 162, "xhdpi" to 216, "xxhdpi" to 324, "xxxhdpi" to 432)
        val safeRatio = (66.0 / 108.0) / 2.0
        for ((d, size) in sizes) {
            val alphaGrid = readRgbaAlphaGrid(resFile("src/main/res/mipmap-$d/ic_launcher_foreground.png"))
            assertEquals(size, alphaGrid.size)
            assertEquals(size, alphaGrid[0].size)
            val c = size / 2.0
            var maxDist = 0.0
            var opaqueCount = 0
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val alpha = alphaGrid[y][x]
                    if (alpha >= 160) {
                        opaqueCount++
                        val dist = hypot(x - c, y - c)
                        if (dist > maxDist) maxDist = dist
                    }
                }
            }
            assertTrue(opaqueCount > size * 2)
            assertTrue("Max opaque dist $maxDist exceeds safe radius ${size * safeRatio} in $d", maxDist <= size * safeRatio + 0.75)
        }
    }

    /** 纯 JVM 解码 8-bit RGBA 非隔行 PNG 的 alpha 通道（不依赖被单测剥离的 java.desktop ImageIO）。 */
    private fun readRgbaAlphaGrid(file: File): Array<IntArray> {
        val bytes = file.readBytes()
        val idat = java.io.ByteArrayOutputStream()
        var w = 0
        var h = 0
        var pos = 8
        while (pos < bytes.size) {
            val len = ByteBuffer.wrap(bytes, pos, 4).int
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val dataStart = pos + 8
            if (type == "IHDR") {
                w = ByteBuffer.wrap(bytes, dataStart, 4).int
                h = ByteBuffer.wrap(bytes, dataStart + 4, 4).int
            } else if (type == "IDAT") {
                idat.write(bytes, dataStart, len)
            } else if (type == "IEND") {
                break
            }
            pos = dataStart + len + 4
        }
        val raw = InflaterInputStream(ByteArrayInputStream(idat.toByteArray())).readBytes()
        val bpp = 4
        val stride = w * bpp
        val out = Array(h) { IntArray(w) }
        val prev = IntArray(stride)
        val cur = IntArray(stride)
        var rp = 0
        for (y in 0 until h) {
            val filter = raw[rp++].toInt() and 0xFF
            for (i in 0 until stride) {
                val x = raw[rp++].toInt() and 0xFF
                val left = if (i >= bpp) cur[i - bpp] else 0
                val up = prev[i]
                val ul = if (i >= bpp) prev[i - bpp] else 0
                cur[i] = when (filter) {
                    0 -> x
                    1 -> (x + left) and 0xFF
                    2 -> (x + up) and 0xFF
                    3 -> (x + (left + up) / 2) and 0xFF
                    4 -> {
                        val pa = Math.abs(up - ul)
                        val pb = Math.abs(left - ul)
                        val pc = Math.abs(left + up - 2 * ul)
                        val pr = if (pa <= pb && pa <= pc) left else if (pb <= pc) up else ul
                        (x + pr) and 0xFF
                    }
                    else -> x
                }
            }
            for (x in 0 until w) out[y][x] = cur[x * bpp + 3]
            System.arraycopy(cur, 0, prev, 0, stride)
        }
        return out
    }
}
