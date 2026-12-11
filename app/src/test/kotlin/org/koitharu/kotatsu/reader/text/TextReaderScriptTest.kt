package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The script sits in a Kotlin raw string, so it may hold neither a dollar sign nor a backslash. */
class TextReaderScriptTest {

	@Test
	fun `the script has no characters a raw string would change`() {
		assertFalse(TextReaderScript.SOURCE.contains('$'))
		assertFalse(TextReaderScript.SOURCE.contains('\\'))
	}

	@Test
	fun `the script offers what the app calls`() {
		for (name in listOf("setHighlights", "showMatch", "selection", "clearSelection", "goTo")) {
			assertTrue(name, TextReaderScript.SOURCE.contains("$name:"))
		}
	}

	@Test
	fun `vertical scrolling goes through its own container`() {
		val source = TextReaderScript.SOURCE
		assertTrue(source.contains("function syncWrapper()"))
		assertTrue(source.contains("'kr-vs'"))
		// The only places that read the page's own sideways scroll are the helpers and the paged layouts
		assertEquals(3, Regex("window\\.pageXOffset").findAll(source).count())
		assertFalse(source.contains("window.scrollBy(-"))
	}

	@Test
	fun `the script knows the direction of the text`() {
		val source = TextReaderScript.SOURCE
		// What the app hands over at the start and when the settings change
		assertTrue(source.contains("config.direction"))
		assertTrue(source.contains("config.bookVertical"))
		assertTrue(source.contains("setCss: function (css, newPaged, direction)"))
		// The marks the style sheet is written against
		assertTrue(source.contains("'kr-v'"))
		assertTrue(source.contains("'kr-h'"))
	}
}
