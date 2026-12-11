package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextBookSettingsTest {

	private val global = TextReaderSettings(
		fontSizePercent = 110,
		theme = TextTheme.SEPIA,
		autoscrollSpeed = 0.6f,
		speechRate = 1.4f,
		customFontName = "global.ttf",
	)

	@Test
	fun `what is written is read back`() {
		val book = TextReaderSettings(
			fontSizePercent = 150,
			lineHeight = 1.8f,
			marginDp = 28,
			justify = true,
			font = TextFont.SERIF,
			theme = TextTheme.BLACK,
			flow = TextFlow.PAGES,
			direction = TextDirection.VERTICAL,
			customFontName = "mine.otf",
		)
		val back = TextBookSettingsCodec.decode(TextBookSettingsCodec.encode(book), global)
		assertEquals(global.withLookOf(book), back)
		assertEquals(150, back.fontSizePercent)
		assertEquals(TextDirection.VERTICAL, back.direction)
		assertEquals("mine.otf", back.customFontName)
	}

	@Test
	fun `the speeds are the global ones whatever was stored`() {
		val stored = TextBookSettingsCodec.encode(TextReaderSettings(autoscrollSpeed = 0.1f, speechRate = 0.7f))
		val back = TextBookSettingsCodec.decode(stored, global)
		assertEquals(0.6f, back.autoscrollSpeed, 0f)
		assertEquals(1.4f, back.speechRate, 0f)
	}

	@Test
	fun `a missing text is the global settings`() {
		assertEquals(global, TextBookSettingsCodec.decode(null, global))
		assertEquals(global, TextBookSettingsCodec.decode("", global))
		assertEquals(global, TextBookSettingsCodec.decode("not json at all {", global))
		assertEquals(global, TextBookSettingsCodec.decode("[1,2,3]", global))
	}

	@Test
	fun `fields that are missing take the global value`() {
		val back = TextBookSettingsCodec.decode("{\"fontSize\":90}", global)
		assertEquals(90, back.fontSizePercent)
		assertEquals(TextTheme.SEPIA, back.theme)
		assertEquals("global.ttf", back.customFontName)
		assertEquals(TextDirection.AUTO, back.direction)
	}

	@Test
	fun `fields of the wrong kind or from another version are ignored`() {
		val json = "{\"fontSize\":\"big\",\"lineHeight\":null,\"theme\":\"NEON\",\"flow\":7,\"justify\":\"yes\"," +
			"\"direction\":\"DIAGONAL\",\"font\":null,\"margin\":true,\"future\":{\"a\":1},\"v\":99}"
		assertEquals(global, TextBookSettingsCodec.decode(json, global))
	}

	@Test
	fun `values out of range are pulled back`() {
		val back = TextBookSettingsCodec.decode("{\"fontSize\":9000,\"margin\":-5,\"lineHeight\":0.01}", global)
		assertEquals(TextReaderSettings.MAX_FONT_SIZE, back.fontSizePercent)
		assertEquals(TextReaderSettings.MIN_MARGIN, back.marginDp)
		assertEquals(TextReaderSettings.MIN_LINE_HEIGHT, back.lineHeight, 0f)
	}

	@Test
	fun `an explicit null font name is no custom font`() {
		val back = TextBookSettingsCodec.decode("{\"customFontName\":null}", global)
		assertNull(back.customFontName)
	}

	@Test
	fun `the look of a book goes onto the global settings and leaves the speeds`() {
		val book = TextReaderSettings(fontSizePercent = 80, flow = TextFlow.PAGES, direction = TextDirection.HORIZONTAL)
		val effective = global.withLookOf(book)
		assertEquals(80, effective.fontSizePercent)
		assertEquals(TextFlow.PAGES, effective.flow)
		assertEquals(TextDirection.HORIZONTAL, effective.direction)
		assertEquals(0.6f, effective.autoscrollSpeed, 0f)
		assertEquals(1.4f, effective.speechRate, 0f)
	}

	@Test
	fun `the format has a version`() {
		assertTrue(TextBookSettingsCodec.VERSION >= 1)
	}
}
