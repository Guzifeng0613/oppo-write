package com.guzifeng.oppowrite.data

/** RGB values from Zotero Reader's annotation palette, shared by the editor and importer. */
internal object HighlightColors {
    val yellow = 0xffffd400.toInt()
    val gray = 0xffaaaaaa.toInt()
    val palette = listOf(yellow, 0xffff6666.toInt(), 0xff5fb236.toInt(), 0xff2ea8e5.toInt(),
        0xffa28ae5.toInt(), 0xffe56eee.toInt(), 0xfff19837.toInt(), gray)
    val labels = listOf("柠檬黄", "珊瑚红", "薄荷绿", "天空蓝", "薰衣草紫", "品红", "橙色", "灰色")
    private val names = listOf("yellow", "red", "green", "blue", "purple", "magenta", "orange", "gray")

    /** Apply opacity at draw time only. The editor, HTML, backups and colour picker retain RGB. */
    fun fill(color: Int): Int = (color and 0x00ffffff) or (96 shl 24)

    fun parse(value: String): Int? {
        val raw = value.trim().lowercase()
        val name = names.indexOf(raw)
        if (name >= 0) return palette[name]
        if (raw.startsWith("rgb")) {
            val components = Regex("[0-9]+").findAll(raw).take(3).map { it.value.toIntOrNull() ?: -1 }.toList()
            if (components.size == 3 && components.all { it in 0..255 })
                return 0xff000000.toInt() or (components[0] shl 16) or (components[1] shl 8) or components[2]
        }
        val hex = raw.removePrefix("#")
        val code = when (hex.length) {
            3 -> hex.map { "$it$it" }.joinToString("")
            6, 8 -> hex.take(6)
            else -> return null
        }
        return code.toIntOrNull(16)?.or(0xff000000.toInt())
    }
}
