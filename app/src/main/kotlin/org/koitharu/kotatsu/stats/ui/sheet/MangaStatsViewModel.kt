package org.koitharu.kotatsu.stats.ui.sheet

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.stats.data.StatsRepository
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.roundToInt

@Immutable
data class MangaDayStat(
	val date: LocalDate,
	val pages: Int,
	val durationMs: Long,
) {

	val minutes: Int
		get() = if (durationMs > 0L) (durationMs / 60_000L).toInt().coerceAtLeast(1) else 0
}

@Immutable
data class MangaStatsUiState(
	val manga: Manga,
	val title: String,
	val sourceTitle: String,
	val coverUrl: String?,
	val fallbackCoverUrl: String?,
	val totalDurationMs: Long,
	val totalPages: Int,
	val sessionsCount: Int,
	val activeDays: Int,
	val progress: Float,
	val totalChapters: Int,
	val chaptersRead: Int,
	val isFinished: Boolean,
	val firstReadDate: LocalDate?,
	val lastReadDate: LocalDate?,
	val dailyActivity: List<MangaDayStat>,
	val isLoading: Boolean = false,
) {

	val totalMinutes: Int
		get() = if (totalDurationMs > 0L) (totalDurationMs / 60_000L).toInt().coerceAtLeast(1) else 0

	val isEmpty: Boolean
		get() = totalPages <= 0 && totalDurationMs <= 0L && sessionsCount <= 0

	val avgMinutesPerSession: Int
		get() = if (sessionsCount <= 0 || totalDurationMs <= 0L) {
			0
		} else {
			(totalMinutes.toFloat() / sessionsCount).roundToInt().coerceAtLeast(1)
		}

	val avgPagesPerSession: Int
		get() = if (sessionsCount <= 0 || totalPages <= 0) {
			0
		} else {
			(totalPages.toFloat() / sessionsCount).roundToInt().coerceAtLeast(1)
		}

	val avgPagesPerDay: Int
		get() = if (activeDays <= 0 || totalPages <= 0) {
			0
		} else {
			(totalPages.toFloat() / activeDays).roundToInt().coerceAtLeast(1)
		}

	val recentDays: List<MangaDayStat>
		get() = dailyActivity.takeLast(7)
}

@HiltViewModel
class MangaStatsViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val repository: StatsRepository,
) : BaseViewModel() {

	val manga = savedStateHandle.require<ParcelableManga>(AppRouter.KEY_MANGA).manga

	val uiState = MutableStateFlow(
		MangaStatsUiState(
			manga = manga,
			title = manga.title,
			sourceTitle = manga.source.name,
			coverUrl = manga.coverUrl?.takeIf { it.isNotBlank() } ?: manga.largeCoverUrl?.takeIf { it.isNotBlank() },
			fallbackCoverUrl = manga.largeCoverUrl?.takeIf { it.isNotBlank() && it != manga.coverUrl },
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
			isLoading = true,
		),
	)

	init {
		launchLoadingJob(Dispatchers.Default) {
			uiState.value = repository.getMangaStats(manga)
		}
	}
}
