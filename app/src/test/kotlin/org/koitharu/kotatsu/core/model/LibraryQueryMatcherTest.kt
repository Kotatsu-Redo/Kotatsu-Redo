package org.koitharu.kotatsu.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.ParserMangaSource

class LibraryQueryMatcherTest {

	private fun fakeSource(name: String, type: ContentType, locale: String = "en"): ParserMangaSource =
		object : ParserMangaSource(name, name, locale, type, false) {}

	private fun sampleManga(
		title: String = "Dune",
		source: MangaSource = fakeSource("MANGADEX", ContentType.MANGA),
		state: MangaState? = MangaState.ONGOING,
		contentRating: ContentRating? = ContentRating.SAFE,
		authors: Set<String> = setOf("Frank Herbert"),
		tags: Set<MangaTag> = setOf(MangaTag("Sci-Fi", "scifi", source)),
		url: String = "https://example.com/dune",
	): Manga = Manga(
		id = 1L,
		title = title,
		altTitles = emptySet(),
		url = url,
		publicUrl = url,
		rating = -1f,
		contentRating = contentRating,
		coverUrl = null,
		tags = tags,
		state = state,
		authors = authors,
		source = source,
	)

	@Test
	fun matchesEnglishAndFrenchStatesAccentInsensitively() {
		assertEquals(setOf(MangaState.ONGOING), LibraryQueryMatcher.matchStates("ongoing"))
		assertEquals(setOf(MangaState.ONGOING), LibraryQueryMatcher.matchStates("ong"))
		assertEquals(setOf(MangaState.ONGOING), LibraryQueryMatcher.matchStates("en cours"))
		assertEquals(setOf(MangaState.FINISHED), LibraryQueryMatcher.matchStates("finished"))
		assertEquals(setOf(MangaState.FINISHED), LibraryQueryMatcher.matchStates("Terminé"))
		assertEquals(setOf(MangaState.FINISHED), LibraryQueryMatcher.matchStates("termine"))
		assertEquals(setOf(MangaState.PAUSED), LibraryQueryMatcher.matchStates("hiatus"))
		assertEquals(setOf(MangaState.ABANDONED), LibraryQueryMatcher.matchStates("dropped"))
		assertEquals(setOf(MangaState.UPCOMING), LibraryQueryMatcher.matchStates("à venir"))
		assertTrue(LibraryQueryMatcher.matchStates("one piece").isEmpty())
	}

	@Test
	fun matchesContentTypesDistinctlyForBooksAndNovels() {
		val bookType = BOOK_CONTENT_TYPE
		if (bookType != null) {
			assertEquals(setOf(bookType), LibraryQueryMatcher.matchContentTypes("book"))
			assertEquals(setOf(bookType), LibraryQueryMatcher.matchContentTypes("livres"))
			assertEquals(setOf(ContentType.NOVEL), LibraryQueryMatcher.matchContentTypes("novel"))
			assertEquals(setOf(ContentType.NOVEL), LibraryQueryMatcher.matchContentTypes("roman"))
		} else {
			assertEquals(setOf(ContentType.NOVEL), LibraryQueryMatcher.matchContentTypes("book"))
		}
		assertEquals(setOf(ContentType.MANHWA), LibraryQueryMatcher.matchContentTypes("webtoon"))
		assertEquals(setOf(ContentType.MANGA), LibraryQueryMatcher.matchContentTypes("manga"))
	}

	@Test
	fun matchesReadingStorageRatingAndRecencyFlags() {
		assertTrue(LibraryFilterFlag.UNREAD in LibraryQueryMatcher.matchFlags("unread"))
		assertTrue(LibraryFilterFlag.UNREAD in LibraryQueryMatcher.matchFlags("non lu"))
		assertTrue(LibraryFilterFlag.READING in LibraryQueryMatcher.matchFlags("reading"))
		assertTrue(LibraryFilterFlag.READING in LibraryQueryMatcher.matchFlags("en lecture"))
		assertTrue(LibraryFilterFlag.READ_COMPLETED in LibraryQueryMatcher.matchFlags("completed"))
		assertTrue(LibraryFilterFlag.READ_COMPLETED in LibraryQueryMatcher.matchFlags("lu"))
		assertTrue(LibraryFilterFlag.NEW_CHAPTERS in LibraryQueryMatcher.matchFlags("new chapters"))
		assertTrue(LibraryFilterFlag.NEW_CHAPTERS in LibraryQueryMatcher.matchFlags("nouveaux chapitres"))
		assertTrue(LibraryFilterFlag.DOWNLOADED in LibraryQueryMatcher.matchFlags("downloaded"))
		assertTrue(LibraryFilterFlag.DOWNLOADED in LibraryQueryMatcher.matchFlags("téléchargé"))
		assertTrue(LibraryFilterFlag.DOWNLOADED in LibraryQueryMatcher.matchFlags("offline"))
		assertTrue(LibraryFilterFlag.PINNED in LibraryQueryMatcher.matchFlags("pinned"))
		assertTrue(LibraryFilterFlag.PINNED in LibraryQueryMatcher.matchFlags("épinglé"))
		assertTrue(LibraryFilterFlag.BOOKMARKED in LibraryQueryMatcher.matchFlags("bookmarked"))
		assertTrue(LibraryFilterFlag.BOOKMARKED in LibraryQueryMatcher.matchFlags("marque-page"))
		assertTrue(LibraryFilterFlag.HIGHLIGHTED in LibraryQueryMatcher.matchFlags("highlights"))
		assertTrue(LibraryFilterFlag.HIGHLIGHTED in LibraryQueryMatcher.matchFlags("notes"))
		assertTrue(LibraryFilterFlag.HIGHLIGHTED in LibraryQueryMatcher.matchFlags("surligné"))
		assertTrue(LibraryFilterFlag.FAVOURITE in LibraryQueryMatcher.matchFlags("favourite"))
		assertTrue(LibraryFilterFlag.NOT_FAVOURITE in LibraryQueryMatcher.matchFlags("not favourite"))
		assertTrue(LibraryFilterFlag.NSFW in LibraryQueryMatcher.matchFlags("nsfw"))
		assertTrue(LibraryFilterFlag.NSFW in LibraryQueryMatcher.matchFlags("18+"))
		assertTrue(LibraryFilterFlag.SAFE in LibraryQueryMatcher.matchFlags("sfw"))
		assertTrue(LibraryFilterFlag.SUGGESTIVE in LibraryQueryMatcher.matchFlags("suggestive"))
		assertTrue(LibraryFilterFlag.TODAY in LibraryQueryMatcher.matchFlags("today"))
		assertTrue(LibraryFilterFlag.TODAY in LibraryQueryMatcher.matchFlags("aujourd'hui"))
		assertTrue(LibraryFilterFlag.THIS_WEEK in LibraryQueryMatcher.matchFlags("this week"))
		assertTrue(LibraryFilterFlag.THIS_WEEK in LibraryQueryMatcher.matchFlags("cette semaine"))
		assertTrue(LibraryFilterFlag.THIS_MONTH in LibraryQueryMatcher.matchFlags("this month"))
		assertTrue(LibraryFilterFlag.THIS_MONTH in LibraryQueryMatcher.matchFlags("ce mois"))
	}

	@Test
	fun matchesSourceLocalesInEnglishAndFrench() {
		val locales = listOf("fr", "en", "ja", "ko", "es")
		assertEquals(setOf("fr"), LibraryQueryMatcher.matchLocales("french", locales))
		assertEquals(setOf("fr"), LibraryQueryMatcher.matchLocales("français", locales))
		assertEquals(setOf("en"), LibraryQueryMatcher.matchLocales("english", locales))
		assertEquals(setOf("en"), LibraryQueryMatcher.matchLocales("anglais", locales))
		assertEquals(setOf("ja"), LibraryQueryMatcher.matchLocales("japanese", locales))
		assertEquals(setOf("ko"), LibraryQueryMatcher.matchLocales("korean", locales))
		assertEquals(setOf("es"), LibraryQueryMatcher.matchLocales("spanish", locales))
	}

	@Test
	fun parsesMultiTermAndExclusionsAndPhrases() {
		val combined = LibraryQueryMatcher.parseQuery("ongoing action -nsfw")
		assertEquals(listOf("ongoing", "action"), combined.includeTerms)
		assertEquals(listOf("nsfw"), combined.excludeTerms)

		val phrases = LibraryQueryMatcher.parseQuery("en cours -not favourite this week")
		assertEquals(listOf("en cours", "this week"), phrases.includeTerms)
		assertEquals(listOf("not favourite"), phrases.excludeTerms)

		val active = LibraryQueryMatcher.extractActiveToken("ongoing -ac")
		assertNotNull(active)
		assertEquals("ongoing ", active!!.prefix)
		assertEquals("ac", active.rawToken)
		assertTrue(active.isNegated)
		assertEquals("ongoing -Action", active.compose("Action"))
	}

	@Test
	fun cleansDirtyScrapedAuthorsWithLeadingSpacesAndTabs() {
		val dirty = "                chadolbake /  Nut (II) / kw books\t\t\t\t\t\n  KW Books , B-Cup Man "
		val cleaned = LibraryQueryMatcher.cleanAuthors(dirty)
		assertEquals(listOf("chadolbake", "Nut (II)", "kw books", "B-Cup Man"), cleaned)
		assertTrue(cleaned.none { it.startsWith(" ") || it.contains("\t") })
	}

	@Test
	fun matchesMangaInMemoryWithCombinedAndExclusionQueries() {
		val bookType = BOOK_CONTENT_TYPE ?: ContentType.NOVEL
		val bookSource = fakeSource("ZLIBRARY", bookType, locale = "fr")
		val book = sampleManga(
			title = "Dungeon Crawler Carl",
			source = bookSource,
			state = MangaState.FINISHED,
			contentRating = ContentRating.SAFE,
			authors = setOf("Matt Dinniman"),
			tags = setOf(MangaTag("LitRPG", "litrpg", bookSource)),
		)
		val localEpub = sampleManga(
			title = "Local Novel",
			source = LocalMangaSource,
			state = null,
			authors = emptySet(),
			tags = emptySet(),
			url = "file:///storage/books/test.epub",
		)

		assertTrue(LibraryQueryMatcher.matchesManga(book, "book finished"))
		assertTrue(LibraryQueryMatcher.matchesManga(book, "book french -nsfw"))
		assertTrue(LibraryQueryMatcher.matchesManga(book, "dinniman litrpg"))
		assertFalse(LibraryQueryMatcher.matchesManga(book, "book -finished"))
		assertFalse(LibraryQueryMatcher.matchesManga(book, "book ongoing"))
		assertTrue(LibraryQueryMatcher.matchesManga(localEpub, "book downloaded"))
	}
}
