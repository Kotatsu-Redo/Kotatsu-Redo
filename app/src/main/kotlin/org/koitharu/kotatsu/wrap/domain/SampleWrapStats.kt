package org.koitharu.kotatsu.wrap.domain

import java.time.LocalDate
import kotlin.random.Random

/**
 * Hand-made test data for the Wrap mockups: a webtoon-heavy reader, mostly at night, with one long
 * summer streak. Deterministic, so every run and every screenshot shows the same year.
 *
 * Replace with a [WrapStatsSource] that aggregates StatsRepository records (minutes, pages per
 * manga and per day) and history (chapters, finished titles) for the year.
 */
object SampleWrapStats : WrapStatsSource {

	override suspend fun load(year: Int): WrapStats = build(year)

	fun build(year: Int = 2026): WrapStats {
		val monthly = listOf(820, 760, 910, 1040, 980, 1210, 1460, 1390, 1020, 1130, 1180, 940)
		val topTitles = listOf(
			WrapTitle("Omniscient Reader's Viewpoint", "MangaDex", 248, 2310, "Action", true, cover("bx119257-Pi21aq3ey9GG.jpg")),
			WrapTitle("Solo Leveling: Ragnarok", "Webtoons", 96, 1240, "Action", true, cover("bx179445-ho0nb7baJ1a5.jpg")),
			WrapTitle("Tower of God", "Webtoons", 182, 1105, "Fantasy", true, cover("bx85143-23oup3ETbFJk.jpg")),
			WrapTitle("Frieren: Beyond Journey's End", "MangaDex", 74, 860, "Fantasy", false, cover("bx118586-CXKgWikBFQgS.jpg")),
			WrapTitle("Lookism", "Webtoons", 133, 790, "Drama", true, cover("bx86848-4CSItSclJUvi.jpg")),
		)
		// Manga read less than the top five, so the format slide has more than one paged cover.
		val moreManga = listOf(
			WrapTitle("Chainsaw Man", "MangaDex", 97, 640, "Action", false, cover("bx105778-euxXZEIfDY2u.png")),
			WrapTitle("Dandadan", "MangaDex", 84, 520, "Comedy", false, cover("bx132029-prGF4gePdSKv.jpg")),
			WrapTitle("Vinland Saga", "MangaDex", 64, 410, "Drama", false, cover("bx30642-0mjRDkf4THpo.jpg")),
		)
		val hourWeights = listOf(
			310, 180, 90, 30, 10, 5, 20, 140, 260, 180, 150, 170,
			390, 280, 210, 230, 300, 380, 520, 640, 820, 1120, 1480, 1690,
		)
		return WrapStats(
			year = year,
			monthlyMinutes = monthly,
			hourlyMinutes = distribute(monthly.sum(), hourWeights),
			dailyMinutes = buildDays(year, monthly),
			chaptersRead = 3412,
			pagesRead = 61_930,
			titlesStarted = 47,
			titlesFinished = 12,
			sourcesUsed = 9,
			topSources = listOf(
				WrapSourceStat("MangaDex", 1490),
				WrapSourceStat("Webtoons", 1124),
				WrapSourceStat("Asura Scans", 402),
				WrapSourceStat("Flame Comics", 214),
				WrapSourceStat("MangaPlus", 98),
				WrapSourceStat("Comick", 52),
			),
			sessions = 612,
			formats = WrapFormats(
				webtoonMinutes = 9250,
				mangaMinutes = monthly.sum() - 9250,
				webtoonTitles = topTitles.filter { it.isWebtoon },
				mangaTitles = topTitles.filter { !it.isWebtoon } + moreManga,
			),
			topTitles = topTitles,
			topGenres = listOf(
				WrapGenre("Action", 0.34f),
				WrapGenre("Fantasy", 0.27f),
				WrapGenre("Drama", 0.14f),
				WrapGenre("Romance", 0.11f),
				WrapGenre("Comedy", 0.08f),
				WrapGenre("Slice of life", 0.06f),
			),
			longestSession = WrapSession(
				title = "Omniscient Reader's Viewpoint",
				minutes = 252,
				chapters = 31,
				date = LocalDate.of(year, 8, 16),
			),
			persona = WrapPersona(
				name = "The Midnight Binger",
				tagline = "Most of your chapters landed after dark, twenty at a time.",
				traits = listOf("Night owl", "Webtoon scroller", "Cliffhanger-proof"),
			),
		)
	}

	/**
	 * Spreads each month's minutes over its reading days. The summer streak (July 1st to August
	 * 10th) is forced on with a rest day either side, regular rest days keep any other run shorter,
	 * and nothing is read after December 9th, the day these stats are "as of".
	 */
	private fun buildDays(year: Int, monthly: List<Int>): List<Int> {
		val first = LocalDate.of(year, 1, 1)
		val dayCount = first.lengthOfYear()
		val random = Random(year)
		val streakStart = LocalDate.of(year, 7, 1).dayOfYear - 1
		val streakEnd = LocalDate.of(year, 8, 10).dayOfYear - 1
		val asOf = LocalDate.of(year, 12, 9).dayOfYear - 1
		val session = LocalDate.of(year, 8, 16).dayOfYear - 1
		val active = BooleanArray(dayCount) { day ->
			when {
				day > asOf -> false
				day in streakStart..streakEnd -> true
				day == streakStart - 1 || day == streakEnd + 1 -> false
				day == session -> true
				day % 11 == 4 -> false
				else -> random.nextFloat() < 0.74f
			}
		}
		val result = IntArray(dayCount)
		for (month in 0 until 12) {
			val start = first.withMonth(month + 1).dayOfYear - 1
			val end = start + first.withMonth(month + 1).lengthOfMonth()
			val days = (start until end).filter { active[it] }
			if (days.isEmpty()) continue
			val weights = days.map { if (it == session) 90 else 6 + random.nextInt(18) }
			distribute(monthly[month], weights).forEachIndexed { i, minutes -> result[days[i]] = minutes.coerceAtLeast(1) }
		}
		return result.toList()
	}

	/** Splits [total] proportionally to [weights], giving the rounding remainder to the largest. */
	private fun distribute(total: Int, weights: List<Int>): List<Int> {
		val sum = weights.sum().toDouble()
		val parts = weights.map { (total * it / sum).toInt() }.toMutableList()
		val largest = weights.indices.maxBy { weights[it] }
		parts[largest] += total - parts.sum()
		return parts
	}

	/** AniList's public cover CDN: plain HTTPS, no referrer or cookies needed. */
	private fun cover(file: String) = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/$file"
}
