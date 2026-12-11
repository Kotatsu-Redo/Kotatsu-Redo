package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextReaderStyleTest {

	@Test
	fun `out of range settings are pulled back`() {
		val s = TextReaderSettings(fontSizePercent = 500, lineHeight = 0.1f, marginDp = -4).coerced()
		assertEquals(200, s.fontSizePercent)
		assertEquals(1.2f, s.lineHeight, 0f)
		assertEquals(0, s.marginDp)
	}

	@Test
	fun `colours of the theme override the book's`() {
		val css = TextReaderStyle.css(TextReaderSettings(theme = TextTheme.SEPIA), isAppNight = true)
		assertTrue(css.contains("#F4ECD8 !important"))
		assertTrue(css.contains("body *{background:transparent !important;color:#5B4636 !important}"))
	}

	@Test
	fun `following the app picks light or dark`() {
		assertEquals(0xFFFFFF, TextReaderStyle.palette(TextTheme.APP, isAppNight = false).background)
		assertEquals(0x1E1E1E, TextReaderStyle.palette(TextTheme.APP, isAppNight = true).background)
	}

	@Test
	fun `font and justification are only forced when asked for`() {
		val plain = TextReaderStyle.css(TextReaderSettings(), isAppNight = false)
		assertFalse(plain.contains("font-family"))
		assertFalse(plain.contains("justify"))
		val styled = TextReaderStyle.css(TextReaderSettings(font = TextFont.SERIF, justify = true), isAppNight = false)
		assertTrue(styled.contains("font-family:Georgia"))
		assertTrue(styled.contains("text-align:justify"))
	}

	@Test
	fun `a custom font is declared from the reserved address and used for the text`() {
		val css = TextReaderStyle.css(
			TextReaderSettings(font = TextFont.CUSTOM),
			isAppNight = false,
			customFontVersion = 1234L,
		)
		assertTrue(css.contains("@font-face{font-family:\"kr-custom\";src:url(\"https://book.invalid/.kr/font?v=1234\")}"))
		assertTrue(css.contains("font-family:\"kr-custom\","))
	}

	@Test
	fun `the custom font is only declared when it is chosen`() {
		for (font in listOf(TextFont.BOOK, TextFont.SERIF, TextFont.SANS)) {
			val css = TextReaderStyle.css(TextReaderSettings(font = font), isAppNight = false, customFontVersion = 5L)
			assertFalse(css.contains("@font-face"))
			assertFalse(css.contains("kr-custom"))
		}
	}

	@Test
	fun `a custom font without a file looks like the book's own`() {
		val missing = TextReaderStyle.css(TextReaderSettings(font = TextFont.CUSTOM), isAppNight = false)
		val book = TextReaderStyle.css(TextReaderSettings(font = TextFont.BOOK), isAppNight = false)
		assertEquals(book, missing)
		assertFalse(missing.contains("kr-custom"))
	}

	@Test
	fun `the page starts below the status bar`() {
		val css = TextReaderStyle.css(TextReaderSettings(marginDp = 20), isAppNight = false, insetTopDp = 24, insetBottomDp = 16)
		assertTrue(css.contains("padding:32px 20px 24px 20px !important"))
	}

	@Test
	fun `the layout is columns only in page mode`() {
		val scroll = TextReaderStyle.css(TextReaderSettings(), isAppNight = false)
		assertFalse(scroll.contains("column-width"))
		val pages = TextReaderStyle.css(TextReaderSettings(flow = TextFlow.PAGES, marginDp = 16), isAppNight = false)
		// The gap is the two margins, so that the columns sit exactly one screen apart
		assertTrue(pages.contains("column-width:calc(100vw - 32px)"))
		assertTrue(pages.contains("column-gap:32px"))
		assertTrue(pages.contains(".kr-nav{display:none"))
	}

	@Test
	fun `the block being read is marked in the colour of links`() {
		val css = TextReaderStyle.css(TextReaderSettings(theme = TextTheme.DARK), isAppNight = false)
		assertTrue(css.contains("body *.kr-speaking{background:#8AB4F833 !important"))
	}

	@Test
	fun `stored names of the reading mode are read safely`() {
		assertEquals(TextFlow.PAGES, TextFlow.fromName("PAGES"))
		assertEquals(TextFlow.SCROLL, TextFlow.fromName("SCROLL"))
		assertEquals(TextFlow.SCROLL, TextFlow.fromName(null))
		assertEquals(TextFlow.SCROLL, TextFlow.fromName("BOOKLET"))
	}

	@Test
	fun `speech rate and autoscroll speed stay in range`() {
		val low = TextReaderSettings(speechRate = 0.1f, autoscrollSpeed = -2f).coerced()
		assertEquals(0.5f, low.speechRate, 0f)
		assertEquals(0f, low.autoscrollSpeed, 0f)
		val high = TextReaderSettings(speechRate = 9f, autoscrollSpeed = 3f).coerced()
		assertEquals(2f, high.speechRate, 0f)
		assertEquals(1f, high.autoscrollSpeed, 0f)
	}

	@Test
	fun `horizontal scroll mode prevents sideways scrolling without affecting vertical or paged layouts`() {
		val scroll = TextReaderStyle.css(TextReaderSettings(flow = TextFlow.SCROLL), isAppNight = false)
		assertTrue(scroll.contains("html:not(.kr-v){margin:0 !important;padding:0 !important;width:100% !important;max-width:100% !important;overflow-x:hidden !important}"))
		assertTrue(scroll.contains("html:not(.kr-v) body{width:100% !important;max-width:100% !important;min-width:0 !important;height:auto !important;max-height:none !important;overflow-x:hidden !important;overflow-x:clip !important;overflow-wrap:break-word !important}"))
		assertTrue(scroll.contains("html:not(.kr-v) body *{box-sizing:border-box !important;max-width:100% !important}"))

		val pages = TextReaderStyle.css(TextReaderSettings(flow = TextFlow.PAGES), isAppNight = false)
		assertFalse(pages.contains("overflow-x:clip"))
		assertTrue(pages.contains("html:not(.kr-v) body *{box-sizing:border-box !important;max-width:100% !important}"))
	}
}
