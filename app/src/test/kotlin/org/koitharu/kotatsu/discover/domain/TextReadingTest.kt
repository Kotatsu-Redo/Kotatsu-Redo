package org.koitharu.kotatsu.discover.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.ContentType

class TextReadingTest {

	private val book: ContentType? = ContentType.entries.firstOrNull { it.name == "BOOK" }

	@Test
	fun aReaderOfComicsOnlyReadsNoText() {
		assertFalse(TextReading.readsText(emptyList(), hasLocalBook = false))
		assertFalse(TextReading.readsText(listOf(ContentType.MANGA, ContentType.MANHWA, null, ContentType.HENTAI), false))
	}

	@Test
	fun oneNovelOrBookIsEnough() {
		assertTrue(TextReading.readsText(listOf(ContentType.MANGA, ContentType.NOVEL), false))
		book?.let { assertTrue(TextReading.readsText(listOf(it), false)) }
	}

	@Test
	fun aBookOnTheDeviceCounts() {
		assertTrue(TextReading.readsText(listOf(ContentType.MANGA), hasLocalBook = true))
		assertTrue(TextReading.readsText(emptyList(), hasLocalBook = true))
	}

	@Test
	fun noTextMeansTheTypesAreTheOnesItAlwaysWas() {
		val enabled = setOf(ContentType.MANGA, ContentType.NOVEL) + listOfNotNull(book)
		assertEquals(TextReading.COMIC_TYPES, TextReading.exploreTypes(false, enabled))
	}

	@Test
	fun novelAndBookChipsNeedASourceEach() {
		assertEquals(
			TextReading.COMIC_TYPES + ContentType.NOVEL,
			TextReading.exploreTypes(true, setOf(ContentType.MANGA, ContentType.NOVEL), bookType = book),
		)
		assertEquals(TextReading.COMIC_TYPES, TextReading.exploreTypes(true, setOf(ContentType.MANGA), bookType = book))
	}

	@Test
	fun bookChipOnlyWhereThereIsABookType() {
		val enabled = setOf(ContentType.NOVEL, ContentType.OTHER)
		// Parsers without a type for books: nothing to offer, whatever is enabled
		assertEquals(TextReading.COMIC_TYPES + ContentType.NOVEL, TextReading.exploreTypes(true, enabled, bookType = null))
		if (book != null) {
			assertEquals(
				TextReading.COMIC_TYPES + ContentType.NOVEL + book,
				TextReading.exploreTypes(true, enabled + book, bookType = book),
			)
			assertEquals(TextReading.COMIC_TYPES, TextReading.exploreTypes(true, setOf(book), bookType = null))
		}
	}

	@Test
	fun textSourcesOnlyForThoseWhoReadTextAndOnlyOnTheirOwnChips() {
		// Nothing picked: every source, the text ones only for those who read text
		assertTrue(TextReading.usesSource(ContentType.MANGA, null, readsText = false))
		assertFalse(TextReading.usesSource(ContentType.NOVEL, null, readsText = false))
		assertTrue(TextReading.usesSource(ContentType.NOVEL, null, readsText = true))
		assertTrue(TextReading.usesSource(null, null, readsText = false))
		// A comic chip leaves the text sources to the answers of their own (none) as before
		assertTrue(TextReading.usesSource(ContentType.MANGA, ContentType.MANHWA, readsText = true))
		assertFalse(TextReading.usesSource(ContentType.NOVEL, ContentType.MANGA, readsText = false))
		// The novel chip asks the novel sources and no other
		assertTrue(TextReading.usesSource(ContentType.NOVEL, ContentType.NOVEL, readsText = true))
		assertFalse(TextReading.usesSource(ContentType.MANGA, ContentType.NOVEL, readsText = true))
		assertFalse(TextReading.usesSource(ContentType.NOVEL, ContentType.NOVEL, readsText = false))
		book?.let {
			assertTrue(TextReading.usesSource(it, it, readsText = true))
			assertFalse(TextReading.usesSource(ContentType.NOVEL, it, readsText = true))
		}
	}
}
