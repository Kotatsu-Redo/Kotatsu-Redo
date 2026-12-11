package org.koitharu.kotatsu.suggestions.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class ReadingExtentTest {

	private val now = Instant.parse("2026-10-16T12:00:00Z")
	private val longAgo = now - Duration.ofDays(30)
	private val recently = now - Duration.ofDays(3)

	/** What history saves when each chapter is a single page: opening chapter i of n. */
	private fun openedChapter(i: Int, n: Int) = i.toFloat() / n

	@Test
	fun singlePageChaptersOfAShortSeries() {
		assertFalse(ReadingExtent.isRead(openedChapter(1, 2), 2))
		assertFalse(ReadingExtent.isCaughtUp(openedChapter(1, 2), 2))
		assertTrue(ReadingExtent.isRead(openedChapter(2, 2), 2))
		assertTrue(ReadingExtent.isCaughtUp(openedChapter(2, 2), 2))
	}

	@Test
	fun fiveChaptersIsReadInALongSeries() {
		assertFalse(ReadingExtent.isRead(openedChapter(4, 50), 50))
		assertTrue(ReadingExtent.isRead(openedChapter(5, 50), 50))
		assertFalse(ReadingExtent.isCaughtUp(openedChapter(5, 50), 50))
	}

	@Test
	fun openingTheFirstChapterOfAShortSeriesThenLeavingIsDropped() {
		// Opened one of 8 is 0.125, which the old 10% rule never counted as dropped
		assertTrue(ReadingExtent.isDropped(openedChapter(1, 8), 8, longAgo, now))
		assertFalse("still reading", ReadingExtent.isDropped(openedChapter(1, 8), 8, recently, now))
	}

	@Test
	fun aLongPauseInALongSeriesIsNotDropped() {
		assertFalse(ReadingExtent.isDropped(openedChapter(15, 200), 200, longAgo, now))
		// ...though old rules said 7.5% was dropped
		assertTrue(SuggestionRanking.isDropped(15f / 200, longAgo, now))
		assertFalse(SuggestionRanking.isDropped(15f / 200, longAgo, now, chapters = 200))
	}

	@Test
	fun caughtUpIsNeverDropped() {
		assertFalse(ReadingExtent.isDropped(openedChapter(1, 1), 1, longAgo, now))
		assertFalse(ReadingExtent.isDropped(openedChapter(2, 2), 2, longAgo, now))
		assertTrue(ReadingExtent.isRead(openedChapter(1, 1), 1))
	}

	@Test
	fun unknownChapterCountFallsBackToPercent() {
		assertTrue(ReadingExtent.isRead(0.5f, 0))
		assertFalse(ReadingExtent.isRead(0.49f, 0))
		assertTrue(ReadingExtent.isDropped(0.05f, 0, longAgo, now))
		assertFalse(ReadingExtent.isDropped(0.5f, 0, longAgo, now))
		assertFalse(ReadingExtent.isCaughtUp(1f, 0))
		assertEquals(-1, ReadingExtent.chaptersRead(0.5f, 0))
	}

	@Test
	fun unknownProgressIsNotEvidence() {
		assertFalse(ReadingExtent.isDropped(-1f, 10, longAgo, now))
		assertFalse(ReadingExtent.isDropped(-1f, 0, longAgo, now))
		assertFalse(ReadingExtent.isRead(-1f, 10))
		assertEquals(-1, ReadingExtent.chaptersRead(-1f, 10))
	}

	@Test
	fun multiPageChaptersRoundToChapters() {
		// Most of the way through chapter 2 of 10 is 1.6 chapters, counted as 2
		assertEquals(2, ReadingExtent.chaptersRead(1.6f / 10, 10))
		// Last page of chapter 5 of 10 is the same as opening chapter 5 of single-page ones
		assertEquals(5, ReadingExtent.chaptersRead(0.5f, 10))
		assertTrue(ReadingExtent.isRead(0.5f, 10))
		// Barely into chapter 1 of 10 is a glance
		assertEquals(0, ReadingExtent.chaptersRead(0.01f, 10))
		assertTrue(ReadingExtent.isDropped(0.01f, 10, longAgo, now))
		// Out of range progress stays in range
		assertEquals(10, ReadingExtent.chaptersRead(1.5f, 10))
	}

	@Test
	fun weightsFollowTheSameVerdict() {
		val base = SuggestionRanking.seedWeight(0, openedChapter(1, 2), isFavourite = false, chapters = 2)
		val finished = SuggestionRanking.seedWeight(0, openedChapter(2, 2), isFavourite = false, chapters = 2)
		assertTrue(finished > base)
		val glanced = org.koitharu.kotatsu.discover.domain.DiscoverRanking.entryWeight(
			isFavourite = false, percent = openedChapter(1, 2), isRecent = false, isDropped = false, chapters = 2,
		)
		val caughtUp = org.koitharu.kotatsu.discover.domain.DiscoverRanking.entryWeight(
			isFavourite = false, percent = openedChapter(2, 2), isRecent = false, isDropped = false, chapters = 2,
		)
		assertTrue(caughtUp > glanced)
	}
}
