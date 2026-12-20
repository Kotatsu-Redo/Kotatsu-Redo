package org.koitharu.kotatsu.details.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaDetailsLocalUrlTest {

	@Test
	fun `accepts valid file urls`() {
		assertTrue(isLocalFileUrl("file:///storage/emulated/0/manga.cbz"))
		assertTrue(isLocalFileUrl("file:/storage/emulated/0/My [Manga] #1.cbz"))
		assertTrue(isLocalFileUrl("FILE:///data/test.zip"))
	}

	@Test
	fun `rejects non file and empty file urls`() {
		assertFalse(isLocalFileUrl("/manga/17731"))
		assertFalse(isLocalFileUrl(""))
		assertFalse(isLocalFileUrl("https://example.com/manga/1"))
		assertFalse(isLocalFileUrl("content://com.android.providers/1"))
		assertFalse(isLocalFileUrl("file://"))
		assertFalse(isLocalFileUrl("file:///"))
		assertFalse(isLocalFileUrl("file:relative/path.cbz"))
	}
}
