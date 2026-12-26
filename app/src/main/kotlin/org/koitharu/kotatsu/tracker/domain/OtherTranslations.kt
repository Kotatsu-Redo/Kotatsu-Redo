package org.koitharu.kotatsu.tracker.domain

import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.util.Locale

/** Matches chapters between translations (branches) of a manga. Ids and positions differ, so it goes by number. */
object OtherTranslations {

	/** 0 if the chapters of [branch] have no usable numbers */
	fun highestNumber(manga: Manga, branch: String?): Float {
		val chapters = manga.getChapters(branch)
		return if (hasUsableNumbers(chapters)) chapters.maxOf { it.number } else 0f
	}

	/** Chapters after [afterNumber] in other translations, one per number. Prefers the translation with most chapters. */
	fun findAfter(manga: Manga, branch: String?, afterNumber: Float): List<MangaChapter> {
		val language = languageOf(branch)
		return manga.chapters.orEmpty()
			.groupBy { it.branch }
			.filter { (name, chapters) ->
				name != branch && isReadable(name, language) && hasUsableNumbers(chapters)
			}.values
			.sortedByDescending { it.size }
			.flatten()
			.filter { it.number > afterNumber }
			.distinctBy { it.number }
			.sortedBy { it.number }
	}

	private fun isReadable(branch: String?, language: String?): Boolean {
		val other = languageOf(branch)
		return language == null || other == null || other == language
	}

	/** False if most chapters have no number, or if numbering restarts in each volume */
	internal fun hasUsableNumbers(chapters: List<MangaChapter>): Boolean {
		val numbered = chapters.filter { it.number > 0f }
		if (numbered.isEmpty() || numbered.size * 2 < chapters.size) {
			return false
		}
		if (numbered.distinctBy { it.number }.size * 10 < numbered.size * 9) {
			return false
		}
		return numbered.zipWithNext().none { (a, b) ->
			a.volume > 0 && b.volume > a.volume && b.number * 2 < a.number
		}
	}

	/**
	 * Handles names like "English", "Español (1)" and "Japanese Chapters". Other names are treated as group names,
	 * even if they contain a language.
	 */
	internal fun languageOf(branch: String?): String? {
		val name = branch?.substringBefore('(')
			?.trim()
			?.removeSuffix(" Chapters")
			?.removeSuffix(" Volumes")
			?.lowercase(Locale.ROOT)
		return if (name.isNullOrEmpty()) null else languages[name]
	}

	private val languages: Map<String, String> by lazy {
		val result = HashMap<String, String>()
		for (code in Locale.getISOLanguages()) {
			val locale = Locale.forLanguageTag(code)
			sequenceOf(
				code,
				locale.getDisplayLanguage(Locale.ENGLISH),
				locale.getDisplayLanguage(locale),
				locale.displayLanguage,
			).forEach { name -> result.putIfAbsent(name.lowercase(Locale.ROOT), code) }
		}
		result
	}
}
