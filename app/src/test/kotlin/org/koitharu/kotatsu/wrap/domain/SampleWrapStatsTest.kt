package org.koitharu.kotatsu.wrap.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The Wrap screens print these numbers side by side (total hours next to the month chart, the
 * streak next to the calendar), so the sample year has to agree with itself.
 */
class SampleWrapStatsTest {

	private val stats = SampleWrapStats.build(2026)

	@Test
	fun `every series covers the whole year`() {
		assertEquals(12, stats.monthlyMinutes.size)
		assertEquals(24, stats.hourlyMinutes.size)
		assertEquals(365, stats.dailyMinutes.size)
		assertEquals(366, SampleWrapStats.build(2028).dailyMinutes.size)
	}

	@Test
	fun `days hours and months add up to the same total`() {
		assertEquals(stats.totalMinutes, stats.hourlyMinutes.sum())
		assertEquals(stats.totalMinutes, stats.dailyMinutes.sum())
		assertEquals(stats.totalMinutes, stats.weekdayMinutes.sum())
		for (month in 1..12) {
			val first = LocalDate.of(2026, month, 1)
			val start = first.dayOfYear - 1
			val sum = stats.dailyMinutes.subList(start, start + first.lengthOfMonth()).sum()
			assertEquals("month $month", stats.monthlyMinutes[month - 1], sum)
		}
	}

	@Test
	fun `the summer streak is the longest run`() {
		assertEquals(41, stats.longestStreakDays)
		assertEquals(LocalDate.of(2026, 7, 1), stats.dateOfDay(stats.longestStreak.first))
		assertEquals(LocalDate.of(2026, 8, 10), stats.dateOfDay(stats.longestStreak.last))
	}

	@Test
	fun `nothing is read after the as-of date`() {
		val asOf = LocalDate.of(2026, 12, 9).dayOfYear - 1
		assertTrue(stats.dailyMinutes[asOf] > 0)
		assertTrue(stats.dailyMinutes.drop(asOf + 1).all { it == 0 })
	}

	@Test
	fun `the derived highlights match the story copy`() {
		assertEquals(23, stats.peakHour)
		assertEquals(6, stats.peakMonth) // July
		assertEquals(214, stats.totalHours)
		assertTrue("night share ${stats.nightShare}", stats.nightShare in 0.35f..0.45f)
		assertTrue(stats.activeDays in 200..300)
		assertTrue(stats.dailyMinutes[stats.longestSession.date.dayOfYear - 1] >= stats.longestSession.minutes)
		assertEquals(1f, stats.topGenres.sumOf { it.share.toDouble() }.toFloat(), 0.001f)
		assertTrue(stats.peakWeekday in DayOfWeek.entries)
	}

	@Test
	fun `a year with nothing to show is refused up front`() {
		assertThrows(IllegalArgumentException::class.java) { stats.copy(topTitles = emptyList()) }
		assertThrows(IllegalArgumentException::class.java) { stats.copy(topGenres = emptyList()) }
		assertThrows(IllegalArgumentException::class.java) { stats.copy(dailyMinutes = emptyList()) }
		assertEquals(0, stats.copy(chaptersRead = 0).pagesPerChapter)
	}

	@Test
	fun `top titles are ranked by time`() {
		assertEquals(stats.topTitles.sortedByDescending { it.minutes }, stats.topTitles)
	}

	@Test
	fun `formats and seasons split the same total`() {
		assertEquals(stats.totalMinutes, stats.formats.webtoonMinutes + stats.formats.mangaMinutes)
		assertEquals(stats.totalMinutes, stats.seasonMinutes.sum())
		assertEquals(2, stats.peakSeason) // summer, as the seasons slide says
		assertEquals(1, stats.quietMonth) // February
		assertTrue("webtoon share ${stats.formats.webtoonShare}", stats.formats.webtoonShare in 0.6f..0.8f)
	}

	@Test
	fun `sources are ranked and fit inside the chapter count`() {
		assertEquals(stats.topSources.sortedByDescending { it.chapters }, stats.topSources)
		assertTrue(stats.topSources.sumOf { it.chapters } <= stats.chaptersRead)
		assertTrue(stats.topSources.size <= stats.sourcesUsed)
		assertEquals("MangaDex", stats.topSource)
		assertThrows(IllegalArgumentException::class.java) { stats.copy(topSources = emptyList()) }
	}

	@Test
	fun `the binge day is the longest session's day`() {
		assertEquals(stats.longestSession.date, stats.dateOfDay(stats.biggestDay))
		assertTrue("session ${stats.minutesPerSession}", stats.minutesPerSession in 15..30)
		assertTrue(stats.pagesPerMinute in 3f..7f)
		assertEquals(stats.totalMinutes / stats.activeDays, stats.minutesPerActiveDay)
	}

	@Test
	fun `every top title has an https cover`() {
		val titles = stats.topTitles + stats.formats.webtoonTitles + stats.formats.mangaTitles
		for (title in titles) {
			val url = title.coverUrl
			assertTrue("${title.title} has no cover", url != null && url.startsWith("https://") && (url.endsWith(".jpg") || url.endsWith(".png")))
		}
		assertEquals(titles.distinct().size, titles.mapNotNull { it.coverUrl }.toSet().size)
	}

	@Test
	fun `format titles match their format and fit inside its time`() {
		val formats = stats.formats
		assertTrue(formats.webtoonTitles.isNotEmpty() && formats.webtoonTitles.all { it.isWebtoon })
		assertTrue(formats.mangaTitles.size >= 3 && formats.mangaTitles.none { it.isWebtoon })
		for (list in listOf(formats.webtoonTitles, formats.mangaTitles)) {
			assertEquals(list.sortedByDescending { it.minutes }, list)
		}
		assertTrue(formats.webtoonTitles.sumOf { it.minutes } <= formats.webtoonMinutes)
		assertTrue(formats.mangaTitles.sumOf { it.minutes } <= formats.mangaMinutes)
		// Every top title shows up under its own format, and nothing outside the top five outranks it.
		for (title in stats.topTitles) {
			assertTrue(title in (if (title.isWebtoon) formats.webtoonTitles else formats.mangaTitles))
		}
		// No source is credited with more chapters of these titles than it has in total.
		val sourceChapters = stats.topSources.associate { it.name to it.chapters }
		(formats.webtoonTitles + formats.mangaTitles).groupBy { it.source }.forEach { (source, titles) ->
			val total = sourceChapters[source] ?: 0
			assertTrue("$source: ${titles.sumOf { it.chapters }} > $total", titles.sumOf { it.chapters } <= total)
		}
		val cutoff = stats.topTitles.minOf { it.minutes }
		assertTrue((formats.webtoonTitles + formats.mangaTitles).filter { it !in stats.topTitles }.all { it.minutes < cutoff })
	}
}
