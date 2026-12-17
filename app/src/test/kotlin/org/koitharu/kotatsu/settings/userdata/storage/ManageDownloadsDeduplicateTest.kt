package org.koitharu.kotatsu.settings.userdata.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import java.io.File

class ManageDownloadsDeduplicateTest {

	private fun dummyManga(id: Long) = Manga(
		id = id,
		title = "Test Title",
		altTitles = emptySet(),
		url = "file:///tmp/test",
		publicUrl = "",
		rating = -1f,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		source = LocalMangaSource,
	)

	@Test
	fun sameMangaIdInTwoFilesGetsDistinctKeys() {
		val dir = File(System.getProperty("java.io.tmpdir"), "kotatsu_dedup_test_${System.nanoTime()}")
		val a = LocalManga(manga = dummyManga(4954135068237978119L), file = File(dir, "manga.cbz"))
		val b = LocalManga(manga = dummyManga(4954135068237978119L), file = File(dir, "manga_dir"))

		val deduped = ManageDownloadsViewModel.deduplicateByFile(listOf(a, b))
		assertEquals(2, deduped.size)
		assertNotEquals(deduped[0].first, deduped[1].first)
	}

	@Test
	fun duplicateEntriesForSameFileCollapseToOne() {
		val dir = File(System.getProperty("java.io.tmpdir"), "kotatsu_dedup_test_${System.nanoTime()}")
		val file = File(dir, "same.cbz")
		val a = LocalManga(manga = dummyManga(4189593794165549710L), file = file)
		val b = LocalManga(manga = dummyManga(4189593794165549710L), file = File(dir, "./same.cbz"))

		val deduped = ManageDownloadsViewModel.deduplicateByFile(listOf(a, b))
		assertEquals(1, deduped.size)
	}
}
