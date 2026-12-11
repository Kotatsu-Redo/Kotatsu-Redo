package org.koitharu.kotatsu.local.data.importer.txt

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset

class TextDecodingTest {

	private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

	@Test
	fun utf8Bom() {
		val data = bytes(0xEF, 0xBB, 0xBF) + "héllo".toByteArray(Charsets.UTF_8)
		assertEquals("héllo", TextDecoding.decode(data))
	}

	@Test
	fun utf16LittleEndianBom() {
		val data = bytes(0xFF, 0xFE) + "héllo".toByteArray(Charsets.UTF_16LE)
		assertEquals("héllo", TextDecoding.decode(data))
	}

	@Test
	fun utf16BigEndianBom() {
		val data = bytes(0xFE, 0xFF) + "héllo".toByteArray(Charsets.UTF_16BE)
		assertEquals("héllo", TextDecoding.decode(data))
	}

	@Test
	fun utf8WithoutBom() {
		val text = "Привет, 世界, café"
		assertEquals(text, TextDecoding.decode(text.toByteArray(Charsets.UTF_8)))
	}

	@Test
	fun invalidUtf8FallsBackToWindows1252() {
		// 0xE9 alone is "é" in windows-1252 and a broken sequence in UTF-8
		val data = "caf".toByteArray() + bytes(0xE9)
		assertEquals("café", TextDecoding.decode(data))
	}

	@Test
	fun detectorGuessIsUsedWhenUtf8Fails() {
		val shiftJis = Charset.forName("Shift_JIS")
		val text = "こんにちは世界"
		val data = text.toByteArray(shiftJis)
		assertEquals(text, TextDecoding.decode(data) { shiftJis })
	}

	@Test
	fun detectorThatFailsOrCannotDecodeIsIgnored() {
		val data = "caf".toByteArray() + bytes(0xE9)
		assertEquals("café", TextDecoding.decode(data) { error("no detector") })
		// A guess that cannot read the file is no better than none
		assertEquals("café", TextDecoding.decode(data) { Charset.forName("US-ASCII") })
	}
}
