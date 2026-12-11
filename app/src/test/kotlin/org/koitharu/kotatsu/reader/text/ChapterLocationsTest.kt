package org.koitharu.kotatsu.reader.text

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.koitharu.kotatsu.core.exceptions.NotTextChapterException

/** Which of three places a chapter's text is read from: a book file, a downloaded chapter, or the site. */
class ChapterLocationsTest {

	private fun decide(url: String, isLocal: Boolean, pages: List<String> = emptyList()): ChapterLocation =
		runBlocking { ChapterLocations.decide(url, isLocal) { pages } }

	@Test
	fun `an EPUB chapter is its own entry`() {
		val location = decide("file+zip:///books/Dune.epub#OEBPS/ch1.xhtml", isLocal = true)
		assertEquals(ChapterLocation.Entry(ChapterSource("/books/Dune.epub", "OEBPS/ch1.xhtml")), location)
	}

	@Test
	fun `an EPUB chapter is its own entry whatever its extension`() {
		val location = decide("file+zip:///books/Old.epub#OEBPS/part1.xml", isLocal = true)
		assertEquals(ChapterLocation.Entry(ChapterSource("/books/Old.epub", "OEBPS/part1.xml")), location)
	}

	@Test
	fun `a downloaded chapter in a folder is not taken for an entry`() {
		val location = decide(
			"file:///manga/Novel#Chapter%201.cbz",
			isLocal = true,
			pages = listOf("file+zip:///manga/Novel/Chapter%201.cbz#00000000_00010000.html"),
		)
		assertEquals(
			ChapterLocation.Entry(ChapterSource("/manga/Novel/Chapter 1.cbz", "00000000_00010000.html")),
			location,
		)
	}

	@Test
	fun `a downloaded chapter is read from its page`() {
		val location = decide(
			"file:///manga/Novel/Chapter%201.cbz",
			isLocal = true,
			pages = listOf("file+zip:///manga/Novel/Chapter%201.cbz#000000000001000.html"),
		)
		assertEquals(
			ChapterLocation.Entry(ChapterSource("/manga/Novel/Chapter 1.cbz", "000000000001000.html")),
			location,
		)
	}

	@Test
	fun `a chapter of a site is remote even if its address looks like a document`() {
		assertEquals(ChapterLocation.Remote, decide("/novel/ch1.html", isLocal = false))
		assertEquals(ChapterLocation.Remote, decide("https://example.org/novel/ch1", isLocal = false))
	}

	@Test
	fun `a local chapter without text is an error`() {
		assertThrows(NotTextChapterException::class.java) {
			decide("file:///manga/X.cbz", isLocal = true, pages = listOf("zip:///manga/X.cbz#0001.png"))
		}
	}
}
