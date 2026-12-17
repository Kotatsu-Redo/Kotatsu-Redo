package org.koitharu.kotatsu.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.ContentType

class ContentTypeQueryMatcherTest {

	@Test
	fun matchesNovelSynonyms() {
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("novel"))
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("novels"))
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("light novel"))
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("webnovel"))
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("nov"))
	}

	@Test
	fun matchesBookSynonyms() {
		val bookMatches = ContentTypeQueryMatcher.matchNormalized("book")
		assertTrue(ContentType.NOVEL in bookMatches)
		BOOK_CONTENT_TYPE?.let { assertTrue(it in bookMatches) }

		val ebookMatches = ContentTypeQueryMatcher.matchNormalized("ebook")
		assertTrue(ContentType.NOVEL in ebookMatches)
		BOOK_CONTENT_TYPE?.let { assertTrue(it in ebookMatches) }
	}

	@Test
	fun matchesComicSynonyms() {
		assertTrue(ContentType.MANGA in ContentTypeQueryMatcher.matchNormalized("manga"))
		assertTrue(ContentType.MANHWA in ContentTypeQueryMatcher.matchNormalized("webtoon"))
		assertTrue(ContentType.COMICS in ContentTypeQueryMatcher.matchNormalized("comics"))
	}

	@Test
	fun matchesLocalizedName() {
		val localized = mapOf(ContentType.NOVEL to "roman")
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("rom", localized))
		assertTrue(ContentType.NOVEL in ContentTypeQueryMatcher.matchNormalized("roman", localized))
	}

	@Test
	fun doesNotFalselyMatchSeriesTitles() {
		assertTrue(ContentTypeQueryMatcher.matchNormalized("bookworm").isEmpty())
		assertTrue(ContentTypeQueryMatcher.matchNormalized("one piece").isEmpty())
		assertTrue(ContentTypeQueryMatcher.matchNormalized("no").isEmpty())
	}

	@Test
	fun respectsSkipNsfw() {
		assertTrue(ContentType.HENTAI in ContentTypeQueryMatcher.matchNormalized("hentai", skipNsfw = false))
		assertFalse(ContentType.HENTAI in ContentTypeQueryMatcher.matchNormalized("hentai", skipNsfw = true))
	}

	@Test
	fun sortForDisplaySurfacesNovelsAndBooksEarly() {
		val input = buildList {
			add(ContentType.OTHER)
			add(ContentType.HENTAI)
			add(ContentType.COMICS)
			add(ContentType.MANHWA)
			add(ContentType.MANGA)
			add(ContentType.NOVEL)
			BOOK_CONTENT_TYPE?.let(::add)
		}
		val sorted = ContentTypeQueryMatcher.sortForDisplay(input)
		assertEquals(ContentType.MANGA, sorted[0])
		assertEquals(ContentType.NOVEL, sorted[1])
		BOOK_CONTENT_TYPE?.let { assertEquals(it, sorted[2]) }
	}
}
