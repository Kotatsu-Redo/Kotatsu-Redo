package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/** Which entry of the book an address the WebView asks for stands for. */
class BookPathsTest {

	/** What the browser does with a relative address in a chapter shown under [BookPaths.entryUrl]. */
	private fun resolve(chapterEntry: String, relative: String): String =
		URI(BookPaths.entryUrl(chapterEntry)).resolve(relative).toString()

	@Test
	fun `a path with dots is resolved against the chapter's folder`() {
		val url = resolve("OEBPS/text/ch1.xhtml", "../images/a.png")
		assertEquals("OEBPS/images/a.png", BookPaths.entryOf(url))
	}

	@Test
	fun `a path next to the chapter stays in its folder`() {
		assertEquals("OEBPS/text/ch2.xhtml", BookPaths.entryOf(resolve("OEBPS/text/ch1.xhtml", "ch2.xhtml#end")))
		assertEquals("end", BookPaths.fragmentOf(resolve("OEBPS/text/ch1.xhtml", "ch2.xhtml#end")))
	}

	@Test
	fun `a chapter at the root of the book`() {
		assertEquals("img/a.png", BookPaths.entryOf(resolve("ch1.xhtml", "img/a.png")))
	}

	@Test
	fun `spaces and accents in names survive the round trip`() {
		val entry = "OEBPS/Text/Chapitre é 1.xhtml"
		assertEquals(entry, BookPaths.entryOf(BookPaths.entryUrl(entry)))
		val image = resolve(entry, "../Images/%C3%A7a%20va.png")
		assertEquals("OEBPS/Images/ça va.png", BookPaths.entryOf(image))
	}

	@Test
	fun `a path that climbs out of the archive is refused`() {
		assertNull(BookPaths.entryOf("https://book.invalid/../../etc/passwd"))
		assertNull(BookPaths.normalize("a/../../b"))
	}

	@Test
	fun `other hosts and schemes are not the book's`() {
		assertNull(BookPaths.entryOf("https://example.com/OEBPS/a.png"))
		assertNull(BookPaths.entryOf("http://book.invalid/OEBPS/a.png"))
		assertNull(BookPaths.entryOf("file:///etc/passwd"))
		assertNull(BookPaths.entryOf("https://book.invalid.evil.example/a.png"))
	}

	@Test
	fun `the chapter address gives the file and the entry`() {
		val source = BookPaths.parseChapterUrl("file+zip:///storage/emulated/0/Books/Dune.epub#OEBPS/text/ch1.xhtml")
		assertEquals(ChapterSource("/storage/emulated/0/Books/Dune.epub", "OEBPS/text/ch1.xhtml"), source)
		assertNull(BookPaths.parseChapterUrl("file+zip:///storage/Dune.epub"))
	}

	@Test
	fun `the reader's font has a reserved address that is never an entry of the book`() {
		val url = BookPaths.fontUrl(42L)
		assertEquals("https://book.invalid/.kr/font?v=42", url)
		assertTrue(BookPaths.isFontUrl(url))
		assertTrue(BookPaths.isFontUrl("https://book.invalid/.kr/font"))
		assertTrue(BookPaths.isFontUrl("https://BOOK.invalid/a/../.kr/font?v=1"))
		assertNull(BookPaths.entryOf(url))
		assertFalse(BookPaths.isFontUrl("https://book.invalid/.kr/font2"))
		assertFalse(BookPaths.isFontUrl("https://book.invalid/OEBPS/.kr/font"))
		assertFalse(BookPaths.isFontUrl("https://example.org/.kr/font"))
		assertFalse(BookPaths.isFontUrl("http://book.invalid/.kr/font"))
		assertEquals("OEBPS/a.png", BookPaths.entryOf("https://book.invalid/OEBPS/a.png"))
	}

	@Test
	fun `types follow the extension`() {
		assertEquals("image/jpeg", BookPaths.mimeType("a/b/c.JPG"))
		assertEquals("text/css", BookPaths.mimeType("style.css"))
		assertEquals("font/woff2", BookPaths.mimeType("f.woff2"))
		assertEquals("application/octet-stream", BookPaths.mimeType("noextension"))
	}
}
