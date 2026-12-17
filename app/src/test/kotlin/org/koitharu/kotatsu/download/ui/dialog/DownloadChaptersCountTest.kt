package org.koitharu.kotatsu.download.ui.dialog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadChaptersCountTest {

	@Test
	fun zeroMaxProducesEmptySequence() {
		assertEquals(emptyList<Int>(), DownloadDialogFragment.chaptersCount(0).toList())
	}

	@Test
	fun smallMaxProducesExpectedSteps() {
		assertEquals(listOf(1), DownloadDialogFragment.chaptersCount(1).toList())
		assertEquals(listOf(1, 5, 10, 15, 20, 30, 40), DownloadDialogFragment.chaptersCount(50).toList())
		assertEquals(listOf(1, 5, 10, 15, 20, 30, 40, 55), DownloadDialogFragment.chaptersCount(55).toList())
	}

	@Test
	fun largeNovelChapterCountStaysBoundedAndAscending() {
		val counts = DownloadDialogFragment.chaptersCount(10_000).toList()
		assertTrue("Expected <= 60 menu items, got ${counts.size}", counts.size <= 60)
		assertEquals(1, counts.first())
		assertTrue(counts.last() in 1..10_000)
		assertEquals(counts.sorted().distinct(), counts)
	}
}
