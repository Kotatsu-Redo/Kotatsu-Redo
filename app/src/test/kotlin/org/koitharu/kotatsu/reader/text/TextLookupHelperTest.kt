package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TextLookupHelperTest {

    @Test
    fun `resolveTargetLanguage uses configured value when non-blank`() {
        assertEquals("pt", TextLookupHelper.resolveTargetLanguage("pt"))
        assertEquals("zh-CN", TextLookupHelper.resolveTargetLanguage("  zh-CN  "))
    }

    @Test
    fun `resolveTargetLanguage falls back to device locale when blank or null`() {
        val expected = Locale.getDefault().language.ifBlank { "en" }
        assertEquals(expected, TextLookupHelper.resolveTargetLanguage(null))
        assertEquals(expected, TextLookupHelper.resolveTargetLanguage(""))
        assertEquals(expected, TextLookupHelper.resolveTargetLanguage("   "))
    }

    @Test
    fun `parseTranslateJson extracts translated sentence and source language`() {
        val sampleJson = """[[["O que você está fazendo?","What are you doing?",null,null,10]],null,"en"]"""
        val parsed = TextLookupHelper.parseTranslateJson(sampleJson)
        assertNotNull(parsed)
        assertTrue(parsed!!.contains("O que você está fazendo?"))
        assertTrue(parsed.contains("EN →"))
    }
}
