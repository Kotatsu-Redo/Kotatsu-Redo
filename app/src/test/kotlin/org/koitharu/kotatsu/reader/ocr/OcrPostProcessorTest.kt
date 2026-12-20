package org.koitharu.kotatsu.reader.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OcrPostProcessorTest {

    @Test
    fun `computeDetSize rounds to multiples of 32 within max side`() {
        val (w1, h1) = OcrPostProcessor.computeDetSize(1280, 640, maxSide = 640)
        assertEquals(640, w1)
        assertEquals(320, h1)
        assertEquals(0, w1 % 32)
        assertEquals(0, h1 % 32)

        val (w2, h2) = OcrPostProcessor.computeDetSize(10, 12, maxSide = 640)
        assertEquals(32, w2)
        assertEquals(32, h2)
    }

    @Test
    fun `computeRecWidth preserves aspect ratio with clamped bounds`() {
        assertEquals(48, OcrPostProcessor.computeRecWidth(10, 48))
        assertEquals(192, OcrPostProcessor.computeRecWidth(400, 100))
        assertEquals(OcrPostProcessor.REC_MAX_WIDTH, OcrPostProcessor.computeRecWidth(5000, 20))
    }

    @Test
    fun `extractTextBoxes detects components and sorts top-to-bottom left-to-right`() {
        val mapW = 64
        val mapH = 64
        val probs = FloatArray(mapW * mapH)

        // Line 1 right box: x=[36..52], y=[8..16]
        for (y in 8..16) {
            for (x in 36..52) {
                probs[y * mapW + x] = 0.9f
            }
        }
        // Line 1 left box: x=[6..24], y=[10..18]
        for (y in 10..18) {
            for (x in 6..24) {
                probs[y * mapW + x] = 0.85f
            }
        }
        // Line 2 box: x=[12..46], y=[36..44]
        for (y in 36..44) {
            for (x in 12..46) {
                probs[y * mapW + x] = 0.92f
            }
        }
        // Low-confidence noise that must be ignored
        for (y in 54..58) {
            for (x in 54..58) {
                probs[y * mapW + x] = 0.35f
            }
        }

        val boxes = OcrPostProcessor.extractTextBoxes(probs, mapW, mapH, origW = 640, origH = 640)
        assertEquals(3, boxes.size)
        // First should be top-left, second top-right, third bottom
        assertTrue(boxes[0].left < boxes[1].left)
        assertTrue(boxes[0].top < boxes[2].top)
        assertTrue(boxes[1].top < boxes[2].top)
    }

    @Test
    fun `buildAlphabet and decodeCtc collapse repeats and ignore blanks`() {
        val dictLines = listOf("A", "B", "C", " ")
        val alphabet = OcrPostProcessor.buildAlphabet(dictLines)
        // 0 = blank, 1 = A, 2 = B, 3 = C, 4 = ' ', 5 = trailing ' '
        assertEquals(6, alphabet.size)
        assertEquals("", alphabet[0])
        assertEquals("A", alphabet[1])
        assertEquals(" ", alphabet[5])

        // Sequence of argmax indices: [0, 1, 1, 0, 2, 5, 3, 3, 0] -> "AB C"
        val seq = intArrayOf(0, 1, 1, 0, 2, 5, 3, 3, 0)
        val numClasses = alphabet.size
        val probs = FloatArray(seq.size * numClasses) { 0.01f }
        seq.forEachIndexed { t, cls ->
            probs[t * numClasses + cls] = 0.95f
        }

        val decoded = OcrPostProcessor.decodeCtc(probs, seq.size, numClasses, alphabet)
        assertEquals("AB C", decoded.text)
        assertTrue(decoded.confidence > 0.9f)
    }

    @Test
    fun `joinBubbleLines de-hyphenates soft breaks but preserves double-dash interruptions`() {
        assertEquals(
            "THAT'S IMPOSSIBLE!",
            OcrPostProcessor.joinBubbleLines(listOf("THAT'S IMPOS-", "SIBLE!")),
        )
        assertEquals(
            "WAIT-- WHAT?!",
            OcrPostProcessor.joinBubbleLines(listOf("WAIT--", "WHAT?!")),
        )
        assertEquals(
            "Hold on, really?",
            OcrPostProcessor.joinBubbleLines(listOf("Hold on ,", "really ?")),
        )
    }

    @Test
    fun `normalizeMangaCase converts ALL CAPS speech bubbles to readable sentence case`() {
        assertEquals(
            "What are you doing?! I'm not giving up! I'll win.",
            OcrPostProcessor.normalizeMangaCase("WHAT ARE YOU DOING?! I'M NOT GIVING UP! I'LL WIN."),
        )
        // Mostly-caps OCR output with occasional lowercase misread letters (e.g. "WILl RISe")
        assertEquals(
            "My level will rise",
            OcrPostProcessor.normalizeMangaCase("My LEVEL WILl RISe"),
        )
        // Mixed-case text should remain untouched
        assertEquals(
            "Hello Dr. Strange, this is fine.",
            OcrPostProcessor.normalizeMangaCase("Hello Dr. Strange, this is fine."),
        )
    }

    @Test
    fun `tokenizeWords splits contractions and compounds as clickable words`() {
        val tokens = OcrPostProcessor.tokenizeWords("Don't give up, it's well-known!")
        val words = tokens.filter { it.isWord }.map { it.text }
        assertEquals(listOf("Don't", "give", "up", "it's", "well-known"), words)
        val reconstructed = tokens.joinToString("") { it.text }
        assertEquals("Don't give up, it's well-known!", reconstructed)
    }

    @Test
    fun `extractTextBoxes recovers orientation and tight rotated size for tilted signs`() {
        val mapW = 160
        val mapH = 160
        val probs = FloatArray(mapW * mapH)
        // Draw a tilted text stripe at -22 degrees (width ~80px, thickness ~8px)
        val angleRad = Math.toRadians(-22.0)
        val cosA = kotlin.math.cos(angleRad)
        val sinA = kotlin.math.sin(angleRad)
        val cx = 80.0
        val cy = 80.0
        for (y in 0 until mapH) {
            for (x in 0 until mapW) {
                val dx = x - cx
                val dy = y - cy
                val u = dx * cosA + dy * sinA
                val v = -dx * sinA + dy * cosA
                if (kotlin.math.abs(u) <= 40.0 && kotlin.math.abs(v) <= 4.0) {
                    probs[y * mapW + x] = 0.92f
                }
            }
        }

        val boxes = OcrPostProcessor.extractTextBoxes(probs, mapW, mapH, origW = 640, origH = 640)
        assertEquals(1, boxes.size)
        val box = boxes[0]
        assertTrue("Expected angle around -22 deg, got ${box.angleDeg}", box.angleDeg in -26f..-18f)
        assertTrue("Rotated height (${box.rotHeight}) should be much tighter than AABB height (${box.height})", box.rotHeight < box.height * 0.65f)
    }

    @Test
    fun `OcrModelManager validates expected pack files and sha256`() {
        val tempDir = File.createTempFile("ocr-pack-test", "").apply {
            delete()
            mkdirs()
        }
        try {
            assertFalse(OcrModelManager.isValidModelDir(tempDir, OcrLanguagePack.LATIN))
            val sampleFile = File(tempDir, "sample.txt").apply { writeText("kotatsu") }
            val hash = OcrModelManager.computeSha256(sampleFile)
            assertEquals(64, hash.length)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
