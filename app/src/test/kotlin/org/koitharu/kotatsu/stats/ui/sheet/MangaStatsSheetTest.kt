package org.koitharu.kotatsu.stats.ui.sheet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.stats.ui.compose.formatShortCount
import java.time.LocalDate
import java.util.Locale

class MangaStatsSheetTest {

	private fun dummyManga() = Manga(
		id = 42L,
		title = "On a Leash",
		altTitles = emptySet(),
		url = "/on-a-leash",
		publicUrl = "https://example.com/on-a-leash",
		rating = -1f,
		contentRating = null,
		coverUrl = "https://example.com/cover.jpg",
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		source = LocalMangaSource,
	)

	@Test
	fun formatCompactCount_formatsThousandsAndMillions() {
		assertEquals("0", formatCompactCount(0))
		assertEquals("950", formatCompactCount(950))
		assertEquals("1k", formatCompactCount(1_000))
		assertEquals("1.5k", formatCompactCount(1_500))
		assertEquals("10k", formatCompactCount(10_261))
		assertEquals("1M", formatCompactCount(1_000_000))
		assertEquals("2.4M", formatCompactCount(2_400_000))
	}

	@Test
	fun formatShortCount_keepsSmallExactAndShortensLargeNumbers() {
		assertEquals("0", formatShortCount(0, Locale.US))
		assertEquals("5,912", formatShortCount(5_912, Locale.US))
		assertEquals("9,999", formatShortCount(9_999, Locale.US))
		assertEquals("10k", formatShortCount(10_000, Locale.US))
		assertEquals("61.9k", formatShortCount(61_930, Locale.US))
		assertEquals("100k", formatShortCount(99_960, Locale.US))
		assertEquals("143k", formatShortCount(142_806, Locale.US))
		assertEquals("1M", formatShortCount(999_600, Locale.US))
		assertEquals("1.2M", formatShortCount(1_240_000, Locale.US))
		assertEquals("100M", formatShortCount(99_960_000, Locale.US))
		assertEquals("1B", formatShortCount(999_600_000, Locale.US))
		assertEquals("1.5B", formatShortCount(1_500_000_000, Locale.US))
	}

	@Test
	fun uiState_computesAveragesAndRecentDays() {
		val days = (1..10).map { i ->
			MangaDayStat(
				date = LocalDate.of(2026, 1, i),
				pages = i * 100,
				durationMs = i * 10 * 60_000L,
			)
		}
		val state = MangaStatsUiState(
			manga = dummyManga(),
			title = "On a Leash",
			sourceTitle = "Local",
			coverUrl = "https://example.com/cover.jpg",
			fallbackCoverUrl = null,
			totalDurationMs = days.sumOf { it.durationMs },
			totalPages = days.sumOf { it.pages },
			sessionsCount = 15,
			activeDays = days.size,
			progress = 0.78f,
			totalChapters = 100,
			chaptersRead = 78,
			isFinished = false,
			firstReadDate = days.first().date,
			lastReadDate = days.last().date,
			dailyActivity = days,
		)

		assertFalse(state.isEmpty)
		assertEquals(550, state.totalMinutes)
		assertEquals(37, state.avgMinutesPerSession)
		assertEquals(550, state.avgPagesPerDay)
		assertEquals(7, state.recentDays.size)
		assertEquals(LocalDate.of(2026, 1, 4), state.recentDays.first().date)
		assertEquals(LocalDate.of(2026, 1, 10), state.recentDays.last().date)
	}

	@Test
	fun uiState_detectsEmptyState() {
		val state = MangaStatsUiState(
			manga = dummyManga(),
			title = "On a Leash",
			sourceTitle = "Local",
			coverUrl = "https://example.com/cover.jpg",
			fallbackCoverUrl = null,
			totalDurationMs = 0L,
			totalPages = 0,
			sessionsCount = 0,
			activeDays = 0,
			progress = 0f,
			totalChapters = 0,
			chaptersRead = 0,
			isFinished = false,
			firstReadDate = null,
			lastReadDate = null,
			dailyActivity = emptyList(),
		)

		assertTrue(state.isEmpty)
		assertEquals(0, state.avgMinutesPerSession)
		assertEquals(0, state.avgPagesPerDay)
		assertTrue(state.recentDays.isEmpty())
	}
}
