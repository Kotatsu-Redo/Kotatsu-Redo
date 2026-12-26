package org.koitharu.kotatsu.reader.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatchTranslatorTest {

    @Test
    fun `buildChatCompletionsUrl normalizes trailing slash and full endpoint`() {
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            BatchTranslator.buildChatCompletionsUrl("https://api.openai.com/v1/"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            BatchTranslator.buildChatCompletionsUrl("https://generativelanguage.googleapis.com/v1beta/openai"),
        )
        assertEquals(
            "http://localhost:11434/v1/chat/completions",
            BatchTranslator.buildChatCompletionsUrl("http://localhost:11434/v1/chat/completions"),
        )
    }

    @Test
    fun `parseAiBatchResponse strips markdown fences and validates count`() {
        val raw = """
            ```json
            ["Para alguém como eu...", "Nunca sonhei que fosse possível."]
            ```
        """.trimIndent()
        val parsed = BatchTranslator.parseAiBatchResponse(raw, expectedSize = 2)
        assertEquals(listOf("Para alguém como eu...", "Nunca sonhei que fosse possível."), parsed)

        // Mismatched length must return null so caller falls back safely
        assertNull(BatchTranslator.parseAiBatchResponse(raw, expectedSize = 3))
    }

    @Test
    fun `buildMarkedBatch and parseMarkedBatch survive whitespace around markers`() {
        val inputs = listOf("Hello!", "Watch out!", "Let's go.")
        val marked = BatchTranslator.buildMarkedBatch(inputs)
        assertEquals("[[[0]]]\nHello!\n\n[[[1]]]\nWatch out!\n\n[[[2]]]\nLet's go.", marked)

        // Simulated Google Translate output with extra spaces inside brackets
        val simulatedOutput = "[ [ [ 0 ] ] ] Olá!\n\n[[[1]]] Cuidado!\n\n[[[ 2 ]]] Vamos lá."
        val parsed = BatchTranslator.parseMarkedBatch(simulatedOutput, expectedSize = 3)
        assertEquals(listOf("Olá!", "Cuidado!", "Vamos lá."), parsed)

        // Missing marker must return null to trigger safe per-bubble fallback
        assertNull(BatchTranslator.parseMarkedBatch("[[[0]]] Olá!\n[[[1]]] Cuidado!", expectedSize = 3))
    }
}
