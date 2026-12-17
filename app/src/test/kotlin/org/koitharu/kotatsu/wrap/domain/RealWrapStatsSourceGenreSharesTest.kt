package org.koitharu.kotatsu.wrap.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RealWrapStatsSourceGenreSharesTest {

	@Test
	fun emptyGenresFallsBackToGeneral() {
		val shares = RealWrapStatsSource.computeGenreShares(emptyMap())
		assertEquals(listOf(WrapGenre("General", 1f)), shares)
	}

	@Test
	fun dominantGenreOver99PercentDoesNotThrowEmptyRange() {
		// Reproduces KOTATSU-1FA where remaining dropped below 0.01f before the last item.
		val shares = RealWrapStatsSource.computeGenreShares(
			mapOf(
				"Action" to 10_000,
				"Comedy" to 10,
				"Drama" to 5,
				"Fantasy" to 5,
				"Sci-Fi" to 5,
			),
		)
		assertEquals(5, shares.size)
		assertTrue(shares.all { it.share >= 0.01f })
		assertEquals(1f, shares.sumOf { it.share.toDouble() }.toFloat(), 0.001f)
	}

	@Test
	fun twoHighlySkewedGenresStayValid() {
		val shares = RealWrapStatsSource.computeGenreShares(
			mapOf(
				"Action" to 50_000,
				"Slice of Life" to 1,
			),
		)
		assertEquals(2, shares.size)
		assertTrue(shares.all { it.share >= 0.01f })
		assertEquals(1f, shares.sumOf { it.share.toDouble() }.toFloat(), 0.001f)
	}

	@Test
	fun balancedGenresKeepProportionalShares() {
		val shares = RealWrapStatsSource.computeGenreShares(
			mapOf(
				"Action" to 50,
				"Romance" to 30,
				"Comedy" to 20,
			),
		)
		assertEquals(3, shares.size)
		assertEquals(0.50f, shares[0].share, 0.001f)
		assertEquals(0.30f, shares[1].share, 0.001f)
		assertEquals(0.20f, shares[2].share, 0.001f)
	}
}
