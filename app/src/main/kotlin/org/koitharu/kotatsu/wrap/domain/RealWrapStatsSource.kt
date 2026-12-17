package org.koitharu.kotatsu.wrap.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.prefs.ReaderMode
import org.koitharu.kotatsu.stats.data.StatsSessionRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Builds a [WrapStats] summary for a given calendar year from the user's real recorded reading
 * sessions in [MangaDatabase].
 */
@Singleton
class RealWrapStatsSource @Inject constructor(
	@ApplicationContext private val context: Context,
	private val db: MangaDatabase,
) : WrapStatsSource {

	override suspend fun load(year: Int): WrapStats = withContext(Dispatchers.Default) {
		val zone = ZoneId.systemDefault()
		val from = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
		val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
		val dao = db.getStatsDao()
		val rows = dao.getSessionRows(from, to, emptySet())
			.ifEmpty { dao.getSessionRows(0L, null, emptySet()) }
		if (rows.isEmpty()) {
			return@withContext SampleWrapStats.load(year)
		}

		val yearLength = LocalDate.of(year, 1, 1).lengthOfYear()
		val monthlyMs = LongArray(12)
		val hourlyMs = LongArray(24)
		val dailyMs = LongArray(yearLength)

		var totalPages = 0
		var longestRow: StatsSessionRow = rows.first()

		for (row in rows) {
			totalPages += row.pages
			if (row.duration > longestRow.duration) {
				longestRow = row
			}
			val zdt = Instant.ofEpochMilli(row.startedAt).atZone(zone)
			monthlyMs[zdt.monthValue - 1] += row.duration
			hourlyMs[zdt.hour] += row.duration
			val dayIndex = (zdt.dayOfYear - 1).coerceIn(0, yearLength - 1)
			dailyMs[dayIndex] += row.duration
		}

		val monthlyMinutes = monthlyMs.map { ms ->
			if (ms <= 0L) 0 else (ms / 60_000L).toInt().coerceAtLeast(1)
		}
		val hourlyMinutes = hourlyMs.map { ms ->
			if (ms <= 0L) 0 else (ms / 60_000L).toInt().coerceAtLeast(1)
		}
		val dailyMinutes = dailyMs.map { ms ->
			if (ms <= 0L) 0 else (ms / 60_000L).toInt().coerceAtLeast(1)
		}

		val byManga = LinkedHashMap<Long, MutableList<StatsSessionRow>>()
		for (row in rows) {
			byManga.getOrPut(row.mangaId) { ArrayList() }.add(row)
		}

		val mangaDao = db.getMangaDao()
		val prefsDao = db.getPreferencesDao()

		val genreMinutes = LinkedHashMap<String, Int>()
		val sourceChapters = LinkedHashMap<String, Int>()
		var webtoonMinutes = 0
		var mangaMinutes = 0
		var titlesFinished = 0
		var totalChapters = 0

		val allTitles = ArrayList<WrapTitle>(byManga.size)

		for ((mangaId, group) in byManga) {
			val first = group.first()
			val durationMin = (group.sumOf { it.duration } / 60_000L).toInt().coerceAtLeast(1)
			val pages = group.sumOf { it.pages }
			val mangaSrc = MangaSource(first.source)
			val sourceTitle = runCatching { mangaSrc.getTitle(context) }.getOrDefault(first.source).ifBlank { "Local" }
			val progress = first.historyPercent.coerceIn(0f, 1f)
			if (progress >= 0.99f) {
				titlesFinished++
			}
			val estChapters = if (first.chapters > 0 && progress > 0f) {
				(first.chapters * progress).roundToInt().coerceAtLeast(1)
			} else {
				(pages / 18).coerceAtLeast(1)
			}
			totalChapters += estChapters
			sourceChapters[sourceTitle] = (sourceChapters[sourceTitle] ?: 0) + estChapters

			val mangaWithTags = runCatching { mangaDao.find(mangaId) }.getOrNull()
			val tagTitles = mangaWithTags?.tags
				?.mapNotNull { it.title.trim().takeIf(String::isNotEmpty) }
				.orEmpty()
			val readerMode = runCatching { prefsDao.find(mangaId)?.mode }.getOrNull()
			val isWebtoon = readerMode == ReaderMode.WEBTOON.id ||
				tagTitles.any { tag ->
					val lower = tag.lowercase()
					lower.contains("webtoon") || lower.contains("long strip") ||
						lower == "manhwa" || lower == "manhua"
				}

			if (isWebtoon) {
				webtoonMinutes += durationMin
			} else {
				mangaMinutes += durationMin
			}

			val primaryGenre = tagTitles.firstOrNull { !isFormatTag(it) }
				?: tagTitles.firstOrNull()
				?: "General"
			val countedTags = tagTitles.filterNot(::isFormatTag).take(3)
			if (countedTags.isEmpty()) {
				genreMinutes["General"] = (genreMinutes["General"] ?: 0) + durationMin
			} else {
				val perTag = (durationMin / countedTags.size).coerceAtLeast(1)
				for (tag in countedTags) {
					genreMinutes[tag] = (genreMinutes[tag] ?: 0) + perTag
				}
			}

			allTitles += WrapTitle(
				title = first.title.ifBlank { "#$mangaId" },
				source = sourceTitle,
				chapters = estChapters,
				minutes = durationMin,
				genre = primaryGenre,
				isWebtoon = isWebtoon,
				coverUrl = first.coverUrl.takeIf { it.isNotBlank() },
				mangaSource = mangaSrc,
			)
		}

		allTitles.sortByDescending { it.minutes }
		val topTitles = allTitles.take(5)

		val topSources = sourceChapters.entries
			.sortedByDescending { it.value }
			.map { WrapSourceStat(name = it.key, chapters = it.value) }
			.ifEmpty { listOf(WrapSourceStat("Local", totalChapters.coerceAtLeast(1))) }

		val topGenres = computeGenreShares(genreMinutes)

		val webtoonTitles = allTitles.filter { it.isWebtoon }.take(5)
		val mangaTitles = allTitles.filterNot { it.isWebtoon }.take(5)
		val totalYearMinutes = monthlyMinutes.sum().coerceAtLeast(1)
		val formatSum = webtoonMinutes + mangaMinutes
		val adjWebtoonMin = if (formatSum > 0) {
			((webtoonMinutes.toLong() * totalYearMinutes) / formatSum).toInt()
		} else {
			0
		}
		val adjMangaMin = (totalYearMinutes - adjWebtoonMin).coerceAtLeast(0)
		val formats = WrapFormats(
			webtoonMinutes = adjWebtoonMin,
			mangaMinutes = adjMangaMin,
			webtoonTitles = webtoonTitles,
			mangaTitles = mangaTitles,
		)

		val longestDate = Instant.ofEpochMilli(longestRow.startedAt).atZone(zone).toLocalDate()
		val longestMin = (longestRow.duration / 60_000L).toInt().coerceAtLeast(1)
		val longestEstCh = (longestRow.pages / 18).coerceAtLeast(1)
		val longestSession = WrapSession(
			title = longestRow.title.ifBlank { topTitles.first().title },
			minutes = longestMin,
			chapters = longestEstCh,
			date = longestDate,
		)

		val nightShare = (hourlyMinutes.slice(22..23).sum() + hourlyMinutes.slice(0..4).sum()).toFloat() /
			hourlyMinutes.sum().coerceAtLeast(1)
		val persona = buildPersona(
			nightShare = nightShare,
			webtoonShare = formats.webtoonShare,
			longestSessionMinutes = longestMin,
			titlesStarted = byManga.size,
			topGenre = topGenres.first().name,
		)

		WrapStats(
			year = year,
			monthlyMinutes = monthlyMinutes,
			hourlyMinutes = hourlyMinutes,
			dailyMinutes = dailyMinutes,
			chaptersRead = totalChapters.coerceAtLeast(1),
			pagesRead = totalPages.coerceAtLeast(1),
			titlesStarted = byManga.size,
			titlesFinished = titlesFinished,
			sourcesUsed = sourceChapters.size.coerceAtLeast(1),
			topSources = topSources,
			sessions = rows.size,
			formats = formats,
			topTitles = topTitles,
			topGenres = topGenres,
			longestSession = longestSession,
			persona = persona,
		)
	}

	private fun isFormatTag(tag: String): Boolean {
		return when (tag.lowercase()) {
			"webtoon", "long strip", "full color", "official colored", "manhwa", "manhua", "manga", "oneshot" -> true
			else -> false
		}
	}

	private fun buildPersona(
		nightShare: Float,
		webtoonShare: Float,
		longestSessionMinutes: Int,
		titlesStarted: Int,
		topGenre: String,
	): WrapPersona = when {
		nightShare >= 0.35f -> WrapPersona(
			name = "The Midnight Binger",
			tagline = "Just one more chapter, said three hours ago.",
			traits = listOf("After-dark reader", topGenre, "One more chapter"),
		)

		longestSessionMinutes >= 90 -> WrapPersona(
			name = "The Marathon Reader",
			tagline = "Once a story hooks you, nothing breaks the streak.",
			traits = listOf("Long sessions", topGenre, "Deep focus"),
		)

		webtoonShare >= 0.65f -> WrapPersona(
			name = "The Endless Scroller",
			tagline = "Built for long strips and cliffhangers.",
			traits = listOf("Webtoon fan", topGenre, "Fast pager"),
		)

		titlesStarted >= 20 -> WrapPersona(
			name = "The Series Explorer",
			tagline = "Always hunting for the next hidden gem.",
			traits = listOf("Wide library", topGenre, "Curious reader"),
		)

		else -> WrapPersona(
			name = "The Dedicated Reader",
			tagline = "Consistent chapters, favourite worlds, zero wasted pages.",
			traits = listOf("Steady pace", topGenre, "Loyal reader"),
		)
	}

	internal companion object {

		private const val MIN_GENRE_SHARE = 0.01f

		internal fun computeGenreShares(genreMinutes: Map<String, Int>): List<WrapGenre> {
			val topGenresRaw = genreMinutes.entries
				.sortedByDescending { it.value }
				.take(5)
			if (topGenresRaw.isEmpty()) {
				return listOf(WrapGenre("General", 1f))
			}
			val genreTotal = topGenresRaw.sumOf { it.value }.coerceAtLeast(1).toFloat()
			var remaining = 1f
			return topGenresRaw.mapIndexed { idx, entry ->
				val share = if (idx == topGenresRaw.lastIndex) {
					remaining.coerceAtLeast(MIN_GENRE_SHARE)
				} else {
					val tailReserve = (topGenresRaw.lastIndex - idx) * MIN_GENRE_SHARE
					val maxShare = (remaining - tailReserve).coerceAtLeast(MIN_GENRE_SHARE)
					val s = (entry.value / genreTotal).coerceIn(MIN_GENRE_SHARE, maxShare)
					remaining = (remaining - s).coerceAtLeast(0f)
					s
				}
				WrapGenre(name = entry.key, share = share)
			}
		}
	}
}
