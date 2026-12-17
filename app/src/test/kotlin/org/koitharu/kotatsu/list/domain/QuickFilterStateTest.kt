package org.koitharu.kotatsu.list.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.model.iconResId
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.MangaState

class QuickFilterStateTest {

	@Test
	fun `State filter option exposes MangaState label, icon, and shared groupKey`() {
		for (state in listOf(
			MangaState.ONGOING,
			MangaState.FINISHED,
			MangaState.PAUSED,
			MangaState.ABANDONED,
			MangaState.UPCOMING,
		)) {
			val option = ListFilterOption.State(state)
			assertEquals(state.titleResId, option.titleResId)
			assertEquals(state.iconResId, option.iconResId)
			assertNull(option.titleText)
			assertEquals("_state", option.groupKey)
		}
	}

	@Test
	fun `MangaQueryBuilder groups multiple State filters with OR and combines with other filters using AND`() {
		val sql = MangaQueryBuilder("favourites") { option ->
			when (option) {
				ListFilterOption.Downloaded -> "DOWNLOADED"
				is ListFilterOption.State -> "manga.state = '${option.state.name}'"
				else -> null
			}
		}
			.where("deleted_at = 0")
			.filters(
				setOf(
					ListFilterOption.Downloaded,
					ListFilterOption.State(MangaState.ONGOING),
					ListFilterOption.State(MangaState.PAUSED),
				),
			)
			.build()
			.sql

		assertTrue(sql.contains("WHERE deleted_at = 0 AND"))
		assertTrue(sql.contains("DOWNLOADED"))
		assertTrue(
			sql.contains("(manga.state = 'ONGOING' OR manga.state = 'PAUSED')") ||
				sql.contains("(manga.state = 'PAUSED' OR manga.state = 'ONGOING')"),
		)
	}

	@Test
	fun `MangaQueryBuilder groups multiple ContentType filters with OR and combines with State using AND`() {
		val sql = MangaQueryBuilder("history") { option ->
			when (option) {
				is ListFilterOption.ContentType -> "TYPE(${option.contentType.name})"
				is ListFilterOption.State -> "STATE(${option.state.name})"
				else -> null
			}
		}
			.where("deleted_at = 0")
			.filters(
				setOf(
					ListFilterOption.ContentType(ContentType.MANGA),
					ListFilterOption.ContentType(ContentType.MANHWA),
					ListFilterOption.ContentType(ContentType.NOVEL),
					ListFilterOption.State(MangaState.ONGOING),
				),
			)
			.build()
			.sql

		assertTrue(sql.contains("WHERE deleted_at = 0 AND"))
		assertTrue(sql.contains("STATE(ONGOING)"))
		assertTrue(sql.contains("TYPE(MANGA)"))
		assertTrue(sql.contains("TYPE(MANHWA)"))
		assertTrue(sql.contains("TYPE(NOVEL)"))
		assertTrue(sql.contains(" OR "))
	}
}
