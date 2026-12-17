package org.koitharu.kotatsu.core.model

import android.content.Context
import org.koitharu.kotatsu.parsers.model.ContentType
import java.util.EnumSet
import java.util.Locale

/**
 * Matches user search text against [ContentType] names and common synonyms (e.g. "novel",
 * "light novel", "webnovel", "book", "ebook", "webtoon", "comics") and provides consistent
 * display ordering so books and novels are never buried off-screen behind comic types.
 */
object ContentTypeQueryMatcher {

	private const val MIN_QUERY_LENGTH = 3

	/** Primary order so Manga, Novels, Books, and Comics are immediately visible in pickers. */
	private val PRIORITY_ORDER: List<ContentType> = buildList {
		add(ContentType.MANGA)
		add(ContentType.NOVEL)
		BOOK_CONTENT_TYPE?.let(::add)
		add(ContentType.MANHWA)
		add(ContentType.MANHUA)
		add(ContentType.COMICS)
	}

	private val SYNONYMS: Map<ContentType, List<String>> = buildMap {
		put(ContentType.MANGA, listOf("manga", "mangas"))
		put(ContentType.MANHWA, listOf("manhwa", "manhwas", "webtoon", "webtoons"))
		put(ContentType.MANHUA, listOf("manhua", "manhuas"))
		put(ContentType.COMICS, listOf("comic", "comics"))
		put(
			ContentType.NOVEL,
			listOf(
				"novel",
				"novels",
				"light novel",
				"light novels",
				"lightnovel",
				"lightnovels",
				"web novel",
				"web novels",
				"webnovel",
				"webnovels",
				"book",
				"books",
				"ebook",
				"ebooks",
				"e-book",
				"e-books",
			),
		)
		BOOK_CONTENT_TYPE?.let { book ->
			put(
				book,
				listOf(
					"book",
					"books",
					"ebook",
					"ebooks",
					"e-book",
					"e-books",
					"epub",
					"literature",
					"novel",
					"novels",
				),
			)
		}
		put(ContentType.ONE_SHOT, listOf("one shot", "one-shot", "oneshot", "oneshots"))
		put(ContentType.DOUJINSHI, listOf("doujin", "doujinshi"))
		put(ContentType.HENTAI, listOf("hentai"))
		put(ContentType.IMAGE_SET, listOf("image set", "imageset"))
		put(ContentType.ARTIST_CG, listOf("artist cg", "artistcg"))
		put(ContentType.GAME_CG, listOf("game cg", "gamecg"))
	}

	/**
	 * Returns all [ContentType]s that match [query] by either localized title or English synonyms.
	 * Uses prefix/exact matching on known terms so ordinary series titles like "bookworm" or
	 * "one piece" do not falsely match a content type.
	 */
	fun match(
		query: String,
		context: Context? = null,
		skipNsfw: Boolean = false,
	): Set<ContentType> {
		val normalized = query.trim().lowercase(Locale.ROOT)
		if (normalized.length < MIN_QUERY_LENGTH) {
			return emptySet()
		}
		val localizedNames = if (context != null) {
			ContentType.entries.associateWith { context.getString(it.titleResId).lowercase(Locale.ROOT) }
		} else {
			emptyMap()
		}
		return matchNormalized(normalized, localizedNames, skipNsfw)
	}

	/** Pure-Kotlin entrypoint for unit tests without an Android [Context]. */
	internal fun matchNormalized(
		normalizedQuery: String,
		localizedNames: Map<ContentType, String> = emptyMap(),
		skipNsfw: Boolean = false,
	): Set<ContentType> {
		if (normalizedQuery.length < MIN_QUERY_LENGTH) {
			return emptySet()
		}
		val result = EnumSet.noneOf(ContentType::class.java)
		for (type in ContentType.entries) {
			if (skipNsfw && type == ContentType.HENTAI) continue
			val localized = localizedNames[type]
			val matchesLocalized = localized != null && matchesKeyword(normalizedQuery, localized)
			val matchesSynonym = SYNONYMS[type]?.any { matchesKeyword(normalizedQuery, it) } == true
			if (matchesLocalized || matchesSynonym) {
				result.add(type)
			}
		}
		return result
	}

	private fun matchesKeyword(query: String, keyword: String): Boolean {
		if (keyword.isEmpty()) return false
		return keyword == query || keyword.startsWith(query)
	}

	/**
	 * Orders [availableTypes] so primary reading formats (including [ContentType.NOVEL] and
	 * [BOOK_CONTENT_TYPE]) appear first rather than being pushed off-screen by parser counts.
	 * Remaining types keep their relative order in [availableTypes].
	 */
	fun sortForDisplay(availableTypes: Collection<ContentType>): List<ContentType> {
		val availableSet = availableTypes.toSet()
		return buildList(availableSet.size) {
			for (type in PRIORITY_ORDER) {
				if (type in availableSet) {
					add(type)
				}
			}
			for (type in availableTypes) {
				if (type !in this) {
					add(type)
				}
			}
		}
	}
}
