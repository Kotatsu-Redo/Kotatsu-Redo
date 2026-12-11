package org.koitharu.kotatsu.local.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.ContentType

class LocalKindsTest {

	private val book: ContentType? = ContentType.entries.firstOrNull { it.name == "BOOK" }

	@Test
	fun epubsAndPdfsAreBooksWhateverTheirCase() {
		assertEquals(LocalKind.BOOK, LocalKinds.of("Story.epub", isEpubBook = false, indexedSourceIsText = false))
		assertEquals(LocalKind.BOOK, LocalKinds.of("STORY.EPUB", isEpubBook = false, indexedSourceIsText = false))
		assertEquals(LocalKind.BOOK, LocalKinds.of("manual.PDF", isEpubBook = false, indexedSourceIsText = false))
	}

	@Test
	fun aZipThatIsAnEpubIsABook() {
		assertEquals(LocalKind.BOOK, LocalKinds.of("made-from-text.zip", isEpubBook = true, indexedSourceIsText = false))
	}

	@Test
	fun aDownloadOfANovelOrBookIsABook() {
		assertEquals(LocalKind.BOOK, LocalKinds.of("Some Novel.cbz", isEpubBook = false, indexedSourceIsText = true))
		assertEquals(LocalKind.BOOK, LocalKinds.of("Some Novel", isEpubBook = false, indexedSourceIsText = true))
	}

	@Test
	fun everythingElseIsAComic() {
		assertEquals(LocalKind.COMIC, LocalKinds.of("Chapter 1.cbz", isEpubBook = false, indexedSourceIsText = false))
		assertEquals(LocalKind.COMIC, LocalKinds.of("Pictures", isEpubBook = false, indexedSourceIsText = false))
		assertEquals(LocalKind.COMIC, LocalKinds.of("epub", isEpubBook = false, indexedSourceIsText = false))
		assertEquals(LocalKind.COMIC, LocalKinds.of("notes.epub.bak", isEpubBook = false, indexedSourceIsText = false))
	}

	@Test
	fun novelsAndBooksAskForBooksOtherTypesForComics() {
		assertEquals(LocalKind.BOOK, LocalKinds.wanted(setOf(ContentType.NOVEL)))
		book?.let { assertEquals(LocalKind.BOOK, LocalKinds.wanted(setOf(it))) }
		assertEquals(LocalKind.COMIC, LocalKinds.wanted(setOf(ContentType.COMICS)))
		assertEquals(LocalKind.COMIC, LocalKinds.wanted(setOf(ContentType.MANGA, ContentType.MANHWA)))
	}

	@Test
	fun askingForBothOrNeitherAsksForNothing() {
		assertNull(LocalKinds.wanted(emptySet()))
		assertNull(LocalKinds.wanted(setOf(ContentType.NOVEL, ContentType.COMICS)))
	}
}
