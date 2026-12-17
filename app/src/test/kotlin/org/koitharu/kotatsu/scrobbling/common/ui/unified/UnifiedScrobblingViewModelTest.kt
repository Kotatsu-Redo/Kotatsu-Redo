package org.koitharu.kotatsu.scrobbling.common.ui.unified

import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingWithManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus

class UnifiedScrobblingViewModelTest {

	private fun row(
		service: ScrobblerService,
		mangaId: Long,
		title: String,
		status: String?,
		rating: Float,
	) = ScrobblingWithManga(
		scrobbler = service.id,
		mangaId = mangaId,
		targetId = mangaId * 10,
		status = status,
		chapter = 10,
		rating = rating,
		title = title,
		coverUrl = "https://example.com/$mangaId.jpg",
		source = "LOCAL",
	)

	private val resolver: (Int, String?) -> ScrobblingStatus? = { _, raw ->
		when (raw) {
			"reading" -> ScrobblingStatus.READING
			"completed" -> ScrobblingStatus.COMPLETED
			"planned" -> ScrobblingStatus.PLANNED
			else -> null
		}
	}

	@Test
	fun deduplicatesAcrossTrackersFiltersDisabledAndSortsAlphabetically() {
		val rows = listOf(
			row(ScrobblerService.MAL, 1L, "Vinland Saga", "reading", 0.8f),
			row(ScrobblerService.ANILIST, 1L, "Vinland Saga", "planned", 1.0f),
			row(ScrobblerService.KITSU, 2L, "berserk", "completed", 0.9f),
			row(ScrobblerService.MAL, 3L, "Akira", "planned", 0f),
			row(ScrobblerService.SHIKIMORI, 4L, "Disabled Tracker Entry", "reading", 0.7f),
		)
		val enabled = setOf(
			ScrobblerService.ANILIST.id,
			ScrobblerService.MAL.id,
			ScrobblerService.KITSU.id,
		)

		val asc = UnifiedScrobblingViewModel.buildUnifiedItems(
			rows = rows,
			enabledServiceIds = enabled,
			statusResolver = resolver,
			ascending = true,
		)
		assertEquals(listOf("Akira", "berserk", "Vinland Saga"), asc.map { it.title })

		val vinland = asc.last()
		assertEquals(listOf(ScrobblerService.ANILIST, ScrobblerService.MAL), vinland.services)
		assertEquals(ScrobblingStatus.READING, vinland.status)
		assertEquals(0.9f, vinland.rating, 0.001f)

		val desc = UnifiedScrobblingViewModel.buildUnifiedItems(
			rows = rows,
			enabledServiceIds = enabled,
			statusResolver = resolver,
			ascending = false,
		)
		assertEquals(listOf("Vinland Saga", "berserk", "Akira"), desc.map { it.title })
	}
}
