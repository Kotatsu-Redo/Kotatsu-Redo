package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechQueueTest {

	@Test
	fun `blocks are spoken in order from the start block`() {
		val queue = SpeechQueue.build(listOf("One.", "Two.", "Three."), startBlock = 1)
		assertEquals(listOf(Utterance(1, "Two."), Utterance(2, "Three.")), queue)
	}

	@Test
	fun `blocks with nothing to say are skipped`() {
		val queue = SpeechQueue.build(listOf("First", "", "   ", "* * *", "Last"), startBlock = 0)
		assertEquals(listOf(Utterance(0, "First"), Utterance(4, "Last")), queue)
	}

	@Test
	fun `whitespace is folded the way the page shows it`() {
		assertEquals("a b c", SpeechQueue.normalize("  a\n\t b   c  "))
		assertEquals("", SpeechQueue.normalize(" \n "))
	}

	@Test
	fun `the end of a chapter is an empty queue`() {
		assertTrue(SpeechQueue.build(listOf("A", "B"), startBlock = 2).isEmpty())
		assertTrue(SpeechQueue.build(listOf("A", "B"), startBlock = 99).isEmpty())
		assertTrue(SpeechQueue.build(emptyList(), startBlock = 0).isEmpty())
	}

	@Test
	fun `a start before the first block starts at the first`() {
		assertEquals(2, SpeechQueue.build(listOf("A", "B"), startBlock = -5).size)
	}

	@Test
	fun `a long block is cut at sentence ends and loses nothing`() {
		val sentence = "This is a sentence of some length. "
		val text = sentence.repeat(10).trim()
		val parts = SpeechQueue.split(text, maxLength = 100)
		assertTrue(parts.size > 1)
		assertTrue(parts.all { it.length <= 100 })
		assertTrue(parts.all { it.endsWith(".") })
		assertEquals(text, parts.joinToString(" "))
	}

	@Test
	fun `a long block without sentence ends is cut at spaces, then anywhere`() {
		val words = "word ".repeat(50).trim()
		val parts = SpeechQueue.split(words, maxLength = 40)
		assertTrue(parts.all { it.length <= 40 })
		assertEquals(words, parts.joinToString(" "))
		val solid = "x".repeat(95)
		val cut = SpeechQueue.split(solid, maxLength = 40)
		assertEquals(listOf(40, 40, 15), cut.map { it.length })
	}

	@Test
	fun `all pieces of a long block belong to it`() {
		val queue = SpeechQueue.build(listOf("Short.", "Long sentence here. ".repeat(10)), startBlock = 0, maxLength = 50)
		assertEquals(0, queue.first().block)
		assertTrue(queue.drop(1).all { it.block == 1 })
		assertTrue(queue.size > 2)
	}

	@Test
	fun `only letters and digits make a block worth saying`() {
		assertFalse(SpeechQueue.isSpeakable("--- ---"))
		assertTrue(SpeechQueue.isSpeakable("1."))
		assertTrue(SpeechQueue.isSpeakable("Chapitre"))
	}

	@Test
	fun `finding where a block's speech begins`() {
		val queue = SpeechQueue.build(listOf("A", "", "C"), startBlock = 0)
		assertEquals(1, SpeechQueue.indexOfBlock(queue, 1))
		assertEquals(0, SpeechQueue.indexOfBlock(queue, 0))
		assertEquals(-1, SpeechQueue.indexOfBlock(queue, 3))
	}
}
