package org.koitharu.kotatsu.favourites.domain

import dagger.assisted.Assisted
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListQuickFilter
import org.koitharu.kotatsu.parsers.model.ContentType

class FavoritesListQuickFilter @AssistedInject constructor(
	@Assisted private val categoryId: Long,
	private val settings: AppSettings,
	private val repository: FavouritesRepository,
	networkState: NetworkState,
) : MangaListQuickFilter(settings) {

	init {
		setFilterOption(ListFilterOption.Downloaded, !networkState.value)
	}

	override suspend fun getAvailableFilterOptions(): List<ListFilterOption> = buildList {
		add(ListFilterOption.Downloaded)
		if (settings.isTrackerEnabled) {
			add(ListFilterOption.Macro.NEW_CHAPTERS)
		}
		add(ListFilterOption.Macro.COMPLETED)
		add(ListFilterOption.ContentType(ContentType.MANGA))
		add(ListFilterOption.ContentType(ContentType.MANHWA))
		add(ListFilterOption.ContentType(ContentType.MANHUA))
		// Only when there are some: most libraries have no novels, and the chips would just be noise
		val present = repository.findContentTypes(categoryId)
		for (type in TEXT_TYPES) {
			if (type in present) {
				add(ListFilterOption.ContentType(type))
			}
		}
		val popularTags = repository.findPopularTagTitles(categoryId, 3)
		if (popularTags.isNotEmpty()) {
			add(ListFilterOption.Genres)
			popularTags.mapTo(this) {
				ListFilterOption.TagTitle(it)
			}
		}
		repository.findPopularSources(categoryId, 3).mapTo(this) {
			ListFilterOption.Source(it)
		}
	}

	private companion object {

		val TEXT_TYPES = listOfNotNull(ContentType.NOVEL, BOOK_CONTENT_TYPE)
	}

	@AssistedFactory
	interface Factory {

		fun create(categoryId: Long): FavoritesListQuickFilter
	}
}
