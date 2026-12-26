package com.guzifeng.oppowrite.ui

import kotlin.math.roundToInt

/** Only the available window (excluding system bars) participates in sizing. */
internal data class ReaderSizing(
    val docked: Boolean, val stacked: Boolean, val gutter: Int,
    val navigation: Int, val inspector: Int, val shelf: Int
) {
    companion object {
        fun calculate(width: Int, height: Int, density: Float): ReaderSizing {
            fun dp(value: Int) = (value * density).roundToInt()
            val wide = width > height && width >= dp(900)
            val margin = dp(if (width < dp(600)) 8 else 14)
            fun drawer(fraction: Float, min: Int, max: Int): Int =
                (width * fraction).roundToInt().coerceIn(dp(min), dp(max))
                    .coerceAtMost((width - 3 * margin).coerceAtLeast(0))
            return ReaderSizing(
                docked = wide,
                stacked = width < dp(900),
                gutter = margin,
                navigation = if (wide) drawer(.177f, 168, 320) else drawer(.56f, 270, 408),
                inspector = if (wide) drawer(.245f, 254, 428) else drawer(.62f, 320, 520),
                shelf = drawer(.55f, 310, 490)
            )
        }

        /** Keep the first visible point on the same PDF page, ignoring the inter-page gap. */
        fun scrollAfterResize(offset: Int, oldPageHeight: Int, newPageHeight: Int): Int =
            (offset.coerceIn(0, oldPageHeight) * (newPageHeight.toFloat() / oldPageHeight.coerceAtLeast(1))).roundToInt()
    }
}
