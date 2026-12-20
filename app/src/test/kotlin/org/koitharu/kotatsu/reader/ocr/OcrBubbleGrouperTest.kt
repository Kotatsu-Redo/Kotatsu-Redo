package org.koitharu.kotatsu.reader.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrBubbleGrouperTest {

    @Test
    fun `groups stacked lines inside one bubble and keeps separate bubbles apart`() {
        val lines = listOf(
            // Bubble 1 (top-left, 3 stacked lines)
            OcrBubbleGrouper.RecognizedLineBox(100, 100, 320, 130, "FOR SOMEONE", 0.95f),
            OcrBubbleGrouper.RecognizedLineBox(90, 136, 330, 166, "LIKE ME TO BE IN", 0.94f),
            OcrBubbleGrouper.RecognizedLineBox(110, 172, 310, 202, "THIS SITUATION-", 0.92f),
            // Bubble 2 (bottom-right, far below)
            OcrBubbleGrouper.RecognizedLineBox(500, 520, 720, 550, "I NEVER EVEN", 0.91f),
            OcrBubbleGrouper.RecognizedLineBox(510, 558, 710, 588, "DREAMED POSSIBLE.", 0.90f),
        )

        val bubbles = OcrBubbleGrouper.groupIntoBubbles(lines)
        assertEquals(2, bubbles.size)
        assertEquals("For someone like me to be in this situation-", bubbles[0].text)
        assertEquals(90, bubbles[0].left)
        assertEquals(100, bubbles[0].top)
        assertEquals(330, bubbles[0].right)
        assertEquals(202, bubbles[0].bottom)
        assertEquals(3, bubbles[0].lineCount)

        assertEquals("I never even dreamed possible.", bubbles[1].text)
        assertEquals(2, bubbles[1].lineCount)
    }

    @Test
    fun `does not merge giant SFX text with normal dialogue lines`() {
        val lines = listOf(
            // Giant SFX right above a small dialogue bubble
            OcrBubbleGrouper.RecognizedLineBox(100, 100, 360, 210, "THUD", 0.88f),
            OcrBubbleGrouper.RecognizedLineBox(120, 225, 310, 250, "Watch out!", 0.93f),
        )

        val bubbles = OcrBubbleGrouper.groupIntoBubbles(lines)
        assertEquals(2, bubbles.size)
    }

    @Test
    fun `filters low-confidence noise and stray punctuation`() {
        val lines = listOf(
            OcrBubbleGrouper.RecognizedLineBox(10, 10, 30, 30, "...", 0.90f),
            OcrBubbleGrouper.RecognizedLineBox(20, 20, 90, 45, "-0/100", 0.95f),
            OcrBubbleGrouper.RecognizedLineBox(40, 40, 60, 60, "x", 0.90f),
            OcrBubbleGrouper.RecognizedLineBox(80, 80, 200, 110, "garbage", 0.20f),
            OcrBubbleGrouper.RecognizedLineBox(100, 200, 260, 230, "RUN!", 0.92f),
        )

        val bubbles = OcrBubbleGrouper.groupIntoBubbles(lines)
        assertEquals(1, bubbles.size)
        assertTrue(bubbles[0].text.equals("Run!", ignoreCase = true))
    }
}
