package org.koitharu.kotatsu.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.ParserMangaSource

/**
 * Which sources are novels or books, whatever their pages look like. BOOK is looked up by name: it exists from
 * parsers contract 2 on, and the tests that need it are skipped against contract 1.
 */
class TextSourcesTest {

	private fun source(type: ContentType): ParserMangaSource =
		object : ParserMangaSource("FAKE_${type.name}", "Fake", "en", type, false) {}

	@Test
	fun novelSourcesAreText() {
		assertTrue(source(ContentType.NOVEL).isTextSource())
	}

	@Test
	fun bookSourcesAreText() {
		val book = BOOK_CONTENT_TYPE
		assumeNotNull(book)
		assertTrue(source(book!!).isTextSource())
		assertTrue(book.isTextContentType())
		assertTrue(MangaSourceInfo(source(book), isEnabled = true, isPinned = false).isTextSource())
	}

	@Test
	fun otherTypesAreNot() {
		for (type in ContentType.entries) {
			if (type != ContentType.NOVEL && type.name != BOOK_TYPE_NAME) {
				assertFalse(type.name, source(type).isTextSource())
			}
		}
	}

	@Test
	fun theSettingsWrapperIsLookedThrough() {
		assertTrue(MangaSourceInfo(source(ContentType.NOVEL), isEnabled = true, isPinned = false).isTextSource())
		assertFalse(MangaSourceInfo(source(ContentType.MANGA), isEnabled = true, isPinned = false).isTextSource())
	}

	@Test
	fun localAndUnknownSourcesAreNot() {
		assertFalse(LocalMangaSource.isTextSource())
		assertFalse(UnknownMangaSource.isTextSource())
	}

	@Test
	fun contentTypePredicate() {
		assertTrue(ContentType.NOVEL.isTextContentType())
		assertFalse(ContentType.MANGA.isTextContentType())
		assertFalse((null as ContentType?).isTextContentType())
	}
}
