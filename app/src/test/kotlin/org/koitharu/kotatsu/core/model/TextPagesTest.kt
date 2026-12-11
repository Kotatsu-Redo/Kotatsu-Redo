package org.koitharu.kotatsu.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.MangaPage

class TextPagesTest {

	@Test
	fun zipEntryOfABookIsText() {
		assertTrue(isTextPageUrl("file+zip:///storage/books/a.epub#OEBPS/ch1.xhtml"))
		assertTrue(isTextPageUrl("file+zip:///storage/books/a.epub#text/ch%202.HTML"))
		assertTrue(isTextPageUrl("file+zip:///storage/books/a.epub#a/b.htm"))
		assertTrue(isTextPageUrl("file+zip:///storage/books/a.zip#notes.txt"))
	}

	@Test
	fun fileAddressIsText() {
		assertTrue(isTextPageUrl("file:///storage/books/chapter.xhtml?x=1"))
		assertTrue(isTextPageUrl("zip:///storage/books/a.epub#ch1.xhtml"))
		assertTrue(isTextPageUrl("cbz:///storage/manga/a.cbz#00000000_00010000.html"))
	}

	@Test
	fun relativeSiteAddressIsNotText() {
		// What parsers such as MangaTown return for a page whose picture is found later
		assertFalse(isTextPageUrl("/manga/some_title/c001/2.html"))
		assertFalse(isTextPageUrl("chapter/2.htm"))
		assertFalse(isTextPageUrl("/storage/books/chapter.txt"))
	}

	@Test
	fun zipEntryAddresses() {
		assertTrue(isZipEntryAddress("file+zip:///b/a.epub#OEBPS/ch1.xml"))
		assertTrue(isZipEntryAddress("zip:///b/a.epub#ch1.xhtml"))
		assertFalse(isZipEntryAddress("file+zip:///b/a.cbz"))
		assertFalse(isZipEntryAddress("file:///manga/Novel#Chapter 1.cbz"))
		assertFalse(isZipEntryAddress("https://site.example/a#b"))
	}

	@Test
	fun dataTextUrlIsText() {
		assertTrue(isTextPageUrl("data:text/plain;charset=utf-8,Hello"))
		assertTrue(isTextPageUrl("data:text/html;base64,PHA+PC9wPg=="))
	}

	@Test
	fun imagesAreNotText() {
		assertFalse(isTextPageUrl("file+zip:///storage/manga/a.cbz#001.jpg"))
		assertFalse(isTextPageUrl("file+zip:///storage/books/a.epub#OEBPS/cover.png"))
		assertFalse(isTextPageUrl("file:///storage/manga/a/001.webp"))
		assertFalse(isTextPageUrl("data:image/png;base64,AAAA"))
		assertFalse(isTextPageUrl(""))
	}

	@Test
	fun webAddressIsNeverText() {
		assertFalse(isTextPageUrl("https://site.example/chapter/1.html"))
		assertFalse(isTextPageUrl("http://site.example/readme.txt"))
	}

	@Test
	fun extensionMustBeAtTheEnd() {
		assertFalse(isTextPageUrl("file+zip:///a/b.epub#images/html.png"))
		assertFalse(isTextPageUrl("file+zip:///a/b.xhtml.cbz#001.jpg"))
		assertFalse(isTextPageUrl("file+zip:///a/b.cbz#001.jpg.txt.bak"))
	}

	@Test
	fun chapterIsTextIfAnyPageIs() {
		val text = page("file+zip:///a.epub#ch.xhtml")
		val image = page("file+zip:///a.cbz#1.jpg")
		assertTrue(listOf(text).isTextChapter())
		assertTrue(listOf(image, text).isTextChapter())
		assertFalse(listOf(image).isTextChapter())
		assertFalse(emptyList<MangaPage>().isTextChapter())
	}

	private fun page(url: String) = MangaPage(
		id = url.hashCode().toLong(),
		url = url,
		preview = null,
		source = LocalMangaSource,
	)
}
