package org.koitharu.kotatsu.tracker.domain.model

import org.koitharu.kotatsu.parsers.model.Manga
import java.time.Instant

data class MangaTracking(
	val manga: Manga,
	val lastChapterId: Long,
	val lastCheck: Instant?,
	val lastChapterDate: Instant?,
	val newChapters: Int,
	/** Highest chapter number seen in any translation, 0 if never checked */
	val lastNumber: Float = 0f,
) {

	fun isEmpty(): Boolean {
		return lastChapterId == 0L
	}
}
