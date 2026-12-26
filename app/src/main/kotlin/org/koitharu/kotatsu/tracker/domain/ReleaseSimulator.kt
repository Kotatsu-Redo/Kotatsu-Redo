package org.koitharu.kotatsu.tracker.domain

import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import java.time.Instant

/** Fake releases for testing the tracker */
object ReleaseSimulator {

	const val TRANSLATION = "Test translation"

	private const val CHAPTER_ID = Long.MIN_VALUE

	enum class Scenario {
		SAME_TRANSLATION,
		OTHER_TRANSLATION,

		/** Another translation of a chapter that is already out */
		KNOWN_CHAPTER,
	}

	/** The track as it would be right after checking [manga] */
	fun trackAfterCheck(manga: Manga, branch: String?): MangaTracking {
		val lastChapter = manga.getChapters(branch).lastOrNull()
		return MangaTracking(
			manga = manga,
			lastChapterId = lastChapter?.id ?: 0L,
			lastCheck = null,
			lastChapterDate = lastChapter?.uploadDate?.takeIf { it > 0L }?.let(Instant::ofEpochMilli),
			newChapters = 0,
			lastNumber = highestNumber(manga, branch),
		)
	}

	fun release(manga: Manga, branch: String?, scenario: Scenario, now: Long, title: (MangaChapter) -> String?): Manga {
		val ownNumber = OtherTranslations.highestNumber(manga, branch)
		val chapter = MangaChapter(
			id = CHAPTER_ID,
			title = null,
			number = when {
				ownNumber <= 0f -> 0f
				scenario == Scenario.SAME_TRANSLATION -> ownNumber.toInt() + 1f
				scenario == Scenario.OTHER_TRANSLATION -> highestNumber(manga, branch).toInt() + 1f
				else -> ownNumber
			},
			volume = 0,
			url = "",
			scanlator = null,
			uploadDate = now,
			branch = if (scenario == Scenario.SAME_TRANSLATION) branch else TRANSLATION,
			source = manga.source,
		)
		return manga.copy(chapters = manga.chapters.orEmpty() + chapter.copy(title = title(chapter)))
	}

	private fun highestNumber(manga: Manga, branch: String?): Float {
		val ownNumber = OtherTranslations.highestNumber(manga, branch)
		return if (ownNumber > 0f) {
			OtherTranslations.findAfter(manga, branch, ownNumber).lastOrNull()?.number ?: ownNumber
		} else {
			0f
		}
	}
}
