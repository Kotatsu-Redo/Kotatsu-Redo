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
}
