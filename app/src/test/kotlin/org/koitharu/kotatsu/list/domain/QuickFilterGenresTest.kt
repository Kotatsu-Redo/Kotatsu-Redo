package org.koitharu.kotatsu.list.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.db.MangaQueryBuilder

class QuickFilterGenresTest {

	@Test
	fun `MangaQueryBuilder groups multiple TagTitle genres with OR and combines with other filters using AND`() {
		val sql = MangaQueryBuilder("history") { option ->
			when (option) {
				ListFilterOption.Downloaded -> "DOWNLOADED"
				is ListFilterOption.TagTitle -> "TAG(${option.titleText})"
				else -> null
			}
		}
			.where("deleted_at = 0")
			.filters(
				setOf(
					ListFilterOption.Downloaded,
					ListFilterOption.TagTitle("Action"),
					ListFilterOption.TagTitle("Fantasy"),
				),
			)
			.build()
			.sql

		assertTrue(sql.contains("WHERE deleted_at = 0 AND"))
		assertTrue(sql.contains("DOWNLOADED"))
		assertTrue(sql.contains("(TAG(Action) OR TAG(Fantasy))") || sql.contains("(TAG(Fantasy) OR TAG(Action))"))
	}

	@Test
	fun `Genres picker option has its own groupKey distinct from tag filters`() {
		assertEquals("_genres_picker", ListFilterOption.Genres.groupKey)
		assertEquals("_tag", ListFilterOption.TagTitle("Action").groupKey)
	}
}
