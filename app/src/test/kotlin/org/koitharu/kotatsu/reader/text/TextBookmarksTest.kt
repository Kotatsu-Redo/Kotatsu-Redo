package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TextBookmarksTest {

	@Test
	fun `the same place gives the same id again`() {
		assertEquals(TextBookmarks.pageId(123456789L, 17), TextBookmarks.pageId(123456789L, 17))
	}

	@Test
	fun `blocks of a chapter have distinct ids`() {
		val ids = (0 until 5000).map { TextBookmarks.pageId(-8123456789012345678L, it) }
		assertEquals(ids.size, ids.toSet().size)
	}

	@Test
	fun `chapters have distinct ids for the same block`() {
		assertNotEquals(TextBookmarks.pageId(1L, 0), TextBookmarks.pageId(2L, 0))
		val ids = (1L..2000L).flatMap { chapter -> (0 until 50).map { TextBookmarks.pageId(chapter, it) } }
		assertEquals(ids.size, ids.toSet().size)
	}

	@Test
	fun `the newest bookmark comes first`() {
		val items = listOf("old" to 10L, "new" to 30L, "mid" to 20L)
		val sorted = TextBookmarks.newestFirst(items) { Instant.ofEpochSecond(it.second) }
		assertEquals(listOf("new", "mid", "old"), sorted.map { it.first })
	}

	@Test
	fun `the percent is whole and empty when unknown`() {
		assertEquals("0%", TextBookmarks.percentLabel(0f))
		assertEquals("42%", TextBookmarks.percentLabel(0.42f))
		assertEquals("100%", TextBookmarks.percentLabel(1f))
		assertEquals("100%", TextBookmarks.percentLabel(1.7f))
		assertEquals("", TextBookmarks.percentLabel(TextProgress.NONE))
		assertEquals("", TextBookmarks.percentLabel(Float.NaN))
	}

	@Test
	fun `the detail line joins what is there`() {
		assertEquals("42% · Nov 12, 2026", TextBookmarks.detailLine(0.42f, "Nov 12, 2026"))
		assertEquals("Nov 12, 2026", TextBookmarks.detailLine(TextProgress.NONE, "Nov 12, 2026"))
		assertEquals("42%", TextBookmarks.detailLine(0.42f, ""))
		assertTrue(TextBookmarks.detailLine(TextProgress.NONE, "").isEmpty())
	}
}
