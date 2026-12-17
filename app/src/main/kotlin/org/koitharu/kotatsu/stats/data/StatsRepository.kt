package org.koitharu.kotatsu.stats.data

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.ContentRating
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.withOverride
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.stats.domain.StatsRecord
import org.koitharu.kotatsu.stats.ui.compose.CategoryChip
import org.koitharu.kotatsu.stats.ui.compose.DayActivity
import org.koitharu.kotatsu.stats.ui.compose.StatsRange
import org.koitharu.kotatsu.stats.ui.compose.StatsUiState
import org.koitharu.kotatsu.stats.ui.compose.TopSeriesItem
import org.koitharu.kotatsu.stats.ui.sheet.MangaDayStat
import org.koitharu.kotatsu.stats.ui.sheet.MangaStatsUiState
import org.koitharu.kotatsu.wrap.domain.WrapAvailability
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.NavigableMap
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.math.roundToInt

class StatsRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
	private val db: MangaDatabase,
) {

	suspend fun getReadingStats(period: StatsPeriod, categories: Set<Long>): List<StatsRecord> {
		val fromDate = if (period == StatsPeriod.ALL) {
			0L
		} else {
			System.currentTimeMillis() - TimeUnit.DAYS.toMillis(period.days.toLong())
		}
		val stats = db.getStatsDao().getDurationStats(fromDate, null, categories)
		val result = ArrayList<StatsRecord>(stats.size)
		var other = StatsRecord(null, 0)
		val total = stats.values.sum()
		for ((mangaEntity, duration) in stats) {
			val manga = mangaEntity.toManga(emptySet(), null)
			val percent = duration.toDouble() / total
			if (percent < 0.05) {
				other = other.copy(duration = other.duration + duration)
			} else {
				result += StatsRecord(
					manga = manga,
					duration = duration,
				)
			}
		}
		if (other.duration != 0L) {
			result += other
		}
		return result
	}

	suspend fun getTimePerPage(mangaId: Long): Long = db.withTransaction {
		val dao = db.getStatsDao()
		val pages = dao.getReadPagesCount(mangaId)
		val time = if (pages >= 10) {
			dao.getAverageTimePerPage(mangaId)
		} else {
			dao.getAverageTimePerPage()
		}
		time
	}

	suspend fun getTotalPagesRead(mangaId: Long): Int {
		return db.getStatsDao().getReadPagesCount(mangaId)
	}

	suspend fun getMangaTimeline(mangaId: Long): NavigableMap<Long, Int> {
		val entities = db.getStatsDao().findAll(mangaId)
		val map = TreeMap<Long, Int>()
		for (e in entities) {
			map[e.startedAt] = e.pages
		}
		return map
	}

	suspend fun getBentoStats(
		range: StatsRange,
		categories: List<FavouriteCategory>,
		selectedCategories: Set<Long>,
	): StatsUiState {
		val dao = db.getStatsDao()
		val now = System.currentTimeMillis()
		val zone = ZoneId.systemDefault()
		val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
		val fromMillis = range.fromMillis(now, zone)

		val rows = dao.getSessionRows(fromMillis, null, selectedCategories)
		val previousMinutes = when (range) {
			StatsRange.ALL -> null
			StatsRange.DAY -> {
				val yesterdayStart = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
				val prevRows = dao.getSessionRows(yesterdayStart, fromMillis, selectedCategories)
				(prevRows.sumOf { it.duration } / 60_000L).toInt()
			}

			else -> {
				val spanMs = TimeUnit.DAYS.toMillis(range.days.toLong())
				val prevRows = dao.getSessionRows((fromMillis - spanMs).coerceAtLeast(0L), fromMillis, selectedCategories)
				(prevRows.sumOf { it.duration } / 60_000L).toInt()
			}
		}

		val totalDurationMs = rows.sumOf { it.duration }
		val totalMinutes = if (totalDurationMs > 0L) {
			(totalDurationMs / 60_000L).toInt().coerceAtLeast(1)
		} else {
			0
		}
		val pagesRead = rows.sumOf { it.pages }
		val sessionsCount = rows.size

		// Last 84 days activity (for lastSevenDays bars & streak dots)
		val days84Start = today.minusDays(83).atStartOfDay(zone).toInstant().toEpochMilli()
		val recentRows = if (fromMillis <= days84Start) rows else dao.getSessionRows(days84Start, null, selectedCategories)
		val byDateDuration = HashMap<LocalDate, Long>()
		val byDatePages = HashMap<LocalDate, Int>()
		val hourlyMs = LongArray(24)
		for (r in recentRows) {
			val zdt = Instant.ofEpochMilli(r.startedAt).atZone(zone)
			val d = zdt.toLocalDate()
			byDateDuration[d] = (byDateDuration[d] ?: 0L) + r.duration
			byDatePages[d] = (byDatePages[d] ?: 0) + r.pages
		}
		for (r in rows) {
			val hour = Instant.ofEpochMilli(r.startedAt).atZone(zone).hour
			hourlyMs[hour] += r.duration
		}
		val days = List(84) { i ->
			val date = today.minusDays((83 - i).toLong())
			DayActivity(
				date = date,
				minutes = ((byDateDuration[date] ?: 0L) / 60_000L).toInt(),
				pages = byDatePages[date] ?: 0,
			)
		}

		// Streaks from all recorded reading dates
		val allTimestamps = dao.getAllSessionTimestamps()
		val activeDates = allTimestamps.mapTo(HashSet()) { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
		var currentStreak = 0
		var cursor = if (today in activeDates) today else today.minusDays(1)
		while (cursor in activeDates) {
			currentStreak++
			cursor = cursor.minusDays(1)
		}
		var longestStreak = 0
		if (activeDates.isNotEmpty()) {
			val sortedDates = activeDates.sorted()
			var run = 1
			longestStreak = 1
			for (i in 1 until sortedDates.size) {
				if (sortedDates[i] == sortedDates[i - 1].plusDays(1)) {
					run++
					if (run > longestStreak) longestStreak = run
				} else {
					run = 1
				}
			}
		}

		// Group sessions by manga for Top Series
		val byManga = LinkedHashMap<Long, MutableList<StatsSessionRow>>()
		for (r in rows) {
			byManga.getOrPut(r.mangaId) { ArrayList() }.add(r)
		}
		val allSeries = byManga.entries.map { (mangaId, group) ->
			val first = group.first()
			val durationMin = (group.sumOf { it.duration } / 60_000L).toInt().coerceAtLeast(if (group.isNotEmpty()) 1 else 0)
			val pages = group.sumOf { it.pages }
			val mangaSrc = MangaSource(first.source)
			val sourceTitle = runCatching { mangaSrc.getTitle(context) }.getOrDefault(first.source)
			val progress = first.historyPercent.coerceIn(0f, 1f)
			val estChapters = if (first.chapters > 0 && progress > 0f) {
				(first.chapters * progress).roundToInt().coerceAtLeast(1)
			} else {
				(pages / 18).coerceAtLeast(if (pages > 0) 1 else 0)
			}
			TopSeriesItem(
				mangaId = mangaId,
				title = first.title.ifBlank { "#$mangaId" },
				source = sourceTitle,
				coverUrl = first.coverUrl.takeIf { it.isNotBlank() },
				minutes = durationMin,
				pagesRead = pages,
				chaptersRead = estChapters,
				progress = progress,
				isFinished = progress >= 0.99f,
				mangaSource = mangaSrc,
				fallbackCoverUrl = first.fallbackCoverUrl.takeIf { it.isNotBlank() && it != first.coverUrl },
			)
		}.sortedByDescending { it.minutes }

		val totalChaptersRead = allSeries.sumOf { it.chaptersRead }
		val spanDays = if (range == StatsRange.ALL) {
			val firstTs = allTimestamps.firstOrNull()
			if (firstTs != null) {
				val firstDate = Instant.ofEpochMilli(firstTs).atZone(zone).toLocalDate()
				(today.toEpochDay() - firstDate.toEpochDay() + 1).toInt().coerceAtLeast(1)
			} else {
				1
			}
		} else {
			range.days
		}

		val earliestSessionMs = dao.getEarliestSessionTimestamp()
		return StatsUiState(
			range = range,
			today = today,
			spanDays = spanDays,
			categories = categories.map { CategoryChip(it.id, it.title, it.id in selectedCategories) },
			totalMinutes = totalMinutes,
			previousMinutes = previousMinutes,
			pagesRead = pagesRead,
			chaptersRead = totalChaptersRead,
			seriesCount = allSeries.size,
			sessions = sessionsCount,
			currentStreak = currentStreak,
			longestStreak = longestStreak,
			days = days,
			hourlyMinutes = hourlyMs.map { (it / 60_000L).toInt() },
			topSeries = allSeries,
			otherMinutes = 0,
			genres = emptyList(),
			wrapYear = today.year,
			isWrapEligible = WrapAvailability.hasEnoughStats(earliestSessionMs),
		)
	}

	suspend fun findManga(mangaId: Long): Manga? {
		val manga = db.getMangaDao().find(mangaId)?.toManga() ?: return null
		val override = db.getPreferencesDao().find(mangaId)?.toOverrideOrNull()
		return manga.withOverride(override)
	}

	suspend fun getMangaStats(manga: Manga): MangaStatsUiState {
		val prefs = db.getPreferencesDao().find(manga.id)
		val override = prefs?.toOverrideOrNull()
		val stored = db.getMangaDao().find(manga.id)?.manga
		val resolvedManga = manga.withOverride(override)

		val coverCandidates = listOfNotNull(
			prefs?.coverUrlOverride?.takeIf { it.isNotBlank() },
			manga.coverUrl?.takeIf { it.isNotBlank() },
			manga.largeCoverUrl?.takeIf { it.isNotBlank() },
			stored?.coverUrl?.takeIf { it.isNotBlank() },
			stored?.largeCoverUrl?.takeIf { it.isNotBlank() },
		).distinct()

		val sessions = db.getStatsDao().findAll(manga.id)
		val history = db.getHistoryDao().find(manga.id)
		val zone = ZoneId.systemDefault()

		val byDate = TreeMap<LocalDate, Pair<Int, Long>>()
		var totalDurationMs = 0L
		var totalPages = 0
		for (session in sessions) {
			totalDurationMs += session.duration.coerceAtLeast(0L)
			totalPages += session.pages.coerceAtLeast(0)
			val date = Instant.ofEpochMilli(session.startedAt).atZone(zone).toLocalDate()
			val prev = byDate[date]
			byDate[date] = ((prev?.first ?: 0) + session.pages.coerceAtLeast(0)) to
				((prev?.second ?: 0L) + session.duration.coerceAtLeast(0L))
		}

		val dailyActivity = byDate.entries.map { (date, pair) ->
			MangaDayStat(
				date = date,
				pages = pair.first,
				durationMs = pair.second,
			)
		}

		val progress = (history?.percent ?: 0f).coerceIn(0f, 1f)
		val totalChapters = (history?.chaptersCount ?: 0).coerceAtLeast(0)
		val chaptersRead = if (totalChapters > 0 && progress > 0f) {
			(totalChapters * progress).roundToInt().coerceIn(1, totalChapters)
		} else {
			0
		}
		val sourceTitle = runCatching { resolvedManga.source.getTitle(context) }
			.getOrDefault(resolvedManga.source.name)

		return MangaStatsUiState(
			manga = resolvedManga,
			title = resolvedManga.title.ifBlank { stored?.title.orEmpty().ifBlank { "#${manga.id}" } },
			sourceTitle = sourceTitle,
			coverUrl = coverCandidates.firstOrNull(),
			fallbackCoverUrl = coverCandidates.getOrNull(1),
			totalDurationMs = totalDurationMs,
			totalPages = totalPages,
			sessionsCount = sessions.size,
			activeDays = dailyActivity.size,
			progress = progress,
			totalChapters = totalChapters,
			chaptersRead = chaptersRead,
			isFinished = progress >= 0.99f,
			firstReadDate = dailyActivity.firstOrNull()?.date,
			lastReadDate = dailyActivity.lastOrNull()?.date,
			dailyActivity = dailyActivity,
			isLoading = false,
		)
	}

	private fun MangaPrefsEntity.toOverrideOrNull(): MangaOverride? {
		return if (titleOverride.isNullOrEmpty() && coverUrlOverride.isNullOrEmpty() && contentRatingOverride.isNullOrEmpty()) {
			null
		} else {
			MangaOverride(
				coverUrl = coverUrlOverride?.nullIfEmpty(),
				title = titleOverride?.nullIfEmpty(),
				contentRating = ContentRating(contentRatingOverride),
			)
		}
	}

	/**
	 * Debug helper: populates realistic reading sessions over the last 45 days attached to real
	 * manga/books already in the local database so covers, streaks, 7-day bars, and trends can be
	 * verified immediately.
	 */
	suspend fun seedDebugStats() = db.withTransaction {
		val dao = db.getStatsDao()
		val mangaIds = dao.findSampleMangaIds(6)
		if (mangaIds.isEmpty()) return@withTransaction
		val now = System.currentTimeMillis()
		val dayMs = TimeUnit.DAYS.toMillis(1)
		val hourMs = TimeUnit.HOURS.toMillis(1)
		val minMs = TimeUnit.MINUTES.toMillis(1)
		// Last 7 days (guaranteed active streak + clear peak day)
		val last7Minutes = intArrayOf(48, 92, 134, 65, 54, 82, 38)
		for (i in last7Minutes.indices) {
			val daysAgo = (6 - i).toLong()
			val mangaId = mangaIds[i % mangaIds.size]
			val minutes = last7Minutes[i]
			dao.upsert(
				StatsEntity(
					mangaId = mangaId,
					startedAt = now - daysAgo * dayMs - 2 * hourMs,
					duration = minutes * minMs,
					pages = (minutes * 2.4f).roundToInt(),
				),
			)
		}
		// Earlier this month (days 8..27)
		for (day in 8..26 step 2) {
			val mangaId = mangaIds[day % mangaIds.size]
			val minutes = 35 + (day * 7) % 65
			dao.upsert(
				StatsEntity(
					mangaId = mangaId,
					startedAt = now - day.toLong() * dayMs - 3 * hourMs,
					duration = minutes * minMs,
					pages = (minutes * 2.2f).roundToInt(),
				),
			)
		}
		// Prior month window (days 32..52) so the trend pill shows a real % delta
		for (day in 32..52 step 3) {
			val mangaId = mangaIds[day % mangaIds.size]
			val minutes = 30 + (day * 5) % 45
			dao.upsert(
				StatsEntity(
					mangaId = mangaId,
					startedAt = now - day.toLong() * dayMs - 4 * hourMs,
					duration = minutes * minMs,
					pages = (minutes * 2.0f).roundToInt(),
				),
			)
		}
	}

	suspend fun clearStats() {
		db.getStatsDao().clear()
	}

	fun observeHasStats(mangaId: Long): Flow<Boolean> = settings.observeAsFlow(AppSettings.KEY_STATS_ENABLED) {
		isStatsEnabled
	}.flatMapLatest { isEnabled ->
		if (isEnabled) {
			db.getStatsDao().observeRowCount(mangaId).map { it > 0 }
		} else {
			flowOf(false)
		}
	}.distinctUntilChanged()
}
