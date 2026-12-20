package org.koitharu.kotatsu.reader.ocr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.get

/**
 * Samples the border pixels around a speech bubble in the source bitmap to pick a clean,
 * matching fill color and high-contrast text color (e.g. white fill + dark text for normal
 * speech bubbles, dark fill + light text for dark thought bubbles) with zero neural models.
 */
object BubbleStyleSampler {

    data class BubbleStyle(
        @ColorInt val backgroundColor: Int,
        @ColorInt val textColor: Int,
        @ColorInt val borderColor: Int,
    )

    fun sample(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): BubbleStyle {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 2 || h <= 2) {
            return defaultLightStyle()
        }
        val x0 = (left - 3).coerceIn(0, w - 1)
        val x1 = (right + 3).coerceIn(x0, w - 1)
        val y0 = (top - 3).coerceIn(0, h - 1)
        val y1 = (bottom + 3).coerceIn(y0, h - 1)

        val samples = IntArray(48)
        var count = 0
        val stepX = ((x1 - x0) / 10).coerceAtLeast(1)
        val stepY = ((y1 - y0) / 10).coerceAtLeast(1)

        // Sample top and bottom edges around the text block
        var x = x0
        while (x <= x1 && count < samples.size) {
            samples[count++] = bitmap[x, y0]
            if (count < samples.size) samples[count++] = bitmap[x, y1]
            x += stepX
        }
        // Sample left and right edges
        var y = y0
        while (y <= y1 && count < samples.size) {
            samples[count++] = bitmap[x0, y]
            if (count < samples.size) samples[count++] = bitmap[x1, y]
            y += stepY
        }

        if (count == 0) return defaultLightStyle()

        // Pick median pixel by luminance so stray black lettering/borders don't bias the fill
        val lumaPacked = LongArray(count)
        for (i in 0 until count) {
            val px = samples[i]
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            val luma = (299 * r + 587 * g + 114 * b) / 1000
            lumaPacked[i] = (luma.toLong() shl 32) or (px.toLong() and 0xFFFFFFFFL)
        }
        lumaPacked.sort()
        val medianEntry = lumaPacked[count / 2]
        val medianLuma = (medianEntry ushr 32).toInt()
        val medianColor = (medianEntry and 0xFFFFFFFFL).toInt()

        return if (medianLuma >= 128) {
            // Light speech bubble: opaque fill matching the sampled tone so original lettering never ghosts through
            val r = Color.red(medianColor)
            val g = Color.green(medianColor)
            val b = Color.blue(medianColor)
            val isNearWhite = r >= 225 && g >= 225 && b >= 225
            BubbleStyle(
                backgroundColor = if (isNearWhite) {
                    Color.rgb(r.coerceAtLeast(246), g.coerceAtLeast(246), b.coerceAtLeast(246))
                } else {
                    Color.rgb(r, g, b)
                },
                textColor = Color.rgb(18, 18, 22),
                borderColor = if (isNearWhite) Color.TRANSPARENT else Color.argb(36, 0, 0, 0),
            )
        } else {
            // Dark thought/narration bubble: opaque dark fill with crisp light lettering
            val r = Color.red(medianColor).coerceAtMost(32)
            val g = Color.green(medianColor).coerceAtMost(32)
            val b = Color.blue(medianColor).coerceAtMost(36)
            BubbleStyle(
                backgroundColor = Color.rgb(r, g, b),
                textColor = Color.rgb(245, 245, 248),
                borderColor = Color.TRANSPARENT,
            )
        }
    }

    private fun defaultLightStyle() = BubbleStyle(
        backgroundColor = Color.rgb(252, 252, 252),
        textColor = Color.rgb(18, 18, 22),
        borderColor = Color.TRANSPARENT,
    )
}
