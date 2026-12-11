package org.koitharu.kotatsu.wrap.domain

import androidx.compose.runtime.Immutable
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Everything one Wrap needs, already aggregated for a single calendar year.
 *
 * The Wrap story only ever reads this class, so swapping the sample data for real numbers
 * means writing one [WrapStatsSource] over StatsRepository / history and nothing in the UI.
 */
@Immutable
data class WrapStats(
	val year: Int,
	/** Minutes of reading per month, January first. Always 12 entries. */
	val monthlyMinutes: List<Int>,
	/** Minutes of reading per hour of the day, 00:00 first. Always 24 entries. */
	val hourlyMinutes: List<Int>,
	/** Minutes read on each day of the year, January 1st first (365 or 366 entries). */
	val dailyMinutes: List<Int>,
	val chaptersRead: Int,
	val pagesRead: Int,
	val titlesStarted: Int,
	val titlesFinished: Int,
	val sourcesUsed: Int,
	/** Most-read sources by chapters, largest first. */
	val topSources: List<WrapSourceStat>,
	/** Reading sessions (one opening of the reader to its close). */
	val sessions: Int,
	/** Minutes split between long-strip webtoons and paged manga; adds up to the year's minutes. */
	val formats: WrapFormats,
	val topTitles: List<WrapTitle>,
	val topGenres: List<WrapGenre>,
	val longestSession: WrapSession,
	val persona: WrapPersona,
) {

	init {
		// A year without a single title or genre has nothing to wrap: entry points should not offer
		// it, and the screens are free to lead with the first title and genre.
		require(topTitles.isNotEmpty()) { "A Wrap needs at least one title" }
		require(topGenres.isNotEmpty()) { "A Wrap needs at least one genre" }
		require(monthlyMinutes.size == 12 && hourlyMinutes.size == 24) { "Months and hours must be complete" }
		require(dailyMinutes.size == LocalDate.of(year, 1, 1).lengthOfYear()) { "One entry per day of the year" }
		require(topSources.isNotEmpty()) { "A Wrap needs at least one source" }
	}

	val totalMinutes: Int = monthlyMinutes.sum()

	val totalHours: Int = totalMinutes / 60

	val activeDays: Int = dailyMinutes.count { it > 0 }

	val pagesPerChapter: Int = if (chaptersRead > 0) pagesRead / chaptersRead else 0

	val topSource: String get() = topSources.first().name

	/** Average minutes per reading session. */
	val minutesPerSession: Int = if (sessions > 0) totalMinutes / sessions else 0

	/** Pages per minute of reading, to one decimal. */
	val pagesPerMinute: Float = if (totalMinutes > 0) (pagesRead * 10 / totalMinutes) / 10f else 0f

	/** Average minutes on the days something was read. */
	val minutesPerActiveDay: Int = if (activeDays > 0) totalMinutes / activeDays else 0

	/** Winter (Dec, Jan, Feb), spring, summer and autumn minutes, in that order. */
	val seasonMinutes: List<Int> = listOf(
		monthlyMinutes[11] + monthlyMinutes[0] + monthlyMinutes[1],
		monthlyMinutes.slice(2..4).sum(),
		monthlyMinutes.slice(5..7).sum(),
		monthlyMinutes.slice(8..10).sum(),
	)

	val peakSeason: Int = seasonMinutes.indices.maxBy { seasonMinutes[it] }

	val quietMonth: Int = monthlyMinutes.indices.minBy { monthlyMinutes[it] }

	/** Day index with the most reading. */
	val biggestDay: Int = dailyMinutes.indices.maxBy { dailyMinutes[it] }

	/** Minutes the top five titles take together. */
	val topTitlesMinutes: Int = topTitles.sumOf { it.minutes }

	val peakHour: Int = hourlyMinutes.indices.maxBy { hourlyMinutes[it] }

	val peakMonth: Int = monthlyMinutes.indices.maxBy { monthlyMinutes[it] }

	/** Reading minutes per weekday, Monday first. */
	val weekdayMinutes: List<Int> = IntArray(7).also { acc ->
		val first = LocalDate.of(year, 1, 1)
		dailyMinutes.forEachIndexed { i, minutes ->
			acc[first.plusDays(i.toLong()).dayOfWeek.value - 1] += minutes
		}
	}.toList()

	val peakWeekday: DayOfWeek = DayOfWeek.of(weekdayMinutes.indices.maxBy { weekdayMinutes[it] } + 1)

	/** First and last day index (inclusive) of the longest run of reading days. */
	val longestStreak: IntRange = run {
		var bestStart = 0
		var bestLen = 0
		var start = -1
		dailyMinutes.forEachIndexed { i, minutes ->
			if (minutes > 0) {
				if (start < 0) start = i
				val len = i - start + 1
				if (len > bestLen) {
					bestLen = len
					bestStart = start
				}
			} else {
				start = -1
			}
		}
		if (bestLen == 0) IntRange.EMPTY else bestStart until bestStart + bestLen
	}

	val longestStreakDays: Int = longestStreak.count()

	/** Share of reading done between 22:00 and 04:59. */
	val nightShare: Float = (hourlyMinutes.slice(22..23).sum() + hourlyMinutes.slice(0..4).sum()).toFloat() /
		hourlyMinutes.sum().coerceAtLeast(1)

	fun dateOfDay(dayIndex: Int): LocalDate = LocalDate.of(year, 1, 1).plusDays(dayIndex.toLong())
}

@Immutable
data class WrapTitle(
	val title: String,
	val source: String,
	val chapters: Int,
	val minutes: Int,
	val genre: String,
	val isWebtoon: Boolean,
	/** Cover image, loaded through the app's image loader; the slides show initials while it loads or without one. */
	val coverUrl: String? = null,
	/** Source used when fetching [coverUrl] through the app's image loader. */
	val mangaSource: MangaSource? = null,
)

@Immutable
data class WrapSourceStat(
	val name: String,
	val chapters: Int,
)

@Immutable
data class WrapFormats(
	val webtoonMinutes: Int,
	val mangaMinutes: Int,
	/** Most-read webtoons, most time first; the format slide shows their covers. May be empty. */
	val webtoonTitles: List<WrapTitle> = emptyList(),
	/** Most-read paged manga, most time first. May be empty. */
	val mangaTitles: List<WrapTitle> = emptyList(),
) {

	val webtoonShare: Float get() = webtoonMinutes.toFloat() / (webtoonMinutes + mangaMinutes).coerceAtLeast(1)
}

@Immutable
data class WrapGenre(
	val name: String,
	/** Share of reading time, 0..1. The list sums to 1. */
	val share: Float,
)

@Immutable
data class WrapSession(
	val title: String,
	val minutes: Int,
	val chapters: Int,
	val date: LocalDate,
)

@Immutable
data class WrapPersona(
	val name: String,
	val tagline: String,
	val traits: List<String>,
)

/** Where a Wrap's numbers come from ([RealWrapStatsSource] in production; [SampleWrapStats] in previews/tests). */
fun interface WrapStatsSource {

	suspend fun load(year: Int): WrapStats
}
