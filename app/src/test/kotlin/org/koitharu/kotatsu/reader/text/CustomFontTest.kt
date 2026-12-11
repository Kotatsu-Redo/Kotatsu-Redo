package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class CustomFontTest {

	@get:Rule
	val folder = TemporaryFolder()

	private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

	private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

	@Test
	fun `every font signature is accepted`() {
		assertTrue(CustomFont.isFontHeader(bytes(0, 1, 0, 0, 9, 9)))
		assertTrue(CustomFont.isFontHeader(ascii("true")))
		assertTrue(CustomFont.isFontHeader(ascii("OTTO")))
		assertTrue(CustomFont.isFontHeader(ascii("ttcf")))
		assertTrue(CustomFont.isFontHeader(ascii("wOFF")))
		assertTrue(CustomFont.isFontHeader(ascii("wOF2")))
	}

	@Test
	fun `too short and unrelated files are refused`() {
		assertFalse(CustomFont.isFontHeader(ByteArray(0)))
		assertFalse(CustomFont.isFontHeader(bytes(0, 1, 0)))
		assertFalse(CustomFont.isFontHeader(ascii("OTT")))
		// A full header that was only partly filled in does not count
		assertFalse(CustomFont.isFontHeader(ascii("OTTO"), length = 3))
		assertFalse(CustomFont.isFontHeader(ascii("<htm")))
		assertFalse(CustomFont.isFontHeader(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
		assertFalse(CustomFont.isFontHeader(ascii("PK\u0003\u0004")))
		assertFalse(CustomFont.isFontHeader(ascii("ottO")))
	}

	@Test
	fun `a font that is too big is refused whatever it holds`() {
		val header = ascii("OTTO")
		assertEquals(FontCheck.OK, CustomFont.check(header, 4, 1000))
		assertEquals(FontCheck.OK, CustomFont.check(header, 4, CustomFont.MAX_SIZE))
		assertEquals(FontCheck.TOO_BIG, CustomFont.check(header, 4, CustomFont.MAX_SIZE + 1))
		assertEquals(FontCheck.NOT_A_FONT, CustomFont.check(ascii("junk"), 4, 1000))
		assertEquals(FontCheck.NOT_A_FONT, CustomFont.check(ByteArray(4), 2, 2))
	}

	@Test
	fun `the type follows the signature`() {
		assertEquals("font/woff", CustomFont.mimeType(ascii("wOFF")))
		assertEquals("font/woff2", CustomFont.mimeType(ascii("wOF2")))
		assertEquals("font/otf", CustomFont.mimeType(ascii("OTTO")))
		assertEquals("font/ttf", CustomFont.mimeType(bytes(0, 1, 0, 0)))
		assertEquals("font/ttf", CustomFont.mimeType(ByteArray(0)))
	}

	@Test
	fun `a font is copied into the fonts folder`() {
		val payload = ascii("OTTO") + ByteArray(5000) { it.toByte() }
		assertEquals(FontCheck.OK, CustomFont.install(ByteArrayInputStream(payload), folder.root))
		val file = CustomFont.file(folder.root)
		assertEquals(File(File(folder.root, "fonts"), "reader-font"), file)
		assertArrayEquals(payload, file.readBytes())
		assertTrue(CustomFont.version(file) != null)
		assertFalse(File(file.parentFile, "reader-font.tmp").exists())
	}

	@Test
	fun `a new font replaces the earlier one and gets a new version`() {
		assertEquals(FontCheck.OK, CustomFont.install(ByteArrayInputStream(ascii("wOFF-one")), folder.root))
		val file = CustomFont.file(folder.root)
		val first = CustomFont.version(file)!!
		assertEquals(FontCheck.OK, CustomFont.install(ByteArrayInputStream(ascii("wOF2-two")), folder.root))
		assertEquals("wOF2-two", file.readText())
		assertTrue(CustomFont.version(file)!! > first)
	}

	@Test
	fun `a refused file leaves the earlier font as it was`() {
		assertEquals(FontCheck.OK, CustomFont.install(ByteArrayInputStream(ascii("OTTO-keep")), folder.root))
		val file = CustomFont.file(folder.root)
		val version = CustomFont.version(file)
		assertEquals(FontCheck.NOT_A_FONT, CustomFont.install(ByteArrayInputStream(ascii("<html>")), folder.root))
		assertEquals(FontCheck.NOT_A_FONT, CustomFont.install(ByteArrayInputStream(ascii("ab")), folder.root))
		assertEquals(FontCheck.NOT_A_FONT, CustomFont.install(ByteArrayInputStream(ByteArray(0)), folder.root))
		assertEquals("OTTO-keep", file.readText())
		assertEquals(version, CustomFont.version(file))
		assertFalse(File(file.parentFile, "reader-font.tmp").exists())
	}

	@Test
	fun `a file that grows past the limit is refused while it is read`() {
		val big = object : java.io.InputStream() {
			private var sent = 0L
			private val magic = ascii("OTTO")

			override fun read(): Int = throw UnsupportedOperationException()

			override fun read(b: ByteArray, off: Int, len: Int): Int {
				if (sent > CustomFont.MAX_SIZE + 4096) return -1
				for (i in 0 until len) {
					b[off + i] = if (sent + i < 4) magic[(sent + i).toInt()] else 0
				}
				sent += len
				return len
			}
		}
		assertEquals(FontCheck.TOO_BIG, CustomFont.install(big, folder.root))
		assertNull(CustomFont.version(CustomFont.file(folder.root)))
		assertFalse(File(CustomFont.file(folder.root).parentFile, "reader-font.tmp").exists())
	}

	@Test
	fun `no file means no version`() {
		assertNull(CustomFont.version(File(folder.root, "missing")))
		val empty = folder.newFile("empty")
		assertNull(CustomFont.version(empty))
	}
}
