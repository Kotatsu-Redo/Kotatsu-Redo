package org.koitharu.kotatsu.search.domain

import android.app.SearchManager
import android.content.Context
import android.provider.SearchRecentSuggestions
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaState
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTag
import org.koitharu.kotatsu.core.db.entity.toMangaTagsList
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import org.koitharu.kotatsu.core.model.ContentTypeQueryMatcher
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.LibraryFilterFlag
import org.koitharu.kotatsu.core.model.LibraryQueryMatcher
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.data.toFavouriteCategory
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource as mangaSourceOf
import org.koitharu.kotatsu.search.ui.MangaSuggestionsProvider
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionScope
import java.util.EnumSet
import java.util.Locale
import javax.inject.Inject

@Reusable
/** How many of a screen's sources to consider when suggesting names to filter by. */
private const val SOURCE_SCAN_LIMIT = 64

class MangaSearchRepository @Inject constructor(
	private val db: MangaDatabase,
	private val sourcesRepository: MangaSourcesRepository,
	@ApplicationContext private val context: Context,
	private val recentSuggestions: SearchRecentSuggestions,
	private val settings: AppSettings,
) {

	/**
	 * Source and list names on the current screen that match what is being typed, offered so the user
	 * can filter by "MangaDex" or by one of their own lists without knowing the exact spelling.
	 */
	/**
	 * Sources present on the current screen whose name matches what is being typed, so the user can
	 * filter by source without knowing its exact spelling.
	 */
	suspend fun getScopedSources(
		query: String,
		scope: SearchSuggestionScope,
		limit: Int,
	): List<MangaSource> {
		if (scope == SearchSuggestionScope.ALL) {
			return emptyList()
		}
		val token = LibraryQueryMatcher.extractActiveToken(query, context)?.rawToken ?: query.trim()
		val names = when (scope) {
			SearchSuggestionScope.HISTORY -> db.getHistoryDao().findPopularSources(SOURCE_SCAN_LIMIT)
			SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().findPopularSources(SOURCE_SCAN_LIMIT)
			SearchSuggestionScope.ALL -> emptyList()
		}
		return names.asSequence()
			.map { mangaSourceOf(it) }
			.filter { token.isEmpty() || it.getTitle(context).contains(token, ignoreCase = true) }
			.take(limit)
			.toList()
	}

	/**
	 * `true` when the typed text is the word for favourites itself, rather than the name of one list.
	 * Matched against the localised string so it works in whatever language the app is running in.
	 */
	fun matchesFavouritesKeyword(query: String): Boolean {
		if (query.length < 3) {
			return false
		}
		return context.getString(R.string.favourites).contains(query, ignoreCase = true)
	}

	suspend fun getAllCategories(): List<FavouriteCategory> = db.getFavouriteCategoriesDao()
		.findAll()
		.map { it.toFavouriteCategory() }

	/**
	 * Favourite lists whose name matches what is being typed. Offered on History too, so "show me what
	 * I read out of this list" works from either screen.
	 */
	suspend fun getScopedCategories(
		query: String,
		scope: SearchSuggestionScope,
		limit: Int,
	): List<FavouriteCategory> {
		if (scope == SearchSuggestionScope.ALL) {
			return emptyList()
		}
		val token = LibraryQueryMatcher.extractActiveToken(query, context)?.rawToken ?: query.trim()
		return db.getFavouriteCategoriesDao().findAll()
			.asSequence()
			.map { it.toFavouriteCategory() }
			.filter { token.isEmpty() || it.title.contains(token, ignoreCase = true) }
			.take(limit)
			.toList()
	}

	/**
	 * Matching status, library flag, content type, language, and genre labels present on [scope]
	 * so typing "ongoing", "book", "downloaded", "unread", "french", "today", "action", or
	 * combining terms like "ongoing ac" / "book -nsfw" offers direct one-tap filter suggestions
	 * without extra chip bars.
	 */
	suspend fun getScopedFilterHints(
		query: String,
		scope: SearchSuggestionScope,
		limit: Int,
	): List<String> {
		if (scope == SearchSuggestionScope.ALL) {
			return emptyList()
		}
		val active = LibraryQueryMatcher.extractActiveToken(query, context) ?: return emptyList()
		val token = active.rawToken
		val seen = HashSet<String>()
		val result = ArrayList<String>(limit)
		fun addUnique(label: String) {
			if (result.size >= limit) return
			val clean = label.trim()
			if (clean.isNotEmpty() && seen.add(clean.lowercase(Locale.ROOT))) {
				result.add(active.compose(clean))
			}
		}

		// 1. Present statuses (Ongoing, Finished, Paused, Dropped, Upcoming)
		val matchedStates = LibraryQueryMatcher.matchStates(token, context)
		val presentStates = when (scope) {
			SearchSuggestionScope.HISTORY -> db.getHistoryDao().findAllStates()
			SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().findAllStates()
			SearchSuggestionScope.ALL -> emptyList()
		}.mapNotNullTo(EnumSet.noneOf(MangaState::class.java)) { MangaState(it) }
		for (state in presentStates) {
			val localized = context.getString(state.titleResId)
			if (state in matchedStates || (token.length >= 2 && localized.contains(token, ignoreCase = true))) {
				addUnique(localized)
			}
		}

		// 2. Reading progress, storage/bookmark/highlight/pinned/fav, content rating, and recency flags
		val matchedFlags = LibraryQueryMatcher.matchFlags(token, context, settings.isNsfwContentDisabled)
		for (flag in LibraryFilterFlag.entries) {
			if (settings.isNsfwContentDisabled && flag == LibraryFilterFlag.NSFW) continue
			if (scope == SearchSuggestionScope.FAVOURITES &&
				(flag == LibraryFilterFlag.FAVOURITE || flag == LibraryFilterFlag.NOT_FAVOURITE)
			) {
				continue
			}
			val label = LibraryQueryMatcher.flagLabel(flag, context) ?: continue
			if (flag in matchedFlags || (token.length >= 2 && label.contains(token, ignoreCase = true))) {
				addUnique(label)
			}
		}

		// 3. Present content types & source languages
		val sourceNames = when (scope) {
			SearchSuggestionScope.HISTORY -> db.getHistoryDao().findAllSources()
			SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().findAllSources()
			SearchSuggestionScope.ALL -> emptyList()
		}
		val presentTypes = EnumSet.noneOf(ContentType::class.java)
		val presentLocales = LinkedHashSet<String>()
		for (name in sourceNames) {
			val parser = mangaSourceOf(name).unwrap() as? ParserMangaSource ?: continue
			presentTypes.add(parser.contentType)
			if (parser.locale.isNotEmpty()) {
				presentLocales.add(parser.locale.lowercase(Locale.ROOT))
			}
		}
		BOOK_CONTENT_TYPE?.let { bookType ->
			val hasLocalBooks = when (scope) {
				SearchSuggestionScope.HISTORY -> db.getHistoryDao().hasLocalBooks()
				SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().hasLocalBooks()
				SearchSuggestionScope.ALL -> false
			}
			if (hasLocalBooks) {
				presentTypes.add(bookType)
			}
		}
		val matchedTypes = LibraryQueryMatcher.matchContentTypes(token, context, settings.isNsfwContentDisabled)
		for (type in ContentTypeQueryMatcher.sortForDisplay(presentTypes)) {
			val localized = context.getString(type.titleResId)
			if (type in matchedTypes || (token.length >= 2 && localized.contains(token, ignoreCase = true))) {
				addUnique(localized)
			}
		}

		val matchedLocales = LibraryQueryMatcher.matchLocales(token, presentLocales)
		val deviceLocale = Locale.getDefault()
		for (code in matchedLocales) {
			val display = Locale.forLanguageTag(code).getDisplayLanguage(deviceLocale)
				.replaceFirstChar { if (it.isLowerCase()) it.titlecase(deviceLocale) else it.toString() }
			addUnique(display)
		}

		// 4. Matching genres / tags present on this screen
		if (result.size < limit) {
			val pattern = "%$token%"
			val remaining = limit - result.size
			val tags = when (scope) {
				SearchSuggestionScope.HISTORY -> db.getHistoryDao().findMatchingTagTitles(pattern, remaining)
				SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().findMatchingTagTitles(pattern, remaining)
				SearchSuggestionScope.ALL -> emptyList()
			}
			tags.forEach(::addUnique)
		}
		return result
	}

	/**
	 * Authors present on [scope] whose cleaned individual name matches the active query token.
	 * Splitting and normalizing raw author strings prevents messy scraped values (leading spaces,
	 * tabs, concatenated multi-author blobs) from producing broken suggestion rows.
	 */
	suspend fun getScopedAuthors(
		query: String,
		scope: SearchSuggestionScope,
		limit: Int,
	): List<String> {
		if (scope == SearchSuggestionScope.ALL) {
			return emptyList()
		}
		val active = LibraryQueryMatcher.extractActiveToken(query, context) ?: return emptyList()
		val token = active.rawToken
		val pattern = "%$token%"
		val rawAuthors = when (scope) {
			SearchSuggestionScope.HISTORY -> db.getHistoryDao().findMatchingAuthors(pattern, limit * 4)
			SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().findMatchingAuthors(pattern, limit * 4)
			SearchSuggestionScope.ALL -> emptyList()
		}
		val seen = HashSet<String>()
		val result = ArrayList<String>(limit)
		for (raw in rawAuthors) {
			for (author in LibraryQueryMatcher.cleanAuthors(raw)) {
				if (author.contains(token, ignoreCase = true) && seen.add(author.lowercase(Locale.ROOT))) {
					result.add(active.compose(author))
					if (result.size >= limit) {
						return result
					}
				}
			}
		}
		return result
	}

	/**
	 * Manga suggestions restricted to one screen's contents, matching title, author, genre/tag,
	 * status, content type, source or list name.
	 * [SearchSuggestionScope.ALL] falls through to the library-wide lookup.
	 */
	suspend fun getMangaSuggestion(
		query: String,
		limit: Int,
		source: MangaSource?,
		scope: SearchSuggestionScope,
	): List<Manga> {
		if (scope == SearchSuggestionScope.ALL || query.isEmpty()) {
			return getMangaSuggestion(query, limit, source)
		}
		val entities = when (scope) {
			SearchSuggestionScope.HISTORY -> db.getHistoryDao().filter(query, limit, context)
			SearchSuggestionScope.FAVOURITES -> db.getFavouritesDao().filter(query, limit, context)
			SearchSuggestionScope.ALL -> return getMangaSuggestion(query, limit, source)
		}
		return entities.asSequence()
			.filterNot { settings.isNsfwContentDisabled && it.manga.isNsfw }
			.map { it.toManga() }
			.sortedBy { it.title.levenshteinDistance(query) }
			.toList()
	}

	suspend fun getMangaSuggestion(query: String, limit: Int, source: MangaSource?): List<Manga> = when {
		query.isEmpty() -> db.getSuggestionDao().getTopManga(limit)
		source != null -> db.getMangaDao().searchByTitle("%$query%", source.name, limit)
		else -> db.getMangaDao().searchByTitle("%$query%", limit)
	}.let {
		if (settings.isNsfwContentDisabled) it.filterNot { x -> x.manga.isNsfw } else it
	}.map {
		it.toManga()
	}.sortedBy { x ->
		x.title.levenshteinDistance(query)
	}

	suspend fun getQuerySuggestion(
		query: String,
		limit: Int,
	): List<String> = withContext(Dispatchers.IO) {
		context.contentResolver.query(
			MangaSuggestionsProvider.QUERY_URI,
			arrayOf(SearchManager.SUGGEST_COLUMN_QUERY),
			"${SearchManager.SUGGEST_COLUMN_QUERY} LIKE ?",
			arrayOf("%$query%"),
			"date DESC",
		)?.use { cursor ->
			val count = minOf(cursor.count, limit)
			if (count == 0) {
				return@withContext emptyList()
			}
			val result = ArrayList<String>(count)
			if (cursor.moveToFirst()) {
				val index = cursor.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_QUERY)
				do {
					result += cursor.getString(index)
				} while (currentCoroutineContext().isActive && cursor.moveToNext())
			}
			result
		}.orEmpty()
	}

	suspend fun getQueryHintSuggestion(
		query: String,
		limit: Int,
	): List<String> {
		if (query.isEmpty()) {
			return emptyList()
		}
		val titles = db.getSuggestionDao().getTitles("$query%")
		if (titles.isEmpty()) {
			return emptyList()
		}
		return titles.shuffled().take(limit)
	}

	suspend fun getAuthorsSuggestion(
		query: String,
		limit: Int,
	): List<String> {
		if (query.isEmpty()) {
			return emptyList()
		}
		return db.getMangaDao().findAuthors("$query%", limit)
	}

	suspend fun getTagsSuggestion(query: String, limit: Int, source: MangaSource?): List<MangaTag> {
		return when {
			query.isNotEmpty() && source != null -> db.getTagsDao()
				.findTags(source.name, "%$query%", limit)

			query.isNotEmpty() -> db.getTagsDao().findTags("%$query%", limit)
			source != null -> db.getTagsDao().findPopularTags(source.name, limit)
			else -> db.getTagsDao().findPopularTags(limit)
		}.toMangaTagsList()
	}

	suspend fun getTagsSuggestion(tags: Set<MangaTag>): List<MangaTag> {
		val ids = tags.mapToSet { it.toEntity().id }
		return if (ids.size == 1) {
			db.getTagsDao().findRelatedTags(ids.first())
		} else {
			db.getTagsDao().findRelatedTags(ids)
		}.mapNotNull { x ->
			if (x.id in ids) null else x.toMangaTag()
		}
	}

	suspend fun getRareTags(source: MangaSource, limit: Int): List<MangaTag> {
		return db.getTagsDao().findRareTags(source.name, limit).toMangaTagsList()
	}

	suspend fun getTopTags(source: MangaSource, limit: Int): List<MangaTag> {
		return db.getTagsDao().findPopularTags(source.name, limit).toMangaTagsList()
	}

	suspend fun getSourcesSuggestion(limit: Int): List<MangaSource> = sourcesRepository.getTopSources(limit)

	fun getSourcesSuggestion(query: String, limit: Int): List<ParserMangaSource> {
		if (query.length < 3) {
			return emptyList()
		}
		val skipNsfw = settings.isNsfwContentDisabled
		val matchedTypes = ContentTypeQueryMatcher.match(query, context, skipNsfw)
		val sources = sourcesRepository.allMangaSources
			.filter { x ->
				(x.contentType != ContentType.HENTAI || !skipNsfw) &&
					(x.title.contains(query, ignoreCase = true) || x.contentType in matchedTypes)
			}
		return if (limit == 0) {
			sources
		} else {
			sources.take(limit)
		}
	}

	fun matchesContentTypeQuery(query: String): Boolean =
		ContentTypeQueryMatcher.match(query, context, settings.isNsfwContentDisabled).isNotEmpty()

	fun saveSearchQuery(query: String) {
		recentSuggestions.saveRecentQuery(query, null)
	}

	suspend fun clearSearchHistory(): Unit = withContext(Dispatchers.IO) {
		recentSuggestions.clearHistory()
	}

	suspend fun deleteSearchQuery(query: String) = withContext(Dispatchers.IO) {
		context.contentResolver.delete(
			MangaSuggestionsProvider.URI,
			"display1 = ?",
			arrayOf(query),
		)
	}

	suspend fun getSearchHistoryCount(): Int = withContext(Dispatchers.IO) {
		context.contentResolver.query(
			MangaSuggestionsProvider.QUERY_URI,
			arrayOf(SearchManager.SUGGEST_COLUMN_QUERY),
			null,
			arrayOfNulls(1),
			null,
		)?.use { cursor -> cursor.count } ?: 0
	}

    suspend fun getAuthors(source: MangaSource, limit: Int): List<String> {
        return db.getMangaDao().findAuthorsBySource(source.name, limit)
    }
}
