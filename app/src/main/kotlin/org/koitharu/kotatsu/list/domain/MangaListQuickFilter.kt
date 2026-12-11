package org.koitharu.kotatsu.list.domain

import androidx.collection.ArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.core.model.toChipModel
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.parsers.util.suspendlazy.getOrNull
import org.koitharu.kotatsu.parsers.util.suspendlazy.suspendLazy

abstract class MangaListQuickFilter(
	private val settings: AppSettings,
) : QuickFilterListener {

	private val appliedFilter = MutableStateFlow<Set<ListFilterOption>>(emptySet())
	private val availableFilterOptions = suspendLazy {
		getAvailableFilterOptions()
	}

	val appliedOptions
		get() = appliedFilter.asStateFlow()

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) {
		appliedFilter.value = ArraySet(appliedFilter.value).also {
			if (isApplied) {
				it.addNoConflicts(option)
			} else {
				it.remove(option)
			}
		}
	}

	override fun toggleFilterOption(option: ListFilterOption) {
		appliedFilter.value = ArraySet(appliedFilter.value).also {
			if (option in it) {
				it.remove(option)
			} else {
				it.addNoConflicts(option)
			}
		}
	}

	override fun clearFilter() {
		appliedFilter.value = emptySet()
	}

	fun selectedTagTitles(): Set<String> = appliedFilter.value
		.filterIsInstance<ListFilterOption.TagTitle>()
		.mapTo(LinkedHashSet()) { it.titleText }

	fun setTagTitles(titles: Set<String>) {
		appliedFilter.value = ArraySet<ListFilterOption>(appliedFilter.value.size + titles.size).also { next ->
			for (existing in appliedFilter.value) {
				if (existing !is ListFilterOption.TagTitle) {
					next.add(existing)
				}
			}
			for (title in titles) {
				next.add(ListFilterOption.TagTitle(title))
			}
		}
	}

	suspend fun filterItem(
		selectedOptions: Set<ListFilterOption>,
	): QuickFilter? {
		if (!settings.isQuickFilterEnabled) {
			return null
		}
		val rawAvailable = availableFilterOptions.getOrNull().orEmpty()
		if (rawAvailable.isEmpty()) {
			return null
		}
		val hasSelectedGenre = selectedOptions.any {
			it is ListFilterOption.TagTitle || it is ListFilterOption.Tag
		}
		val extraSelectedGenres = selectedOptions
			.filterIsInstance<ListFilterOption.TagTitle>()
			.filter { it !in rawAvailable }
		val chips = ArrayList<org.koitharu.kotatsu.core.ui.widgets.ChipsView.ChipModel>(
			rawAvailable.size + extraSelectedGenres.size,
		)
		for (option in rawAvailable) {
			val isChecked = if (option == ListFilterOption.Genres) {
				hasSelectedGenre
			} else {
				option in selectedOptions
			}
			chips.add(option.toChipModel(isChecked = isChecked))
			if (option == ListFilterOption.Genres) {
				for (extra in extraSelectedGenres) {
					chips.add(extra.toChipModel(isChecked = true))
				}
			}
		}
		if (ListFilterOption.Genres !in rawAvailable) {
			for (extra in extraSelectedGenres) {
				chips.add(extra.toChipModel(isChecked = true))
			}
		}
		return QuickFilter(chips)
	}

	protected abstract suspend fun getAvailableFilterOptions(): List<ListFilterOption>

	private fun ArraySet<ListFilterOption>.addNoConflicts(option: ListFilterOption) {
		add(option)
		if (option is ListFilterOption.Inverted) {
			remove(option.option)
		} else {
			removeIf { it is ListFilterOption.Inverted && it.option == option }
		}
	}
}
