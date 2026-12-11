package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same arithmetic as the image reader, with a block standing for a page. */
class TextProgressTest {

	private val eps = 1e-6f

	@Test
	fun `first block of the first chapter`() {
		// 4 chapters of 10 blocks: block 0 is read, that is one tenth of the first quarter
		assertEquals(0.025f, TextProgress.percent(0, 4, 0, 10), eps)
	}

	@Test
	fun `last block of the last chapter is the whole book`() {
		assertEquals(1f, TextProgress.percent(3, 4, 9, 10), eps)
	}

	@Test
	fun `a later chapter counts the chapters before it whole`() {
		assertEquals(0.25f + 0.25f * 0.5f, TextProgress.percent(1, 4, 4, 10), eps)
	}

	@Test
	fun `a book of one chapter`() {
		assertEquals(0.5f, TextProgress.percent(0, 1, 0, 2), eps)
		assertEquals(1f, TextProgress.percent(0, 1, 1, 1), eps)
	}

	@Test
	fun `a page beyond the blocks counts as the last one`() {
		assertEquals(1f, TextProgress.percent(0, 1, 99, 5), eps)
		assertEquals(0.2f, TextProgress.percent(0, 1, -3, 5), eps)
	}

	@Test
	fun `an unknown chapter has no progress`() {
		assertEquals(TextProgress.NONE, TextProgress.percent(5, 3, 0, 10), eps)
		assertEquals(TextProgress.NONE, TextProgress.percent(0, 0, 0, 10), eps)
		assertEquals(TextProgress.NONE, TextProgress.percent(-1, 3, 0, 10), eps)
	}

	@Test
	fun `the end of the document maps to the last block`() {
		assertEquals(TextPosition(9, 0), TextProgress.position(block = 3, offset = 120, atEnd = true, blockCount = 10))
	}

	@Test
	fun `a position is taken as reported when not at the end`() {
		assertEquals(TextPosition(3, 120), TextProgress.position(3, 120, atEnd = false, blockCount = 10))
	}

	@Test
	fun `a block beyond the count is clamped`() {
		assertEquals(TextPosition(9, 5), TextProgress.position(40, 5, atEnd = false, blockCount = 10))
		assertEquals(TextPosition(0, 0), TextProgress.position(-2, -7, atEnd = false, blockCount = 10))
	}

	@Test
	fun `a chapter reported as end with no blocks is block zero`() {
		assertEquals(TextPosition(0, 0), TextProgress.position(0, 0, atEnd = true, blockCount = 0))
	}
}
