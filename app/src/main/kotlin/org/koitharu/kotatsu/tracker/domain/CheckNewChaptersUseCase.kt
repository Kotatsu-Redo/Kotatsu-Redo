package org.koitharu.kotatsu.tracker.domain

import android.util.Log
import coil3.request.CachePolicy
import org.koitharu.kotatsu.core.model.getPreferredBranch
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.parser.CachingMangaRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.MultiMutex
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toInstantOrNull
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CheckNewChaptersUseCase @Inject constructor(
	private val repository: TrackingRepository,
	private val historyRepository: HistoryRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val localMangaRepository: LocalMangaRepository,
	private val settings: AppSettings,
) {

	private val mutex = MultiMutex<Long>()

	suspend operator fun invoke(manga: Manga): MangaUpdates = mutex.withLock(manga.id) {
		repository.updateTracks()
		val tracking = repository.getTrackOrNull(manga)
		if (tracking == null) {
			Log.w(
				TAG,
				"[${manga.id}] \"${manga.title}\": no track row after updateTracks - manga is not tracked " +
					"(not in history/tracked favourite category, or tracking sources disabled)",
			)
			return@withLock MangaUpdates.Failure(
				manga = manga,
				error = null,
			)
		}
		invokeImpl(tracking)
	}

	suspend operator fun invoke(track: MangaTracking): MangaUpdates = mutex.withLock(track.manga.id) {
		invokeImpl(track)
	}

	suspend operator fun invoke(manga: Manga, currentChapterId: Long) = mutex.withLock(manga.id) {
		runCatchingCancellable {
			repository.updateTracks()
			val details = getFullManga(manga)
			val track = repository.getTrackOrNull(manga) ?: return@withLock
			val branch = checkNotNull(details.chapters?.findById(currentChapterId)).branch
			val chapters = details.getChapters(branch)
			val lastChapter = chapters.lastOrNull()
			// Credit chapters that appeared since the previously tracked last chapter.
			// Without this, opening the reader on an older chapter while a release
			// dropped in the meantime would advance lastChapterId past the unseen
			// chapter without ever flagging it as new, hiding it from the Updates tab.
			val prevLastIndex = chapters.indexOfFirst { it.id == track.lastChapterId }
			val isAllTranslations = settings.isTrackerAllTranslations && track.lastNumber > 0f
			val ownNumber = if (isAllTranslations) OtherTranslations.highestNumber(details, branch) else 0f
			val addedSinceLastTrack = when {
				prevLastIndex >= 0 -> chapters.lastIndex - prevLastIndex
				// Switched to another translation, so lastChapterId is not in this list
				ownNumber > 0f -> chapters.count { it.number > track.lastNumber }
				else -> 0
			}
			val tracking = MangaTracking(
				manga = details,
				lastChapterId = lastChapter?.id ?: 0L,
				lastCheck = Instant.now(),
				lastChapterDate = lastChapter?.uploadDate?.toInstantOrNull() ?: track.lastChapterDate,
				newChapters = NewChaptersDetector.countAfterReading(
					track = if (isAllTranslations) track else track.copy(lastNumber = 0f),
					manga = details,
					branch = branch,
					currentChapterId = currentChapterId,
					newChapters = track.newChapters + addedSinceLastTrack,
				),
				lastNumber = maxOf(track.lastNumber, ownNumber),
			)
			repository.mergeWith(tracking)
		}.onFailure { e ->
			e.printStackTraceDebug()
		}.isSuccess
	}

	/** Runs a check on [manga] with a fake release added. Nothing is saved. */
	suspend fun simulate(
		manga: Manga,
		scenario: ReleaseSimulator.Scenario,
		title: (MangaChapter) -> String?,
	): MangaUpdates.Success {
		val details = getFullManga(manga)
		val lastChapterId = repository.getTrackOrNull(manga)?.lastChapterId ?: 0L
		val historyChapterId = historyRepository.getOne(manga)?.chapterId ?: 0L
		val branch = getBranch(details, lastChapterId, historyChapterId)
		return detect(
			track = ReleaseSimulator.trackAfterCheck(details, branch).copy(manga = manga),
			details = ReleaseSimulator.release(details, branch, scenario, System.currentTimeMillis(), title),
		)
	}

	private suspend fun invokeImpl(track: MangaTracking): MangaUpdates = runCatchingCancellable {
		detect(track, getFullManga(track.manga))
	}.getOrElse { error ->
		MangaUpdates.Failure(
			manga = track.manga,
			error = error,
		)
	}.also { updates ->
		repository.saveUpdates(updates)
	}

	private suspend fun detect(track: MangaTracking, details: Manga): MangaUpdates.Success {
		val history = historyRepository.getOne(track.manga)
		val historyChapterId = history?.chapterId ?: 0L
		val branch = getBranch(details, track.lastChapterId, historyChapterId)
		val result = NewChaptersDetector.detect(
			track = track,
			manga = details,
			branch = branch,
			historyChapterId = historyChapterId,
			isAllTranslations = settings.isTrackerAllTranslations,
			now = System.currentTimeMillis(),
			readChapters = {
				maxOf(
					history.getReadChaptersCount(details.getChapters(branch)),
					historyRepository.findSimilarByTitle(details, SIMILAR_HISTORY_LIMIT)
						.maxOfOrNull { it.estimatedReadChaptersCount() } ?: 0,
				)
			},
		)
		Log.i(
			TAG,
			"[${details.id}] \"${details.title}\": compared by ${result.anchor} in branch \"$branch\", " +
				"new=${result.updates.newChapters.size}, isValid=${result.updates.isValid} " +
				"(lastChapterId=${track.lastChapterId}, lastChapterDate=${track.lastChapterDate}, " +
				"lastNumber=${track.lastNumber}, historyChapterId=$historyChapterId)",
		)
		if (result.dropped.isNotEmpty()) {
			Log.i(
				TAG,
				"[${details.id}] \"${details.title}\": dropped ${result.dropped.size} new chapter(s) as read/stale: " +
					result.dropped.joinToString(limit = DROPPED_CHAPTERS_LOG_LIMIT) { x -> x.name },
			)
		}
		return result.updates
	}

	private fun getBranch(manga: Manga, trackChapterId: Long, historyChapterId: Long): String? {
		manga.chapters?.findById(historyChapterId)?.let {
			return it.branch
		}
		manga.chapters?.findById(trackChapterId)?.let {
			return it.branch
		}
		// fallback
		return manga.getPreferredBranch(null)
	}

	private suspend fun getFullManga(manga: Manga): Manga = when {
		manga.isLocal -> fetchDetails(
			requireNotNull(localMangaRepository.getRemoteManga(manga)) {
				"Local manga is not supported"
			},
		)

		manga.chapters.isNullOrEmpty() -> fetchDetails(manga)
		else -> manga
	}

	private suspend fun fetchDetails(manga: Manga): Manga {
		val repo = mangaRepositoryFactory.create(manga.source)
		return if (repo is CachingMangaRepository) {
			repo.getDetails(manga, CachePolicy.WRITE_ONLY)
		} else {
			repo.getDetails(manga)
		}
	}

	private fun MangaHistory?.getReadChaptersCount(chapters: List<MangaChapter>): Int {
		if (this == null) {
			return 0
		}
		val index = chapters.indexOfFirst { it.id == chapterId }
		return when {
			index >= 0 -> index + 1
			else -> estimatedReadChaptersCount().coerceAtMost(chapters.size)
		}
	}

	private fun MangaHistory.estimatedReadChaptersCount(): Int {
		if (chaptersCount <= 0 || !ReadingProgress.isValid(percent)) {
			return 0
		}
		return if (ReadingProgress.isCompleted(percent)) {
			chaptersCount
		} else {
			(percent * chaptersCount).toInt().coerceIn(0, chaptersCount)
		}
	}

	private companion object {

		const val TAG = "Tracker"
		const val SIMILAR_HISTORY_LIMIT = 8
		const val DROPPED_CHAPTERS_LOG_LIMIT = 10
	}
}
