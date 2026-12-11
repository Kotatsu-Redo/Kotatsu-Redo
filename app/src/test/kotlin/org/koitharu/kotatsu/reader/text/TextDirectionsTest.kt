package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDirectionsTest {

	@Test
	fun `languages are told by their first part`() {
		assertEquals("ja", TextLanguages.primary("ja-JP"))
		assertEquals("zh", TextLanguages.primary("ZH_cn"))
		assertEquals("en", TextLanguages.primary(" en "))
		assertNull(TextLanguages.primary(""))
		assertNull(TextLanguages.primary(null))
		assertNull(TextLanguages.primary("-US"))
		assertNull(TextLanguages.primary("12"))
	}

	@Test
	fun `chinese japanese and korean are told from the rest`() {
		for (tag in listOf("ja", "ja-JP", "zh", "zh-Hant-TW", "zh_CN", "ko", "jpn", "zho")) {
			assertTrue(tag, TextLanguages.isCjk(tag))
		}
		for (tag in listOf("en", "fr", "ar", "he", "ru", "", null)) {
			assertFalse(tag.toString(), TextLanguages.isCjk(tag))
		}
	}

	@Test
	fun `a book turned from the right in a vertical language is vertical`() {
		assertTrue(TextDirections.bookAsksVertical(TextBookInfo("ja", pageProgressionRtl = true)))
		assertTrue(TextDirections.bookAsksVertical(TextBookInfo("zh-TW", pageProgressionRtl = true)))
	}

	@Test
	fun `a right to left book in another language, or a japanese one that is not, is not`() {
		assertFalse(TextDirections.bookAsksVertical(TextBookInfo("ar", pageProgressionRtl = true)))
		assertFalse(TextDirections.bookAsksVertical(TextBookInfo("he", pageProgressionRtl = true)))
		assertFalse(TextDirections.bookAsksVertical(TextBookInfo("ja", pageProgressionRtl = false)))
		assertFalse(TextDirections.bookAsksVertical(TextBookInfo(null, pageProgressionRtl = true)))
		assertFalse(TextDirections.bookAsksVertical(null))
	}

	@Test
	fun `stored names of the direction are read safely`() {
		assertEquals(TextDirection.VERTICAL, TextDirection.fromName("VERTICAL"))
		assertEquals(TextDirection.HORIZONTAL, TextDirection.fromName("HORIZONTAL"))
		assertEquals(TextDirection.AUTO, TextDirection.fromName(null))
		assertEquals(TextDirection.AUTO, TextDirection.fromName("SIDEWAYS"))
		assertEquals("vertical", TextDirection.VERTICAL.scriptName)
	}

	@Test
	fun `vertical rules only apply under the marks the script sets`() {
		val css = TextReaderStyle.css(TextReaderSettings(), isAppNight = false)
		for (line in css.lines().filter { it.contains("writing-mode") }) {
			assertTrue(line, line.startsWith("html.kr-v") || line.startsWith("html.kr-h"))
		}
		assertTrue(css.contains("html.kr-v body{height:100vh !important"))
		assertTrue(css.contains("html.kr-h body *{writing-mode:horizontal-tb !important}"))
	}

	@Test
	fun `vertical text is set away from the ends of its lines by the margin`() {
		val css = TextReaderStyle.css(TextReaderSettings(marginDp = 20), isAppNight = false, insetTopDp = 24, insetBottomDp = 16)
		assertTrue(css.contains("html.kr-v body{height:100vh !important;padding:52px 16px 44px 16px !important}"))
	}

	@Test
	fun `vertical pages are columns stacked down the page`() {
		val scroll = TextReaderStyle.css(TextReaderSettings(), isAppNight = false)
		assertFalse(scroll.contains("column-width"))
		val pages = TextReaderStyle.css(
			TextReaderSettings(flow = TextFlow.PAGES, marginDp = 16),
			isAppNight = false,
			insetTopDp = 24,
			insetBottomDp = 16,
		)
		// Each column is one screen high less the two ends of the lines, and the gap is those ends, so that the columns
		// lie exactly one screen height apart
		assertTrue(pages.contains("html.kr-v body{width:100vw !important;column-width:calc(100vh - 88px)"))
		assertTrue(pages.contains("column-gap:88px"))
		// The horizontal page rules are still there for the books that are not vertical
		assertTrue(pages.contains("body{height:100vh !important;column-width:calc(100vw - 32px)"))
	}

	@Test
	fun `a book that is not vertical gets the style it had`() {
		val css = TextReaderStyle.css(TextReaderSettings(), isAppNight = false)
		val untouched = css.lines().filterNot { it.startsWith("html.kr-") }
		assertFalse(untouched.any { it.contains("writing-mode") })
	}

	@Test
	fun `speech language is detected from book text and never falls back to app locale`() {
		val englishSample = "The wind was blowing through the trees and she said that they would not have to wait for him."
		val frenchSample = "Les rues dans cette ville étaient calmes mais nous avons vu une lumière pour tout le monde."
		assertEquals("en", TextLanguages.detectFromText(englishSample))
		assertEquals("fr", TextLanguages.detectFromText(frenchSample))
		assertEquals("ja", TextLanguages.detectFromText("吾輩は猫である。名前はまだ無い。"))
		assertEquals("ko", TextLanguages.detectFromText("안녕하세요 반갑습니다 오늘은 날씨가 좋습니다."))

		// Even with missing or mismatched metadata, real chapter text wins
		assertEquals("en", TextLanguages.resolveForSpeech("fr", null, "fr", englishSample))
		assertEquals("en", TextLanguages.resolveForSpeech(null, null, null, englishSample))
		// Short ambiguous title falls back to book -> chapter -> source -> "na" (never system locale)
		assertEquals("en", TextLanguages.resolveForSpeech("en-US", null, null, "Prologue"))
		assertEquals("fr", TextLanguages.resolveForSpeech("und", "fr-FR", null, "Chapter 1"))
		assertEquals("en", TextLanguages.resolveForSpeech(null, null, "en", "Chapter 1"))
		assertEquals("na", TextLanguages.resolveForSpeech(null, null, null, "Chapter 1"))
	}
}
