package org.koitharu.kotatsu.explore.domain

import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.asArrayList
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.almostEquals
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.suggestions.domain.TagsBlacklist
import javax.inject.Inject

class ExploreRepository @Inject constructor(
	private val settings: AppSettings,
	private val sourcesRepository: MangaSourcesRepository,
	private val historyRepository: HistoryRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
) {

	suspend fun findRandomManga(tagsLimit: Int): Manga {
		val tagsBlacklist = TagsBlacklist(settings.suggestionsTagsBlacklist, 0.4f)
		val tags = historyRepository.getPopularTags(tagsLimit).mapNotNull {
			if (it in tagsBlacklist) null else it.title
		}
		val sources = sourcesRepository.getEnabledSources()
		check(sources.isNotEmpty()) { "No sources available" }
		for (i in 0..4) {
			val list = getList(sources.random(), tags, tagsBlacklist)
			val manga = list.randomOrNull() ?: continue
			val details = runCatchingCancellable {
				mangaRepositoryFactory.create(manga.source).getDetails(manga)
			}.getOrNull() ?: continue
			if ((settings.isSuggestionsExcludeNsfw && details.isNsfw()) || details in tagsBlacklist) {
				continue
			}
			return details
		}
		throw NoSuchElementException()
	}

	suspend fun findRandomManga(source: MangaSource, tagsLimit: Int): Manga {
		val tagsBlacklist = TagsBlacklist(settings.suggestionsTagsBlacklist, 0.4f)
		val skipNsfw = settings.isSuggestionsExcludeNsfw && !source.isNsfw()
		val tags = historyRepository.getPopularTags(tagsLimit).mapNotNull {
			if (it in tagsBlacklist) null else it.title
		}
		for (i in 0..4) {
			val list = getList(source, tags, tagsBlacklist)
			val manga = list.randomOrNull() ?: continue
			val details = runCatchingCancellable {
				mangaRepositoryFactory.create(manga.source).getDetails(manga)
			}.getOrNull() ?: continue
			if ((skipNsfw && details.isNsfw()) || details in tagsBlacklist) {
				continue
			}
			return details
		}
		throw NoSuchElementException()
	}

	/**
	 * Picks a random manga from [source] matching the user's active [filter].
	 * Samples across shuffled sort orders (and [fallbackCandidates] already loaded on screen)
	 * so repeated taps vary while always honoring the selected filters.
	 */
	suspend fun findRandomManga(
		source: MangaSource,
		filter: MangaListFilter,
		fallbackCandidates: List<Manga> = emptyList(),
	): Manga {
		val repository = mangaRepositoryFactory.create(source)
		return findRandomMangaFromRepository(repository, filter, fallbackCandidates)
	}

	internal companion object {

		private const val MAX_FILTERED_RANDOM_ORDERS = 5
		private const val MAX_DETAILS_ATTEMPTS_PER_LIST = 3

		internal suspend fun findRandomMangaFromRepository(
			repository: MangaRepository,
			filter: MangaListFilter,
			fallbackCandidates: List<Manga> = emptyList(),
		): Manga {
			val orders = repository.sortOrders.ifEmpty { setOf(repository.defaultSortOrder) }
				.shuffled()
				.take(MAX_FILTERED_RANDOM_ORDERS)
			val triedIds = HashSet<Long>()
			for (order in orders) {
				val fetched = runCatchingCancellable {
					repository.getList(
						offset = 0,
						order = order,
						filter = filter,
					)
				}.onFailure {
					it.printStackTraceDebug()
				}.getOrDefault(emptyList())
				val candidates = if (orders.size == 1 && fallbackCandidates.size > fetched.size) {
					(fetched + fallbackCandidates).distinctBy { it.id }
				} else {
					fetched
				}
				pickFirstWithDetails(repository, candidates, triedIds)?.let { return it }
			}
			if (fallbackCandidates.isNotEmpty()) {
				pickFirstWithDetails(repository, fallbackCandidates, triedIds)?.let { return it }
			}
			throw NoSuchElementException()
		}

		private suspend fun pickFirstWithDetails(
			repository: MangaRepository,
			candidates: List<Manga>,
			triedIds: MutableSet<Long>,
		): Manga? {
			if (candidates.isEmpty()) return null
			var failedDetails = 0
			for (manga in candidates.shuffled()) {
				if (!triedIds.add(manga.id)) continue
				val details = runCatchingCancellable {
					repository.getDetails(manga)
				}.getOrNull()
				if (details != null) {
					return details
				}
				failedDetails++
				if (failedDetails >= MAX_DETAILS_ATTEMPTS_PER_LIST) {
					break
				}
			}
			return null
		}
	}

	private suspend fun getList(
		source: MangaSource,
		tags: List<String>,
		blacklist: TagsBlacklist,
	): List<Manga> = runCatchingCancellable {
		val repository = mangaRepositoryFactory.create(source)
		val order = repository.sortOrders.random()
		val availableTags = repository.getFilterOptions().availableTags
		val tag = tags.firstNotNullOfOrNull { title ->
			availableTags.find { x -> x.title.almostEquals(title, 0.4f) }
		}
		val list = repository.getList(
			offset = 0,
			order = order,
			filter = MangaListFilter(tags = setOfNotNull(tag)),
		).asArrayList()
		if (settings.isSuggestionsExcludeNsfw) {
			list.removeAll { it.isNsfw() }
		}
		if (blacklist.isNotEmpty()) {
			list.removeAll { manga -> manga in blacklist }
		}
		list.shuffle()
		list
	}.onFailure {
		it.printStackTraceDebug()
	}.getOrDefault(emptyList())
}
