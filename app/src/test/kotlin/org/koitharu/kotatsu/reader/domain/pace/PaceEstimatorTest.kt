package org.koitharu.kotatsu.reader.domain.pace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaceEstimatorTest {

	private val viewport = 2.0 // list heights, in widths
	private val estimator = PaceEstimator().also { it.setClockRunning(true, 0L) }
	private var now = 0L
	private var chapter = 1L

	/** One scroll event after [afterMs]. */
	private fun scroll(delta: Double, afterMs: Long = 100L) {
		now += afterMs
		estimator.onScroll(now, delta, viewport)
	}

	/** Steady reading at [rate] widths per second until [count] more windows have been kept. */
	private fun readWindows(count: Int, rate: Double, perWindow: (() -> Unit)? = null) {
		val target = estimator.revision + count
		var guard = 0
		while (estimator.revision < target) {
			scroll(rate * 0.1)
			check(++guard < 1_000_000)
		}
		perWindow?.invoke()
	}

	/** Reads [windows] windows, moving to the next chapter right after each fifth one closes. */
	private fun readAcrossChapters(windows: Int, rate: Double) {
		estimator.onChapterChanged(chapter)
		repeat(windows) {
			readWindows(1, rate)
			if ((it + 1) % 5 == 0) estimator.onChapterChanged(++chapter)
		}
	}

	private fun assertRate(expected: Double, actual: Double?, tolerance: Double = 0.05) {
		assertNotNull(actual)
		assertEquals(expected, actual!!, expected * tolerance)
	}

	@Test
	fun steadyReaderGivesTheirRate() {
		readAcrossChapters(30, 0.4)
		assertTrue(estimator.isWebtoonReady)
		assertRate(0.4, estimator.webtoonRate)
	}

	@Test
	fun tenMinuteIdleGapChangesNothing() {
		readAcrossChapters(20, 0.4)
		scroll(0.04, afterMs = 600_000L)
		readAcrossChapters(20, 0.4)
		assertRate(0.4, estimator.webtoonRate)
	}

	@Test
	fun skipFlingsChangeNothing() {
		readAcrossChapters(10, 0.4)
		repeat(15) {
			// a few seconds of reading, then a fling of five viewports within a second
			repeat(30) { scroll(0.04) }
			repeat(5) { scroll(2.0, afterMs = 200L) }
			readWindows(1, 0.4)
		}
		readAcrossChapters(10, 0.4)
		assertRate(0.4, estimator.webtoonRate)
	}

	@Test
	fun reReadBurstsChangeNothing() {
		readAcrossChapters(10, 0.4)
		repeat(15) {
			repeat(30) { scroll(0.04) }
			repeat(10) { scroll(-0.4, afterMs = 1000L) } // back up by four widths, slowly
			readWindows(1, 0.4)
		}
		readAcrossChapters(10, 0.4)
		assertRate(0.4, estimator.webtoonRate)
	}

	@Test
	fun eventsWhileTheClockIsStoppedAreIgnored() {
		estimator.setClockRunning(false, now)
		repeat(100_000) { scroll(5.0 * 0.1) }
		assertTrue(estimator.webtoonData.isEmpty())
		assertNull(estimator.webtoonRate)
		estimator.setClockRunning(true, now)
		readAcrossChapters(20, 0.4)
		assertRate(0.4, estimator.webtoonRate)
	}

	@Test
	fun stoppingTheClockDoesNotCountTheTimeAway() {
		readAcrossChapters(20, 0.4)
		estimator.setClockRunning(false, now)
		now += 3_600_000L
		estimator.setClockRunning(true, now)
		readAcrossChapters(20, 0.4)
		assertRate(0.4, estimator.webtoonRate)
	}

	@Test
	fun tooLittleDataIsNotReady() {
		readAcrossChapters(10, 0.4)
		assertFalse(estimator.isWebtoonReady)
	}

	@Test
	fun enoughWindowsInOneChapterIsNotReady() {
		estimator.onChapterChanged(7L)
		readWindows(30, 0.4)
		assertEquals(30, estimator.webtoonData.size)
		assertFalse(estimator.isWebtoonReady)
		estimator.onChapterChanged(8L)
		readWindows(1, 0.4)
		assertTrue(estimator.isWebtoonReady)
	}

	@Test
	fun windowSpanningAChapterChangeIsDropped() {
		estimator.onChapterChanged(1L)
		repeat(100) { scroll(0.04) }
		estimator.onChapterChanged(2L)
		repeat(150) { scroll(0.04) }
		assertEquals(0, estimator.webtoonData.size)
	}

	@Test
	fun estimateFollowsANewPaceWithinFiftyWindows() {
		readAcrossChapters(50, 0.4)
		assertRate(0.4, estimator.webtoonRate)
		readAcrossChapters(50, 0.8)
		assertRate(0.8, estimator.webtoonRate)
		assertEquals(PaceEstimator.MAX_WINDOWS, estimator.webtoonData.size)
	}

	@Test
	fun savedDataComesBackAsTheSameEstimate() {
		readAcrossChapters(30, 0.4)
		val restored = PaceEstimator(
			PaceCodec.decodeWebtoon(PaceCodec.encodeWebtoon(estimator.webtoonData)),
			PaceCodec.decodePaged(PaceCodec.encodePaged(estimator.pagedData)),
		)
		assertTrue(restored.isWebtoonReady)
		assertRate(estimator.webtoonRate!!, restored.webtoonRate, 0.001)
	}

	// Paged

	private fun stay(seconds: Double, toPage: Int, inChapter: Long = 1L) {
		now += (seconds * 1000).toLong()
		estimator.onPageShown(now, inChapter, toPage)
	}

	@Test
	fun pagedStaysAreRecordedOnlyForPlusOneMoves() {
		estimator.onPageShown(now, 1L, 1)
		stay(5.0, 2)
		assertEquals(1, estimator.pagedData.size)
		stay(5.0, 5) // a jump
		assertEquals(1, estimator.pagedData.size)
		stay(5.0, 4) // back
		assertEquals(1, estimator.pagedData.size)
		stay(5.0, 5)
		assertEquals(2, estimator.pagedData.size)
		stay(5.0, 1, inChapter = 2L) // a new chapter
		assertEquals(2, estimator.pagedData.size)
		stay(5.0, 2, inChapter = 2L)
		assertEquals(3, estimator.pagedData.size)
	}

	@Test
	fun pagedStaysUnderEightTenthsOfASecondAreIgnored() {
		estimator.onPageShown(now, 1L, 1)
		stay(0.79, 2)
		assertEquals(0, estimator.pagedData.size)
		stay(0.81, 3)
		assertEquals(1, estimator.pagedData.size)
	}

	@Test
	fun pagedStaysLongerThanTheIdleCapAreDiscarded() {
		estimator.onPageShown(now, 1L, 1)
		stay(31.0, 2)
		assertEquals(0, estimator.pagedData.size)
		stay(29.0, 3)
		assertEquals(1, estimator.pagedData.size)
		stay(600.0, 4)
		assertEquals(1, estimator.pagedData.size)
	}

	@Test
	fun pagedStayThatSpansAStoppedClockIsDiscarded() {
		estimator.onPageShown(now, 1L, 1)
		now += 2_000
		estimator.setClockRunning(false, now)
		now += 2_000
		estimator.setClockRunning(true, now)
		stay(2.0, 2)
		assertEquals(0, estimator.pagedData.size)
		stay(2.0, 3)
		assertEquals(1, estimator.pagedData.size)
	}

	@Test
	fun pagedReadinessAndEstimate() {
		estimator.onPageShown(now, 1L, 1)
		for (page in 2..25) stay(4.0, page)
		assertEquals(24, estimator.pagedData.size)
		assertFalse(estimator.isPagedReady)
		stay(4.0, 26)
		assertTrue(estimator.isPagedReady)
		assertRate(4.0, estimator.pagedSeconds)
		// the glitchy ones do not move it
		stay(0.3, 27)
		stay(300.0, 28)
		assertRate(4.0, estimator.pagedSeconds)
	}

	@Test
	fun pagedEstimateIgnoresAFewOutliers() {
		estimator.onPageShown(now, 1L, 1)
		var page = 1
		repeat(30) { stay(if (it % 10 == 5) 25.0 else 4.0, ++page) }
		assertRate(4.0, estimator.pagedSeconds)
	}
}
