package org.koitharu.kotatsu.explore.domain

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.io.IOException

class FilteredRandomMangaTest {

	private val testSource = object : MangaSource {
		override val name: String = "TEST_SOURCE"
	}

	private val actionTag = MangaTag(title = "Action", key = "action", source = testSource)

	private fun manga(id: Long, title: String) = Manga(
		id = id,
		title = title,
		altTitles = emptySet(),
		url = "/manga/$id",
		publicUrl = "https://example.org/manga/$id",
		rating = -1f,
		contentRating = null,
		coverUrl = null,
		tags = setOf(actionTag),
		state = null,
		authors = emptySet(),
		source = testSource,
	)

	private fun createRepository(
		orders: Set<SortOrder> = setOf(SortOrder.POPULARITY, SortOrder.UPDATED),
		onGetList: (SortOrder, MangaListFilter) -> List<Manga>,
		onGetDetails: (Manga) -> Manga = { it.copy(description = "details:${it.id}") },
	): MangaRepository = object : MangaRepository {
		override val source: MangaSource = testSource
		override val sortOrders: Set<SortOrder> = orders
		override var defaultSortOrder: SortOrder = orders.first()
		override val filterCapabilities: MangaListFilterCapabilities = MangaListFilterCapabilities()
		override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<Manga> =
			onGetList(order ?: defaultSortOrder, filter ?: MangaListFilter.EMPTY)
		override suspend fun getDetails(manga: Manga): Manga = onGetDetails(manga)
		override suspend fun getPages(chapter: MangaChapter): List<MangaPage> = emptyList()
		override suspend fun getPageUrl(page: MangaPage): String = ""
		override suspend fun getFilterOptions(): MangaListFilterOptions = MangaListFilterOptions()
		override suspend fun getRelated(seed: Manga): List<Manga> = emptyList()
	}

	@Test
	fun `passes active filter to source repository and returns matching manga details`() = runBlocking {
		val receivedFilters = ArrayList<MangaListFilter>()
		val actionFilter = MangaListFilter(tags = setOf(actionTag))
		val expected = listOf(manga(1L, "Action One"), manga(2L, "Action Two"))
		val repo = createRepository(
			onGetList = { _, filter ->
				receivedFilters += filter
				expected
			},
		)

		val picked = ExploreRepository.findRandomMangaFromRepository(repo, actionFilter)

		assertTrue(receivedFilters.isNotEmpty())
		assertTrue(receivedFilters.all { it == actionFilter })
		assertTrue(picked.id in setOf(1L, 2L))
		assertEquals("details:${picked.id}", picked.description)
	}

	@Test
	fun `falls back to another sort order when one order returns empty or errors`() = runBlocking {
		val actionFilter = MangaListFilter(tags = setOf(actionTag))
		val onlyMatch = manga(42L, "Only On Updated")
		val repo = createRepository(
			orders = setOf(SortOrder.POPULARITY, SortOrder.UPDATED),
			onGetList = { order, _ ->
				if (order == SortOrder.UPDATED) listOf(onlyMatch) else throw IOException("sort unsupported")
			},
		)

		val picked = ExploreRepository.findRandomMangaFromRepository(repo, actionFilter)
		assertEquals(42L, picked.id)
	}

	@Test
	fun `falls back to already loaded filtered candidates if fresh fetch fails`() = runBlocking {
		val actionFilter = MangaListFilter(tags = setOf(actionTag))
		val loaded = listOf(manga(99L, "Loaded Action Manga"))
		val repo = createRepository(
			onGetList = { _, _ -> emptyList() },
		)

		val picked = ExploreRepository.findRandomMangaFromRepository(repo, actionFilter, fallbackCandidates = loaded)
		assertEquals(99L, picked.id)
	}

	@Test
	fun `throws NoSuchElementException when filter matches nothing`() = runBlocking {
		val actionFilter = MangaListFilter(tags = setOf(actionTag))
		val repo = createRepository(onGetList = { _, _ -> emptyList() })

		try {
			ExploreRepository.findRandomMangaFromRepository(repo, actionFilter)
			fail("Expected NoSuchElementException")
		} catch (_: NoSuchElementException) {
			// expected
		}
	}
}
