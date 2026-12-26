package org.koitharu.kotatsu.tracker.domain.model

import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.ifZero

sealed interface MangaUpdates {

	val manga: Manga

	data class Success(
		override val manga: Manga,
		val branch: String?,
		val newChapters: List<MangaChapter>,
		val isValid: Boolean,
		/** See [MangaTracking.lastNumber] */
		val lastNumber: Float = 0f,
		/** How many of [newChapters] were already reported from another translation */
		val alreadyCounted: Int = 0,
	) : MangaUpdates {

		fun isNotEmpty() = newChapters.isNotEmpty()

		fun isOtherTranslation(chapter: MangaChapter) = chapter.branch != branch

		/** Name of the translation of [chapter], null if it is the one being read */
		fun otherTranslationOf(chapter: MangaChapter): String? = chapter.branch.takeIf { isOtherTranslation(chapter) }

		fun lastChapterDate(): Long {
			val lastChapter = newChapters.lastOrNull()
			return lastChapter?.uploadDate?.ifZero { System.currentTimeMillis() }
				?: (manga.chapters?.lastOrNull()?.uploadDate ?: 0L)
		}
	}

	data class Failure(
		override val manga: Manga,
		val error: Throwable?,
	) : MangaUpdates {

		fun shouldRetry() = error is TooManyRequestExceptions
	}
}
