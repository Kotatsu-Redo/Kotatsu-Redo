package org.koitharu.kotatsu.suggestions.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.sourcescore.data.SimilarWorkDto
import java.time.Duration
import java.time.Instant

class SuggestionRankingTest {

	private fun work(id: String, score: Double, vararg genres: String) =
		RankedWork(SimilarWorkDto(workId = id, title = id, genres = genres.toList()), score)

	@Test
	fun `scores past one keep their order instead of all becoming one`() {
		// Cut off at 1, these three were a tie, and most of a list came out in no order
		val scaled = SuggestionRanking.rescale(listOf(1.7, 0.85, 1.2))
		assertEquals(1f, scaled[0], 1e-6f)
		assertEquals(0.5f, scaled[1], 1e-6f)
		assertEquals(1.2f / 1.7f, scaled[2], 1e-6f)
		assertTrue(scaled[0] > scaled[2] && scaled[2] > scaled[1])
	}

	@Test
	fun `scores within one are stored as they are`() {
		assertEquals(listOf(0.2f, 1f, 0.5f), SuggestionRanking.rescale(listOf(0.2, 1.0, 0.5)))
		assertEquals(emptyList<Float>(), SuggestionRanking.rescale(emptyList()))
	}

	@Test
	fun `a score that is not a number, or below nothing, counts as nothing`() {
		assertEquals(listOf(0f, 0f, 0.4f), SuggestionRanking.rescale(listOf(Double.NaN, -0.3, 0.4)))
	}

	@Test
	fun varietyBeatsANearCopy() {
		val picked = SuggestionRanking.diversify(
			listOf(
				work("a", 1.0, "action", "fantasy"),
				work("b", 0.95, "action", "fantasy"),
				work("c", 0.8, "romance", "school-life"),
			),
			count = 3,
		)
		// b is a near-copy of a: discounted to 0.475, below c's untouched 0.8
		assertEquals(listOf("a", "c", "b"), picked.map { it.dto.workId })
	}

	@Test
	fun discountedScoresComeOutInDescendingOrder() {
		val picked = SuggestionRanking.diversify(
			(1..30).map { work("w$it", 1.0 / it, if (it % 2 == 0) "action" else "drama", "g$it") },
			count = 10,
		)
		assertEquals(10, picked.size)
		assertEquals(picked.map { it.score }.sortedDescending(), picked.map { it.score })
	}

	@Test
	fun worksWithoutGenresAreNeverDiscounted() {
		val picked = SuggestionRanking.diversify(listOf(work("a", 1.0), work("b", 0.9)), count = 2)
		assertEquals(listOf(1.0, 0.9), picked.map { it.score })
	}

	@Test
	fun diversifyHandlesFewerCandidatesThanAskedFor() {
		assertEquals(emptyList<RankedWork>(), SuggestionRanking.diversify(emptyList(), count = 5))
		assertEquals(1, SuggestionRanking.diversify(listOf(work("a", 1.0, "x")), count = 5).size)
	}

	@Test
	fun genreOverlapIsJaccard() {
		val a = SimilarWorkDto(workId = "a", title = "a", genres = listOf("action", "fantasy", "isekai"))
		val b = SimilarWorkDto(workId = "b", title = "b", genres = listOf("fantasy", "isekai", "romance"))
		assertEquals(0.5, SuggestionRanking.genreOverlap(a, b), 1e-9)
		assertEquals(0.0, SuggestionRanking.genreOverlap(a, b.copy(genres = emptyList())), 1e-9)
	}

	@Test
	fun droppedNeighboursAreRankedDownNotOut() {
		assertEquals(1.0, SuggestionRanking.penalizeDropped(1.0, 0), 1e-9)
		assertEquals(0.5, SuggestionRanking.penalizeDropped(1.0, 1), 1e-9)
		assertEquals(0.25, SuggestionRanking.penalizeDropped(1.0, 2), 1e-9)
	}

	private val rarity = mapOf("action" to 1.1, "fantasy" to 1.2, "villainess" to 4.0, "romance" to 1.5, "oddtag" to 6.0)
	private fun rarityOf(title: String) = rarity[SuggestionRanking.normalizeTag(title)] ?: 1.0

	@Test
	fun distinctiveTagsBeatMerelyFrequentOnes() {
		val seedTags = List(5) { "Action" } + List(4) { "Fantasy" } + List(3) { "Villainess" } +
			List(2) { "Romance" } + "OddTag"
		assertEquals(
			// villainess 3 x 4.0 outranks action 5 x 1.1; the one-off tag comes last however rare
			listOf("Villainess", "Action", "Fantasy", "Romance", "OddTag"),
			SuggestionRanking.distinctiveTags(seedTags, ::rarityOf, limit = 10),
		)
	}

	@Test
	fun withoutStatisticsTagsRankByFrequency() {
		val seedTags = listOf("Drama", "action", "Action ", "ACTION", "Drama", "Comedy")
		// Spellings of one tag count together, and the first spelling seen is kept
		assertEquals(listOf("action", "Drama", "Comedy"), SuggestionRanking.distinctiveTags(seedTags, { 1.0 }, limit = 3))
	}

	@Test
	fun sharingARareTagCountsForMoreThanSharingACommonOne() {
		val seed = setOf("action", "villainess")
		val sharesRare = SuggestionRanking.weightedOverlap(seed, setOf("villainess", "romance"), ::rarityOf)
		val sharesCommon = SuggestionRanking.weightedOverlap(seed, setOf("action", "romance"), ::rarityOf)
		assertTrue(sharesRare > sharesCommon)
		assertEquals(1.0, SuggestionRanking.weightedOverlap(seed, seed, ::rarityOf), 1e-9)
		assertEquals(0.0, SuggestionRanking.weightedOverlap(seed, emptySet(), ::rarityOf), 1e-9)
	}

	@Test
	fun popularityIsDampedMildly() {
		assertEquals(1.0, SuggestionRanking.dampPopularity(1.0, 0), 1e-9)
		val few = SuggestionRanking.dampPopularity(1.0, 3)
		val many = SuggestionRanking.dampPopularity(1.0, 1000)
		assertTrue(many < few && few < 1.0)
		// A best-seller keeps a fair share of its score: a close match still shows
		assertTrue(many > 0.4)
	}

	@Test
	fun droppedMeansBarelyReadAndLeftForWeeks() {
		val now = Instant.parse("2026-10-16T12:00:00Z")
		val longAgo = now - Duration.ofDays(30)
		val recently = now - Duration.ofDays(3)
		assertTrue(SuggestionRanking.isDropped(0.05f, longAgo, now))
		assertTrue(SuggestionRanking.isDropped(0f, longAgo, now))
		assertFalse("still reading", SuggestionRanking.isDropped(0.05f, recently, now))
		assertFalse("read far enough", SuggestionRanking.isDropped(0.5f, longAgo, now))
		assertFalse("progress unknown", SuggestionRanking.isDropped(-1f, longAgo, now))
	}

	@Test
	fun calibratedConfidenceRanksStrongSeedAboveWeakSeedAndTracksConsensus() {
		fun dto(id: String, score: Double) = SimilarWorkDto(
			workId = id,
			title = id,
			score = score,
			sources = listOf(org.koitharu.kotatsu.sourcescore.data.WorkSourceDto("src", id)),
		)
		val combined = SuggestionRanking.combineAnswers(
			answers = listOf(
				SuggestionRanking.SeedAnswer(seedWeight = 1.0, similar = listOf(dto("weakTop", 0.45), dto("both", 0.35)), seedId = 10L),
				SuggestionRanking.SeedAnswer(seedWeight = 1.0, similar = listOf(dto("strongTop", 3.1), dto("both", 2.8)), seedId = 20L),
				SuggestionRanking.SeedAnswer(seedWeight = 1.0, similar = listOf(dto("badNaN", Double.NaN), dto("zero", 0.0)), seedId = 30L),
			),
			seeds = emptySet(),
			excludeNsfw = false,
		)
		assertTrue(combined.getValue("strongTop").score > combined.getValue("weakTop").score)
		assertTrue(combined.getValue("both").score > combined.getValue("strongTop").score)
		assertEquals(2, combined.getValue("both").hits)
		assertEquals(20L, combined.getValue("both").topSeedId)
		assertTrue(combined.values.all { it.score.isFinite() })
	}

	@Test
	fun ratingAwareSeedWeightExcludesLowRatedAndBoostsFiveStar() {
		val unrated = SuggestionRanking.seedWeight(recency = 0, percent = 0.8f, isFavourite = false)
		val oneStar = SuggestionRanking.seedWeight(recency = 0, percent = 0.8f, isFavourite = true, userRating = 2)
		val twoHalfStar = SuggestionRanking.seedWeight(recency = 0, percent = 0.8f, isFavourite = false, userRating = 5)
		val threeStar = SuggestionRanking.seedWeight(recency = 0, percent = 0.8f, isFavourite = false, userRating = 6)
		val fourStar = SuggestionRanking.seedWeight(recency = 0, percent = 0.8f, isFavourite = false, userRating = 8)
		val fiveStar = SuggestionRanking.seedWeight(recency = 0, percent = 0.8f, isFavourite = false, userRating = 10)
		assertEquals(0.0, oneStar, 1e-9)
		assertEquals(0.0, twoHalfStar, 1e-9)
		assertEquals(unrated * 0.75, threeStar, 1e-9)
		assertEquals(unrated * 1.2, fourStar, 1e-9)
		assertEquals(unrated * 1.45, fiveStar, 1e-9)
	}

	@Test
	fun unreadFavouriteRecencyOffsetKeepsActiveReadsAhead() {
		val activeRead = SuggestionRanking.seedWeight(recency = 0, percent = 0.5f, isFavourite = false, chapters = 40)
		val unreadFav = SuggestionRanking.seedWeight(recency = 12, percent = -1f, isFavourite = true)
		assertTrue(activeRead > unreadFav)
	}

	@Test
	fun diversifySoftCapsCreatorsAndRelationsInTopFifteen() {
		fun dto(id: String, score: Double, creator: String? = null, relation: String? = null) = RankedWork(
			dto = SimilarWorkDto(
				workId = id,
				title = id,
				creators = listOfNotNull(creator),
				relation = relation,
			),
			score = score,
		)
		val candidates = listOf(
			dto("c1", 10.0, creator = "authA"),
			dto("c2", 9.9, creator = "authA"),
			dto("c3", 9.8, creator = "authA"),
			dto("r1", 9.7, relation = "sequel"),
			dto("r2", 9.6, relation = "side_story"),
			dto("r3", 9.5, relation = "prequel"),
		) + (1..12).map { dto("other$it", 5.0 - it * 0.1) }

		val globalTop = SuggestionRanking.diversify(candidates, count = 18, enforceTopCaps = true)
		val first15 = globalTop.take(15)
		assertEquals(2, first15.count { "authA" in it.dto.creators })
		assertEquals(2, first15.count { it.dto.relation != null })
		// Deferred extras are kept lower rather than dropped
		assertTrue(globalTop.any { it.dto.workId == "c3" })
		assertTrue(globalTop.any { it.dto.workId == "r3" })
		assertEquals(globalTop.map { it.score }.sortedDescending(), globalTop.map { it.score })

		// Details-screen Related row keeps relations eligible for top slots when enforceTopCaps = false
		val related = SuggestionRanking.diversify(candidates, count = 6, enforceTopCaps = false)
		assertEquals(3, related.count { it.dto.relation != null })
	}
}
