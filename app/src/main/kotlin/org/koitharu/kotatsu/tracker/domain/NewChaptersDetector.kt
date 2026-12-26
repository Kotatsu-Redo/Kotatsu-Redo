package org.koitharu.kotatsu.tracker.domain

import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import java.util.concurrent.TimeUnit

/** The main functionality of tracker: finds new chapters. Kept free of Android and I/O for unit tests. */
object NewChaptersDetector {

	private const val MAX_STALE_CHAPTER_DAYS = 90L

	enum class Anchor { NO_BASELINE, CHAPTER_ID, DATE, HISTORY, NONE }

	class Result(
		val updates: MangaUpdates.Success,
		val anchor: Anchor,
		/** New chapters left out because they are read or too old */
		val dropped: List<MangaChapter> = emptyList(),
	)

	/**
	 * @param branch the translation being read
	 * @param readChapters number of read chapters in [branch]. Slow, so only called if something new is found
	 */
	inline fun detect(
		track: MangaTracking,
		manga: Manga,
		branch: String?,
		historyChapterId: Long,
		isAllTranslations: Boolean,
		now: Long,
		readChapters: () -> Int,
	): Result {
		val own = compare(track, manga, branch, historyChapterId)
		val found = if (isAllTranslations) addOtherTranslations(own, track, historyChapterId) else own
		return if (found.updates.isValid && found.updates.newChapters.isNotEmpty()) {
			dropReadAndStale(found, track, readChapters(), now)
		} else {
			found
		}
	}

	/**
	 * Checks new chapters in the [branch] of [manga] comparing to the [track].
	 *
	 * Comparison anchors, tried in order:
	 *  1. [MangaTracking.lastChapterId] — the tracker's own baseline.
	 *  2. [MangaTracking.lastChapterDate] — upload date of the last known chapter; robust to id
	 *     churn (some sources rotate chapter URLs, which changes the derived ids on every fetch).
	 *     This is the proper baseline, advanced by the caller on every successful check, so it does
	 *     not re-flag the same chapters on subsequent runs.
	 *  3. [historyChapterId] — the user's reading position; a last resort when the track has no
	 *     usable id or date (e.g. a stale backup). May surface a large batch once; the caller then
	 *     records a fresh date baseline so it does not repeat.
	 *
	 * If none of the anchors are usable we re-baseline silently (no notification).
	 */
	fun compare(
		track: MangaTracking,
		manga: Manga,
		branch: String?,
		historyChapterId: Long,
	): Result {
		val chapters = manga.getChapters(branch)
		if (track.isEmpty()) {
			// First check (fresh install, restored backup or new manga): there is no tracker
			// baseline, but the user's reading position is one. Anchoring on it surfaces the
			// chapters released since the user last read, instead of silently swallowing them
			// into the new baseline; dropReadAndStale then drops read/old ones.
			if (historyChapterId != 0L && chapters.isNotEmpty()) {
				compareAgainst(manga, branch, chapters, historyChapterId)?.let {
					return Result(it, Anchor.HISTORY)
				}
			}
			return Result(MangaUpdates.Success(manga, branch, emptyList(), isValid = false), Anchor.NO_BASELINE)
		}
		compareAgainst(manga, branch, chapters, track.lastChapterId)?.let {
			return Result(it, Anchor.CHAPTER_ID)
		}
		// lastChapterId is stale (not in the fresh list) -> prefer the date baseline.
		compareByDate(manga, branch, chapters, track.lastChapterDate?.toEpochMilli() ?: 0L)?.let {
			return Result(it, Anchor.DATE)
		}
		// No usable id or date -> last resort: the user's reading position.
		if (historyChapterId != 0L && historyChapterId != track.lastChapterId) {
			compareAgainst(manga, branch, chapters, historyChapterId)?.let {
				return Result(it, Anchor.HISTORY)
			}
		}
		// Nothing usable; can't tell what's new. Re-baseline silently.
		return Result(MangaUpdates.Success(manga, branch, emptyList(), isValid = false), Anchor.NONE)
	}

	/**
	 * Adds chapters that only other translations have. [MangaTracking.lastNumber] keeps the same chapter from being
	 * reported again for each translation. If it is not set yet, only manga with history get anything reported.
	 */
	fun addOtherTranslations(own: Result, track: MangaTracking, historyChapterId: Long): Result {
		val updates = own.updates
		val ownNumber = OtherTranslations.highestNumber(updates.manga, updates.branch)
		if (ownNumber <= 0f) {
			return own
		}
		val knownNumber = maxOf(ownNumber, track.lastNumber)
		val ahead = OtherTranslations.findAfter(updates.manga, updates.branch, knownNumber)
		val isReported = updates.isValid && (track.lastNumber > 0f || historyChapterId != 0L)
		return Result(
			updates = updates.copy(
				newChapters = if (isReported) updates.newChapters + ahead else updates.newChapters,
				lastNumber = ahead.lastOrNull()?.number ?: knownNumber,
			),
			anchor = own.anchor,
		)
	}

	fun dropReadAndStale(found: Result, track: MangaTracking, readChapters: Int, now: Long): Result {
		val updates = found.updates
		val chapters = updates.manga.getChapters(updates.branch)
		val minChapterDate = now - TimeUnit.DAYS.toMillis(MAX_STALE_CHAPTER_DAYS)
		var otherIndex = chapters.size // other translations continue from the end of this one
		val filtered = updates.newChapters.filter { chapter ->
			val index = if (updates.isOtherTranslation(chapter)) {
				otherIndex++
			} else {
				chapters.indexOfFirst { it.id == chapter.id }
			}
			val isUnread = readChapters <= 0 || index < 0 || index >= readChapters
			isUnread && (chapter.uploadDate == 0L || chapter.uploadDate >= minChapterDate)
		}
		return Result(
			updates = updates.copy(
				newChapters = filtered,
				alreadyCounted = if (updates.lastNumber > 0f) {
					filtered.count { it.number > 0f && it.number <= track.lastNumber }
				} else {
					0
				},
			),
			anchor = found.anchor,
			dropped = updates.newChapters - filtered.toSet(),
		)
	}

	/** New chapters left after reading [currentChapterId], out of [newChapters] in all translations */
	fun countAfterReading(track: MangaTracking, manga: Manga, branch: String?, currentChapterId: Long, newChapters: Int): Int {
		if (newChapters <= 0) {
			return 0
		}
		val chapters = manga.getChapters(branch)
		val chapterIndex = chapters.indexOfFirst { x -> x.id == currentChapterId }
		val ownNumber = if (track.lastNumber > 0f) OtherTranslations.highestNumber(manga, branch) else 0f
		val ahead = if (ownNumber > 0f) OtherTranslations.findAfter(manga, branch, ownNumber) else emptyList()
		val inOthers = ahead.count { it.number <= track.lastNumber }.coerceAtMost(newChapters)
		val inOwn = newChapters - inOthers
		val left = when {
			inOwn == 0 -> 0
			chapterIndex < 0 -> inOwn
			chapterIndex >= chapters.size - inOwn -> chapters.lastIndex - chapterIndex
			else -> inOwn
		}
		return left + inOthers
	}

	/**
	 * Returns a result if [anchorChapterId] is a usable anchor in [chapters] (either it is the last
	 * chapter, or there are some chapters after it), or `null` if the anchor is absent from the list.
	 */
	private fun compareAgainst(
		manga: Manga,
		branch: String?,
		chapters: List<MangaChapter>,
		anchorChapterId: Long,
	): MangaUpdates.Success? {
		val newChapters = chapters.takeLastWhile { x -> x.id != anchorChapterId }
		return when {
			newChapters.isEmpty() -> MangaUpdates.Success(
				manga = manga,
				branch = branch,
				newChapters = emptyList(),
				isValid = chapters.lastOrNull()?.id == anchorChapterId,
			)

			newChapters.size == chapters.size -> null // anchor not found in the list

			else -> MangaUpdates.Success(manga, branch, newChapters, isValid = true)
		}
	}

	/**
	 * Date-based fallback: chapters uploaded strictly after [lastChapterDateMillis] are considered
	 * new. Returns `null` when the date is unusable (zero, or older than every chapter — which would
	 * flag the whole list and is more likely a data glitch than a real update).
	 */
	private fun compareByDate(
		manga: Manga,
		branch: String?,
		chapters: List<MangaChapter>,
		lastChapterDateMillis: Long,
	): MangaUpdates.Success? {
		if (lastChapterDateMillis <= 0L) return null
		val newChapters = chapters.filter { it.uploadDate > lastChapterDateMillis }
		return when {
			newChapters.isEmpty() -> MangaUpdates.Success(manga, branch, emptyList(), isValid = true)
			newChapters.size == chapters.size -> null
			else -> MangaUpdates.Success(manga, branch, newChapters, isValid = true)
		}
	}
}
