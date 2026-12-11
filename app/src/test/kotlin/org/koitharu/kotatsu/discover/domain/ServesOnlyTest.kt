package org.koitharu.kotatsu.discover.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.ParserMangaSource

/** The chart sources come wrapped in [MangaSourceInfo]; the wrapper must not hide what the source carries. */
class ServesOnlyTest {

	private fun source(type: ContentType): ParserMangaSource =
		object : ParserMangaSource("FAKE_${type.name}", "Fake", "en", type, false) {}

	@Test
	fun plainSourceServesItsOwnType() {
		assertTrue(DiscoverRanking.servesOnly(source(ContentType.NOVEL), ContentType.NOVEL))
		assertFalse(DiscoverRanking.servesOnly(source(ContentType.MANGA), ContentType.NOVEL))
	}

	@Test
	fun wrappedSourceServesItsOwnType() {
		val wrapped = MangaSourceInfo(source(ContentType.NOVEL), isEnabled = true, isPinned = false)
		assertTrue(DiscoverRanking.servesOnly(wrapped, ContentType.NOVEL))
		assertFalse(DiscoverRanking.servesOnly(wrapped, ContentType.MANGA))
	}

	@Test
	fun twiceWrappedSourceIsUnwrappedAll() {
		val inner = MangaSourceInfo(source(ContentType.NOVEL), isEnabled = true, isPinned = false)
		assertTrue(DiscoverRanking.servesOnly(MangaSourceInfo(inner, isEnabled = true, isPinned = true), ContentType.NOVEL))
	}

	@Test
	fun sourceWithoutTypeServesNothing() {
		assertFalse(DiscoverRanking.servesOnly(LocalMangaSource, ContentType.NOVEL))
	}
}
