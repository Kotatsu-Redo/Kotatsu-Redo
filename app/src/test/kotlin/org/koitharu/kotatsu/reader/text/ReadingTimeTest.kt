package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTimeTest {

	@Test
	fun `the chapter's time is what is left of it at the speed`() {
		val e = ReadingTime.estimate(0, 1, chapterLength = 6000, chapterRemaining = 2400, knownLengths = emptyMap(), cpm = 1200f)
		assertEquals(2f, e.chapterMinutes, 0.001f)
		assertEquals(2f, e.bookMinutes!!, 0.001f)
		assertFalse(e.approximate)
	}

	@Test
	fun `later chapters that are known are added as they are`() {
		val e = ReadingTime.estimate(
			chapterIndex = 1,
			chaptersCount = 4,
			chapterLength = 1200,
			chapterRemaining = 600,
			knownLengths = mapOf(0 to 5000, 2 to 2400, 3 to 3600),
			cpm = 1200f,
		)
		// 600 left here, then 2400 and 3600 in the chapters after it
		assertEquals(0.5f, e.chapterMinutes, 0.001f)
		assertEquals(5.5f, e.bookMinutes!!, 0.001f)
		assertFalse(e.approximate)
	}

	@Test
	fun `chapters not on the device are the average of the known ones, and the figure is approximate`() {
		val e = ReadingTime.estimate(
			chapterIndex = 0,
			chaptersCount = 4,
			chapterLength = 1200,
			chapterRemaining = 1200,
			knownLengths = mapOf(1 to 3600),
			cpm = 1200f,
		)
		// The chapter on screen (1200) and the known one (3600) average 2400; two chapters are guessed
		assertEquals(1f, e.chapterMinutes, 0.001f)
		assertEquals((1200 + 3600 + 2400 + 2400) / 1200f, e.bookMinutes!!, 0.001f)
		assertTrue(e.approximate)
	}

	@Test
	fun `the last chapter has no later ones to guess`() {
		val e = ReadingTime.estimate(2, 3, 1200, 1200, mapOf(0 to 10, 1 to 10), 1200f)
		assertFalse(e.approximate)
		assertEquals(1f, e.bookMinutes!!, 0.001f)
	}

	@Test
	fun `an unknown place in the book gives only the chapter`() {
		val e = ReadingTime.estimate(5, 3, 1200, 600, emptyMap(), 1200f)
		assertNull(e.bookMinutes)
		assertEquals(0.5f, e.chapterMinutes, 0.001f)
	}

	@Test
	fun `what is left can be neither negative nor more than the chapter`() {
		val over = ReadingTime.estimate(0, 1, 1200, 99999, emptyMap(), 1200f)
		assertEquals(1f, over.chapterMinutes, 0.001f)
		val under = ReadingTime.estimate(0, 1, 1200, -50, emptyMap(), 1200f)
		assertEquals(0f, under.chapterMinutes, 0.001f)
	}

	@Test
	fun `a speed out of range is held in range`() {
		val e = ReadingTime.estimate(0, 1, 1000, 1000, emptyMap(), 0f)
		assertEquals(1000f / ReadingTime.MIN_CPM, e.chapterMinutes, 0.001f)
	}

	@Test
	fun `minutes are shown rounded up and never as nothing`() {
		assertEquals(0 to 1, ReadingTime.parts(0f))
		assertEquals(0 to 1, ReadingTime.parts(0.2f))
		assertEquals(0 to 12, ReadingTime.parts(11.1f))
		assertEquals(1 to 0, ReadingTime.parts(60f))
		assertEquals(3 to 40, ReadingTime.parts(219.5f))
	}

	@Test
	fun `defaults depend on the script`() {
		assertEquals(1200f, ReadingTime.defaultSpeed(isCjk = false), 0f)
		assertEquals(500f, ReadingTime.defaultSpeed(isCjk = true), 0f)
	}

	@Test
	fun `smoothing moves the speed a little towards each sample`() {
		val next = ReadingTime.smooth(1200f, 2000f)
		assertTrue(next > 1200f && next < 2000f)
		assertEquals(1200f * 0.85f + 2000f * 0.15f, next, 0.01f)
		assertEquals(ReadingTime.MAX_CPM, ReadingTime.smooth(ReadingTime.MAX_CPM, 90000f), 0f)
	}

	// ---- learning

	@Test
	fun `a steady forward stretch gives a sample`() {
		val t = ReadingPaceTracker()
		assertNull(t.onPosition(1, 0, 0, true))
		// 1000 characters in 50 seconds is 1200 a minute
		assertEquals(1200f, t.onPosition(1, 1000, 50_000, true)!!, 0.5f)
	}

	@Test
	fun `a short window waits and then counts as a whole`() {
		val t = ReadingPaceTracker()
		t.onPosition(1, 0, 0, true)
		assertNull(t.onPosition(1, 100, 2_000, true))
		// The start stayed where it was: 600 characters in 30 seconds
		assertEquals(1200f, t.onPosition(1, 600, 30_000, true)!!, 0.5f)
	}

	@Test
	fun `a long pause is no reading`() {
		val t = ReadingPaceTracker()
		t.onPosition(1, 0, 0, true)
		assertNull(t.onPosition(1, 500, ReadingPaceTracker.MAX_GAP_MS + 1, true))
		// and the next stretch starts from there
		assertNotNull(t.onPosition(1, 1100, ReadingPaceTracker.MAX_GAP_MS + 31_000, true))
	}

	@Test
	fun `a jump is no reading`() {
		val t = ReadingPaceTracker()
		t.onPosition(1, 0, 0, true)
		assertNull(t.onPosition(1, 90_000, 10_000, true))
	}

	@Test
	fun `going back or standing still gives nothing`() {
		val t = ReadingPaceTracker()
		t.onPosition(1, 1000, 0, true)
		assertNull(t.onPosition(1, 400, 20_000, true))
		assertNull(t.onPosition(1, 400, 40_000, true))
	}

	@Test
	fun `another chapter or an absent screen begins again`() {
		val t = ReadingPaceTracker()
		t.onPosition(1, 0, 0, true)
		assertNull(t.onPosition(2, 600, 30_000, true))
		assertEquals(1200f, t.onPosition(2, 1200, 60_000, true)!!, 0.5f)
		assertNull(t.onPosition(2, 1800, 90_000, false))
		// the screen was away: nothing is carried over it
		assertNull(t.onPosition(2, 2400, 120_000, true))
	}
}
