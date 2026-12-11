package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPagingTest {

	@Test
	fun `a chapter of whole screens has that many pages`() {
		assertEquals(3, TextPaging.pageCount(scrollWidth = 3 * 360, pageWidth = 360))
	}

	@Test
	fun `a pixel or two of rounding does not make a blank page`() {
		assertEquals(3, TextPaging.pageCount(scrollWidth = 3 * 360 + 1, pageWidth = 360))
		assertEquals(3, TextPaging.pageCount(scrollWidth = 3 * 360 - 1, pageWidth = 360))
	}

	@Test
	fun `the margin left over after the last column still counts as that page`() {
		// Columns end one margin short of the screen edge: 2 * 360 + (360 - 16)
		assertEquals(3, TextPaging.pageCount(scrollWidth = 2 * 360 + 344, pageWidth = 360))
	}

	@Test
	fun `there is always at least one page`() {
		assertEquals(1, TextPaging.pageCount(0, 360))
		assertEquals(1, TextPaging.pageCount(360, 360))
		assertEquals(1, TextPaging.pageCount(500, 0))
	}

	@Test
	fun `page index and offset are each other's reverse`() {
		for (index in 0 until 5) {
			val offset = TextPaging.pageOffset(index, 400, 5)
			assertEquals(index, TextPaging.pageIndex(offset, 400, 5))
		}
	}

	@Test
	fun `a scroll position between pages counts as the nearer one`() {
		assertEquals(0, TextPaging.pageIndex(190, 400, 5))
		assertEquals(1, TextPaging.pageIndex(210, 400, 5))
	}

	@Test
	fun `pages are kept inside the chapter`() {
		assertEquals(0, TextPaging.clamp(-3, 4))
		assertEquals(3, TextPaging.clamp(9, 4))
		assertEquals(0, TextPaging.clamp(2, 0))
		assertEquals(3 * 400, TextPaging.pageOffset(10, 400, 4))
		assertEquals(0, TextPaging.pageOffset(-1, 400, 4))
		assertEquals(3, TextPaging.pageIndex(99999, 400, 4))
	}

	@Test
	fun `the page holding a point of the document`() {
		assertEquals(0, TextPaging.pageOfX(16f, 360, 4))
		assertEquals(1, TextPaging.pageOfX(360f, 360, 4))
		assertEquals(1, TextPaging.pageOfX(719.5f, 360, 4))
		assertEquals(3, TextPaging.pageOfX(5000f, 360, 4))
		assertEquals(0, TextPaging.pageOfX(-20f, 360, 4))
	}

	@Test
	fun `turning past either end leaves the chapter`() {
		assertEquals(TextPaging.Turn.Page(2), TextPaging.turn(1, 1, 4))
		assertEquals(TextPaging.Turn.Page(0), TextPaging.turn(1, -1, 4))
		assertEquals(TextPaging.Turn.NextChapter, TextPaging.turn(3, 1, 4))
		assertEquals(TextPaging.Turn.PreviousChapter, TextPaging.turn(0, -1, 4))
		assertEquals(TextPaging.Turn.NextChapter, TextPaging.turn(0, 1, 1))
	}

	@Test
	fun `book autoscroll is slow enough to read`() {
		val slowest = TextAutoscroll.dpPerSecond(0f)
		val fastest = TextAutoscroll.dpPerSecond(1f)
		assertEquals(TextAutoscroll.MIN_DP_PER_SECOND, slowest, 0.001f)
		assertEquals(TextAutoscroll.MAX_DP_PER_SECOND, fastest, 0.001f)
		// The image reader's slowest is 1000 / 32 dp/s; a book's must be far below it
		assertTrue(slowest < 1000f / 32f / 4f)
		assertTrue(TextAutoscroll.dpPerSecond(0.5f) in slowest..fastest)
		assertEquals(slowest, TextAutoscroll.dpPerSecond(-1f), 0.001f)
		assertEquals(fastest, TextAutoscroll.dpPerSecond(7f), 0.001f)
	}
}
