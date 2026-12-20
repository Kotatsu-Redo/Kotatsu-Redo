package org.koitharu.kotatsu.search.ui.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.search.domain.SearchContentFilter

class SearchViewModelLogicTest {

	private fun fakeSource(name: String, type: ContentType): ParserMangaSource =
		object : ParserMangaSource(name, name, "", type, false) {}

	@Test
	fun runStateStaysLoadingUntilFirstSearchCompletesAndNeverDeadlocksOnFastFinish() {
		val initial = SearchRunState()
		assertTrue("Initial state should show loading before first search begins", initial.isLoading)

		val running = initial.beginSearch()
		assertTrue(running.isLoading)

		val done = running.finishSearch()
		assertFalse("Completing the sole search must stop loading immediately", done.isLoading)
	}

	@Test
	fun runStateStaysLoadingAcrossOverlappingRetry() {
		val first = SearchRunState().beginSearch()
		val overlapping = first.beginSearch()
		assertTrue(overlapping.isLoading)

		val afterFirstCancelled = overlapping.finishSearch()
		assertTrue("Cancelling previous job while retry is active must stay loading", afterFirstCancelled.isLoading)

		val afterRetryDone = afterFirstCancelled.finishSearch()
		assertFalse(afterRetryDone.isLoading)
	}

	@Test
	fun resolveSearchSourcesFallsBackToDisabledSourcesWhenContentFilterHasNoEnabledMatches() {
		val bookType = BOOK_CONTENT_TYPE ?: ContentType.NOVEL
		val filter = if (BOOK_CONTENT_TYPE != null) SearchContentFilter.BOOK else SearchContentFilter.NOVEL
		val disabledBook = fakeSource("LIBGEN", bookType)

		val selection = resolveSearchSources(
			filter = filter,
			pinnedOnly = false,
			enabledSources = emptyList(),
			fallbackSources = { listOf(disabledBook) },
		)

		assertTrue(selection.usedDisabledFallback)
		assertEquals(listOf(disabledBook), selection.sources)
	}

	@Test
	fun resolveSearchSourcesDoesNotFallbackForAllFilterOrPinnedOnlyOrWhenEnabledExist() {
		val novel = fakeSource("NOVELPING", ContentType.NOVEL)
		var fallbackCalled = false

		val allSelection = resolveSearchSources(
			filter = SearchContentFilter.ALL,
			pinnedOnly = false,
			enabledSources = emptyList(),
			fallbackSources = {
				fallbackCalled = true
				listOf(novel)
			},
		)
		assertFalse(allSelection.usedDisabledFallback)
		assertTrue(allSelection.sources.isEmpty())
		assertFalse(fallbackCalled)

		val pinnedSelection = resolveSearchSources(
			filter = SearchContentFilter.NOVEL,
			pinnedOnly = true,
			enabledSources = emptyList(),
			fallbackSources = {
				fallbackCalled = true
				listOf(novel)
			},
		)
		assertFalse(pinnedSelection.usedDisabledFallback)
		assertTrue(pinnedSelection.sources.isEmpty())
		assertFalse(fallbackCalled)

		val enabledSelection = resolveSearchSources(
			filter = SearchContentFilter.NOVEL,
			pinnedOnly = false,
			enabledSources = listOf(novel),
			fallbackSources = {
				fallbackCalled = true
				emptyList()
			},
		)
		assertFalse(enabledSelection.usedDisabledFallback)
		assertEquals(listOf(novel), enabledSelection.sources)
		assertFalse(fallbackCalled)
	}

	@Test
	fun sortedByDisplayRanksOrdersUnrankedFirstThenBatchHotCompositeStably() {
		val items = listOf(
			"batch1_hot",
			"batch0_cold_low",
			"unranked_a",
			"batch0_hot_low",
			"batch0_cold_high",
			"unranked_b",
			"batch0_hot_high",
			"batch0_hot_high_tie",
		)
		val ranks = mapOf(
			"batch1_hot" to DisplayRank(batch = 1, isHot = true, composite = 1.0),
			"batch0_cold_low" to DisplayRank(batch = 0, isHot = false, composite = 0.2),
			"batch0_hot_low" to DisplayRank(batch = 0, isHot = true, composite = 0.3),
			"batch0_cold_high" to DisplayRank(batch = 0, isHot = false, composite = 0.9),
			"batch0_hot_high" to DisplayRank(batch = 0, isHot = true, composite = 0.8),
			"batch0_hot_high_tie" to DisplayRank(batch = 0, isHot = true, composite = 0.8),
		)

		val sorted = items.sortedByDisplayRanks(sourceNameOf = { it }, ranksSnapshot = ranks)

		assertEquals(
			listOf(
				"unranked_a",
				"unranked_b",
				"batch0_hot_high",
				"batch0_hot_high_tie",
				"batch0_hot_low",
				"batch0_cold_high",
				"batch0_cold_low",
				"batch1_hot",
			),
			sorted,
		)
	}

	@Test
	fun sortedByDisplayRanksHandlesNonFiniteCompositesWithoutTimSortViolation() {
		val items = (0 until 80).map { "s$it" }
		val ranks = items.associateWithIndexed { index, _ ->
			val composite = when (index % 5) {
				0 -> Double.NaN
				1 -> Double.POSITIVE_INFINITY
				2 -> Double.NEGATIVE_INFINITY
				3 -> 0.5
				else -> 0.1
			}
			DisplayRank(batch = index % 2, isHot = index % 3 == 0, composite = composite)
		}

		val sorted = items.sortedByDisplayRanks(sourceNameOf = { it }, ranksSnapshot = ranks)

		assertEquals(items.size, sorted.size)
		assertEquals(items.toSet(), sorted.toSet())
	}

	private inline fun <T, V> List<T>.associateWithIndexed(transform: (Int, T) -> V): Map<T, V> {
		val map = LinkedHashMap<T, V>(size)
		forEachIndexed { index, item -> map[item] = transform(index, item) }
		return map
	}
}
