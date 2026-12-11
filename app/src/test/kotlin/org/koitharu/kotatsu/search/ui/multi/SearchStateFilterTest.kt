package org.koitharu.kotatsu.search.ui.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaState

class SearchStateFilterTest {

	private fun item(id: Long, state: MangaState?): MangaGridModel = MangaGridModel(
		manga = Manga(
			id = id,
			title = "Title $id",
			altTitles = emptySet(),
			url = "/$id",
			publicUrl = "https://example.com/$id",
			rating = -1f,
			contentRating = null,
			coverUrl = null,
			tags = emptySet(),
			state = state,
			authors = emptySet(),
			source = UnknownMangaSource,
		),
		override = null,
		counter = 0,
		progress = null,
		isFavorite = false,
		isSaved = false,
	)

	@Test
	fun emptyStateFilterReturnsAllRowsUnchanged() {
		val rows = listOf(
			SearchResultsListModel(
				titleResId = 0,
				source = UnknownMangaSource,
				listFilter = null,
				sortOrder = null,
				list = listOf(item(1, MangaState.ONGOING), item(2, MangaState.FINISHED), item(3, null)),
				error = null,
			),
		)
		val out = SearchViewModel.filterResultsByStates(rows, emptySet())
		assertEquals(1, out.size)
		assertEquals(3, out[0].list.size)
	}

	@Test
	fun clientSideStateFilterMatchesSelectedStatesAndDropsEmptyRows() {
		val matchingRow = SearchResultsListModel(
			titleResId = 0,
			source = UnknownMangaSource,
			listFilter = MangaListFilter(query = "test"),
			sortOrder = null,
			list = listOf(
				item(1, MangaState.ONGOING),
				item(2, MangaState.FINISHED),
				item(3, MangaState.PAUSED),
				item(4, null),
			),
			error = null,
		)
		val nonMatchingRow = SearchResultsListModel(
			titleResId = 1,
			source = UnknownMangaSource,
			listFilter = MangaListFilter(query = "test"),
			sortOrder = null,
			list = listOf(item(5, MangaState.ABANDONED)),
			error = null,
		)
		val out = SearchViewModel.filterResultsByStates(
			listOf(matchingRow, nonMatchingRow),
			setOf(MangaState.FINISHED, MangaState.PAUSED),
		)
		assertEquals(1, out.size)
		assertEquals(listOf(2L, 3L), out[0].list.map { it.id })
	}

	@Test
	fun serverFilteredRowKeepsUnknownStateCardsWhileStillRejectingMismatchedStates() {
		val selected = setOf(MangaState.PAUSED)
		val serverRow = SearchResultsListModel(
			titleResId = 0,
			source = UnknownMangaSource,
			listFilter = MangaListFilter(query = "test", states = selected),
			sortOrder = null,
			list = listOf(
				item(1, null), // parser didn't populate state on card, but server filtered by PAUSED
				item(2, MangaState.PAUSED),
				item(3, MangaState.ONGOING),
			),
			error = null,
		)
		val out = SearchViewModel.filterResultsByStates(listOf(serverRow), selected)
		assertEquals(1, out.size)
		assertEquals(listOf(1L, 2L), out[0].list.map { it.id })
		assertTrue(SearchViewModel.FILTERABLE_STATES.containsAll(listOf(MangaState.ONGOING, MangaState.FINISHED, MangaState.PAUSED, MangaState.ABANDONED, MangaState.UPCOMING)))
	}
}
