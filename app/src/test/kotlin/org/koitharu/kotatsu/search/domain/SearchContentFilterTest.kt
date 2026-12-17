package org.koitharu.kotatsu.search.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.settings.sources.catalog.SourcesCatalogSection

class SearchContentFilterTest {

	private fun source(type: ContentType): ParserMangaSource =
		object : ParserMangaSource("FAKE_${type.name}", "Fake ${type.name}", "en", type, false) {}

	private fun manga(source: MangaSource, url: String = "https://example.com/item"): Manga = Manga(
		id = 1L,
		title = "Sample",
		altTitles = emptySet(),
		url = url,
		publicUrl = url,
		rating = -1f,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		source = source,
	)

	@Test
	fun comicsFilterExcludesNovelsAndLocalBooks() {
		val mangaSource = source(ContentType.MANGA)
		val novelSource = source(ContentType.NOVEL)

		assertTrue(SearchContentFilter.COMICS.matchesSource(mangaSource))
		assertFalse(SearchContentFilter.COMICS.matchesSource(novelSource))
		assertFalse(
			SearchContentFilter.COMICS.matchesSource(
				MangaSourceInfo(novelSource, isEnabled = true, isPinned = false),
			),
		)

		assertTrue(SearchContentFilter.COMICS.matchesManga(manga(mangaSource)))
		assertFalse(SearchContentFilter.COMICS.matchesManga(manga(novelSource)))
		assertTrue(SearchContentFilter.COMICS.matchesManga(manga(LocalMangaSource, "file:///books/comic.cbz")))
		assertFalse(SearchContentFilter.COMICS.matchesManga(manga(LocalMangaSource, "file:///books/novel.epub")))
	}

	@Test
	fun novelFilterMatchesOnlyNovelsAndLocalBooks() {
		val mangaSource = source(ContentType.MANGA)
		val novelSource = source(ContentType.NOVEL)

		assertTrue(SearchContentFilter.NOVEL.matchesSource(novelSource))
		assertFalse(SearchContentFilter.NOVEL.matchesSource(mangaSource))
		assertTrue(SearchContentFilter.NOVEL.matchesSource(LocalMangaSource))

		assertTrue(SearchContentFilter.NOVEL.matchesManga(manga(novelSource)))
		assertFalse(SearchContentFilter.NOVEL.matchesManga(manga(mangaSource)))
		assertTrue(SearchContentFilter.NOVEL.matchesManga(manga(LocalMangaSource, "file:///books/novel.epub")))
		assertFalse(SearchContentFilter.NOVEL.matchesManga(manga(LocalMangaSource, "file:///books/comic.cbz")))
	}

	@Test
	fun bookFilterSeparatesBooksFromMangaAndNovels() {
		val book = BOOK_CONTENT_TYPE
		assumeNotNull(book)
		val bookSource = source(book!!)
		val novelSource = source(ContentType.NOVEL)
		val mangaSource = source(ContentType.MANGA)

		assertTrue(SearchContentFilter.BOOK.matchesSource(bookSource))
		assertFalse(SearchContentFilter.BOOK.matchesSource(novelSource))
		assertFalse(SearchContentFilter.BOOK.matchesSource(mangaSource))
		assertTrue(SearchContentFilter.BOOK.matchesManga(manga(bookSource)))
		assertFalse(SearchContentFilter.BOOK.matchesManga(manga(novelSource)))
		assertTrue(SearchContentFilter.BOOK.matchesManga(manga(LocalMangaSource, "file:///books/book.epub")))
		assertFalse(SearchContentFilter.BOOK.matchesManga(manga(LocalMangaSource, "file:///books/comic.cbz")))
	}

	@Test
	fun mangaManhwaManhuaFiltersMatchOnlyTheirOwnType() {
		val mangaSource = source(ContentType.MANGA)
		val manhwaSource = source(ContentType.MANHWA)
		val manhuaSource = source(ContentType.MANHUA)
		val novelSource = source(ContentType.NOVEL)

		assertTrue(SearchContentFilter.MANGA.matchesSource(mangaSource))
		assertFalse(SearchContentFilter.MANGA.matchesSource(manhwaSource))
		assertFalse(SearchContentFilter.MANGA.matchesSource(novelSource))
		assertTrue(SearchContentFilter.MANGA.matchesManga(manga(mangaSource)))
		assertFalse(SearchContentFilter.MANGA.matchesManga(manga(manhwaSource)))

		assertTrue(SearchContentFilter.MANHWA.matchesSource(manhwaSource))
		assertFalse(SearchContentFilter.MANHWA.matchesSource(mangaSource))
		assertFalse(SearchContentFilter.MANHWA.matchesSource(manhuaSource))
		assertTrue(SearchContentFilter.MANHWA.matchesManga(manga(manhwaSource)))
		assertFalse(SearchContentFilter.MANHWA.matchesManga(manga(mangaSource)))

		assertTrue(SearchContentFilter.MANHUA.matchesSource(manhuaSource))
		assertFalse(SearchContentFilter.MANHUA.matchesSource(mangaSource))
		assertTrue(SearchContentFilter.MANHUA.matchesManga(manga(manhuaSource)))

		val available = SearchContentFilter.available(
			setOf(ContentType.MANGA, ContentType.MANHWA, ContentType.NOVEL),
		)
		assertTrue(SearchContentFilter.ALL in available)
		assertTrue(SearchContentFilter.MANGA in available)
		assertTrue(SearchContentFilter.MANHWA in available)
		assertFalse(SearchContentFilter.MANHUA in available)
		assertTrue(SearchContentFilter.NOVEL in available)
	}

	@Test
	fun catalogSectionEffectiveTypesSeparatesComicsFromBooksAndNovels() {
		assertTrue(SourcesCatalogSection.ALL.effectiveTypes(emptySet()).isEmpty())
		assertEquals(setOf(ContentType.NOVEL), SourcesCatalogSection.ALL.effectiveTypes(setOf(ContentType.NOVEL)))

		val booksTypes = SourcesCatalogSection.BOOKS_NOVELS.effectiveTypes(emptySet())
		assertTrue(ContentType.NOVEL in booksTypes)
		BOOK_CONTENT_TYPE?.let { assertTrue(it in booksTypes) }
		assertFalse(ContentType.MANGA in booksTypes)

		val comicsTypes = SourcesCatalogSection.COMICS.effectiveTypes(emptySet())
		assertTrue(ContentType.MANGA in comicsTypes)
		assertFalse(ContentType.NOVEL in comicsTypes)
	}
}
