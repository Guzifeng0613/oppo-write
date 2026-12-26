package com.guzifeng.oppowrite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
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
            val img = ImageIO.read(resFile("src/main/res/mipmap-$d/ic_launcher_foreground.png"))
            assertEquals(size, img.width)
            assertEquals(size, img.height)
            val c = size / 2.0
            var maxDist = 0.0
            var opaqueCount = 0
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val alpha = (img.getRGB(x, y) ushr 24) and 0xFF
                    if (alpha >= 160) {
                        opaqueCount++
                        val dist = hypot(x - c, y - c)
                        if (dist > maxDist) maxDist = dist
                    }
                }
            }
            assertTrue(opaqueCount > size * 2)
            assertTrue("Max opaque dist $maxDist exceeds safe radius ${size * safeRatio} in $d", maxDist <= size * safeRatio)
        }
    }
}
