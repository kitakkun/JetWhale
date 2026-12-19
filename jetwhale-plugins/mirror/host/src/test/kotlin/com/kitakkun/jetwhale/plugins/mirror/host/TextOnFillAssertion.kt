package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import kotlin.math.abs
import kotlin.test.assertTrue

/** Close enough to count a pixel as the fill, far enough to tell apart the theme's greys. */
private const val PIXEL_COLOR_TOLERANCE = 0.03f

/** More of a text's box than its glyphs could cover, so the color around them is a fill. */
private const val FILL_MIN_SHARE = 0.5f

/**
 * Asserts that this text node sits on a solid background of [fill]: [fill] shows around its glyphs,
 * in most of its pixels, where text on anything else shows it in its glyphs at most.
 */
internal fun SemanticsNodeInteraction.assertTextIsOnFill(fill: Color) {
    val pixels = captureToImage().toPixelMap()
    val fillPixelCount = (0 until pixels.width).sumOf { x ->
        (0 until pixels.height).count { y ->
            val pixel = pixels[x, y]
            abs(pixel.red - fill.red) < PIXEL_COLOR_TOLERANCE && abs(pixel.green - fill.green) < PIXEL_COLOR_TOLERANCE && abs(pixel.blue - fill.blue) < PIXEL_COLOR_TOLERANCE
        }
    }
    val fillShare = fillPixelCount.toFloat() / (pixels.width * pixels.height)
    assertTrue(fillShare > FILL_MIN_SHARE, "the fill covers only $fillShare of the text's box")
}
