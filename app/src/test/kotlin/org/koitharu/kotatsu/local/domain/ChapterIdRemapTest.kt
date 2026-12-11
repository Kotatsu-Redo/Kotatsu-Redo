package org.koitharu.kotatsu.local.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.longHashCode

class ChapterIdRemapTest {

	/** As LocalMangaParser numbers the chapters of a folder without an index. */
	private fun positional(vararg paths: String) = paths.mapIndexed { i, path ->
		MangaChapter(
			id = "$i$path".longHashCode(),
			title = path,
			number = 0f,
			volume = 0,
			url = "file:///manga/Title#$path",
			scanlator = null,
			uploadDate = 0L,
			branch = null,
			source = LocalMangaSource,
		)
	}

	@Test
	fun deletingTheFirstChapterMovesTheOthers() {
		val before = positional("Chapter 1.cbz", "Chapter 2.cbz", "Chapter 3.cbz")
		val after = positional("Chapter 2.cbz", "Chapter 3.cbz")
		val map = ChapterIdRemap.of(before, after)
		assertEquals(mapOf(before[1].id to after[0].id, before[2].id to after[1].id), map)
	}

	@Test
	fun deletingTheLastChapterChangesNothing() {
		val before = positional("Chapter 1.cbz", "Chapter 2.cbz", "Chapter 3.cbz")
		val after = positional("Chapter 1.cbz", "Chapter 2.cbz")
		assertTrue(ChapterIdRemap.of(before, after).isEmpty())
	}

	@Test
	fun deletedChaptersAreNotMapped() {
		val before = positional("a", "b", "c")
		val after = positional("c")
		assertEquals(mapOf(before[2].id to after[0].id), ChapterIdRemap.of(before, after))
	}

	@Test
	fun anIdLandingOnAnotherOldIdIsLeftOut() {
		val before = positional("x", "y")
		// A made-up clash: the chapter at "y" gets the old id of the one at "x"
		val after = listOf(before[1].copy(id = before[0].id))
		assertTrue(ChapterIdRemap.of(before, after).isEmpty())
	}
}
