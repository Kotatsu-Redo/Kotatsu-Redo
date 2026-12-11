package org.koitharu.kotatsu.suggestions.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.sourcescore.data.SimilarWorkDto
import org.koitharu.kotatsu.sourcescore.data.WorkSourceDto
import kotlin.math.ln
import kotlin.math.sqrt

class CombiningAnswersTest {

	private fun work(id: String, score: Double, shared: Int = 0, nsfw: Boolean = false, hasSource: Boolean = true) = SimilarWorkDto(
		workId = id,
		title = id,
		nsfw = nsfw,
		score = score,
		sharedGenres = shared,
		sources = if (hasSource) listOf(WorkSourceDto("src", id)) else emptyList(),
	)

	private fun combine(vararg answers: SuggestionRanking.SeedAnswer, seeds: Set<String> = emptySet(), excludeNsfw: Boolean = false) =
		SuggestionRanking.combineAnswers(answers.toList(), seeds, excludeNsfw).mapValues { it.value.score }

	@Test
	fun `every answer preserves within-seed ratios with smooth confidence saturation`() {
		val scores = combine(SuggestionRanking.SeedAnswer(1.0, listOf(work("a", 40.0), work("b", 10.0))))
		val expectedTop = 40.0 / (40.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		assertEquals(expectedTop, scores.getValue("a"), 1e-9)
		assertEquals(expectedTop * 0.25, scores.getValue("b"), 1e-9)
	}

	@Test
	fun `seed weights apply with the heaviest seed counting as one`() {
		val scores = combine(
			SuggestionRanking.SeedAnswer(3.0, listOf(work("a", 5.0))),
			SuggestionRanking.SeedAnswer(1.5, listOf(work("b", 5.0))),
		)
		val conf = 5.0 / (5.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		assertEquals(conf, scores.getValue("a"), 1e-9)
		assertEquals(conf * 0.5, scores.getValue("b"), 1e-9)
	}

	@Test
	fun `one answer with huge raw weights no longer decides the list`() {
		val scores = combine(
			// Rare genres: the same closeness comes out in the hundreds
			SuggestionRanking.SeedAnswer(1.0, listOf(work("rare", 900.0), work("shared", 450.0))),
			SuggestionRanking.SeedAnswer(1.0, listOf(work("shared", 2.0), work("plain", 1.5))),
		)
		// Summed raw, "rare" (900) beat "shared" (452); now agreement between the seeds wins
		assertTrue(scores.getValue("shared") > scores.getValue("rare"))
		val expectedRare = 900.0 / (900.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		val expectedShared = (expectedRare * 0.5 + 2.0 / (2.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)) *
			(1.0 + SuggestionRanking.CONSENSUS_LIFT * ln(2.0))
		assertEquals(expectedShared, scores.getValue("shared"), 1e-9)
		assertEquals(expectedRare, scores.getValue("rare"), 1e-9)
	}

	@Test
	fun `agreement across seeds adds up with consensus lift`() {
		val scores = combine(
			SuggestionRanking.SeedAnswer(1.0, listOf(work("a", 4.0), work("b", 2.0))),
			SuggestionRanking.SeedAnswer(0.5, listOf(work("b", 8.0), work("c", 4.0))),
		)
		val conf1 = 4.0 / (4.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		val conf2 = 8.0 / (8.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		assertEquals(conf1, scores.getValue("a"), 1e-9)
		assertEquals((conf1 * 0.5 + conf2 * 0.5) * (1.0 + SuggestionRanking.CONSENSUS_LIFT * ln(2.0)), scores.getValue("b"), 1e-9)
		assertEquals(conf2 * 0.25, scores.getValue("c"), 1e-9)
	}

	@Test
	fun `an older server's shared genre count is used when there is no weight`() {
		val scores = combine(SuggestionRanking.SeedAnswer(1.0, listOf(work("a", 0.0, shared = 4), work("b", 0.0, shared = 1))))
		val expectedTop = 4.0 / (4.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		assertEquals(expectedTop, scores.getValue("a"), 1e-9)
		assertEquals(expectedTop * 0.25, scores.getValue("b"), 1e-9)
	}

	@Test
	fun `seeds, adult works and works without a source are left out and do not set the top`() {
		val scores = combine(
			SuggestionRanking.SeedAnswer(1.0, listOf(work("seed", 100.0), work("adult", 50.0, nsfw = true), work("gone", 40.0, hasSource = false), work("a", 10.0), work("b", 5.0))),
			seeds = setOf("seed"),
			excludeNsfw = true,
		)
		assertEquals(setOf("a", "b"), scores.keys)
		val expectedTop = 10.0 / (10.0 + SuggestionRanking.SEED_CONFIDENCE_HALF)
		assertEquals(expectedTop, scores.getValue("a"), 1e-9)
		assertEquals(expectedTop * 0.5, scores.getValue("b"), 1e-9)
	}

	@Test
	fun `answers with nothing to weigh and seeds with no weight do not break it`() {
		val scores = combine(
			SuggestionRanking.SeedAnswer(0.0, listOf(work("a", 0.0), work("z", 3.0))),
			SuggestionRanking.SeedAnswer(Double.NaN, emptyList()),
		)
		assertTrue(scores.values.all { it.isFinite() })
		assertEquals(3.0 / (3.0 + SuggestionRanking.SEED_CONFIDENCE_HALF), scores.getValue("z"), 1e-9)
		assertEquals(0.0, scores.getValue("a"), 1e-9)
	}

	@Test
	fun `pickSeedCandidates keeps the weights of what it picks`() {
		val picked = SuggestionRanking.pickSeedCandidates(
			listOf(SeedCandidate("a", setOf("x"), 2.0), SeedCandidate("b", setOf("y"), 1.0)),
			5,
		)
		assertEquals(listOf("a" to 2.0, "b" to 1.0), picked.map { it.item to it.weight })
	}

	@Test
	fun `relevance never throws and stays finite for any number of tags`() {
		val search = listOf("a", "b", "c") // n = 3
		for (m in listOf(0, 3, 2 * search.size + 1, 30)) {
			val tags = List(m) { search.getOrElse(it) { _ -> "other$it" } }
			val value = SuggestionRanking.tagRelevance(tags, search.size) { search.indexOf(it) }
			assertTrue("m=$m gave $value", value.isFinite() && value >= 0.0)
		}
		assertEquals(0.0, SuggestionRanking.tagRelevance(emptyList(), 3) { 0 }, 0.0)
		assertEquals(0.0, SuggestionRanking.tagRelevance(listOf("x"), 0) { 0 }, 0.0)
	}

	@Test
	fun `relevance is the place in the search over the root of the tag count`() {
		val search = listOf("a", "b", "c", "d")
		// a: 4/4, c: 2/4, over sqrt(3)
		val value = SuggestionRanking.tagRelevance(listOf("a", "c", "zzz"), search.size) { search.indexOf(it) }
		assertEquals((1.0 + 0.5) / sqrt(3.0), value, 1e-9)
	}

	@Test
	fun `the same matches with many unmatched tags score lower`() {
		val search = listOf("a", "b", "c")
		val lean = SuggestionRanking.tagRelevance(listOf("a", "b"), search.size) { search.indexOf(it) }
		val padded = SuggestionRanking.tagRelevance(listOf("a", "b") + List(20) { "extra$it" }, search.size) { search.indexOf(it) }
		assertTrue(padded < lean)
	}

	@Test
	fun `each source starts the tag list at another place`() {
		val tags = listOf("a", "b", "c", "d", "e")
		assertEquals(tags, SuggestionRanking.rotated(tags, 0))
		assertEquals(listOf("c", "d", "e", "a", "b"), SuggestionRanking.rotated(tags, 1))
		assertEquals(listOf("e", "a", "b", "c", "d"), SuggestionRanking.rotated(tags, 2))
		assertEquals(tags.sorted(), SuggestionRanking.rotated(tags, 7).sorted())
		assertEquals(listOf("a"), SuggestionRanking.rotated(listOf("a"), 3))
		assertEquals(emptyList<String>(), SuggestionRanking.rotated(emptyList<String>(), 3))
	}

	@Test
	fun `spellings of one tag count together when picking the distinctive ones`() {
		val seedTags = listOf("martial-arts", "martial arts", "Martial_Arts", "Drama", "Drama", "Comedy")
		val tags = SuggestionRanking.distinctiveTags(seedTags, { 1.0 }, limit = 5)
		assertEquals(listOf("martial-arts", "Drama", "Comedy"), tags)
	}
}
