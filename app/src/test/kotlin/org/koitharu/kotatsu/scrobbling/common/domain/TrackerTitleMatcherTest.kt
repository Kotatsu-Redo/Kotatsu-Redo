package org.koitharu.kotatsu.scrobbling.common.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga

class TrackerTitleMatcherTest {

	private fun candidate(
		id: Long,
		name: String,
		altName: String? = null,
		isBestMatch: Boolean = false,
		extraTitles: List<String> = emptyList(),
		isNovel: Boolean = false,
	) = ScrobblerManga(
		id = id,
		name = name,
		altName = altName,
		cover = null,
		url = "https://example.com/$id",
		isBestMatch = isBestMatch,
		extraTitles = extraTitles,
		isNovel = isNovel,
	)

	@Test
	fun exactMatchNormalizesPunctuationAndBrackets() {
		val results = listOf(
			candidate(1L, "Frieren: Beyond Journey's End", "Sousou no Frieren"),
			candidate(2L, "Frieren Anthology", null),
		)
		val match = TrackerTitleMatcher.match(
			title = "Frieren - Beyond Journey's End [Official]",
			altTitles = emptyList(),
			candidates = results,
		)
		assertTrue(match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(1L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun exactMatchViaAltTitle() {
		val results = listOf(
			candidate(10L, "Sousou no Frieren", "葬送のフリーレン"),
			candidate(11L, "Another Fantasy Manga", null),
		)
		val match = TrackerTitleMatcher.match(
			title = "Frieren: Beyond Journey's End",
			altTitles = listOf("Sousou no Frieren"),
			candidates = results,
		)
		assertTrue(match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(10L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun tiedExactCandidatesReturnAmbiguousInsteadOfGuessing() {
		val results = listOf(
			candidate(1L, "Solo Leveling (Manga)"),
			candidate(2L, "Solo Leveling (Official Colored)"),
			candidate(3L, "Solo Leveling: Ragnarok"),
		)
		val match = TrackerTitleMatcher.match(
			title = "Solo Leveling",
			altTitles = emptyList(),
			candidates = results,
		)
		assertTrue(match is TrackerTitleMatcher.MatchResult.Ambiguous)
		val amb = match as TrackerTitleMatcher.MatchResult.Ambiguous
		assertEquals(3, amb.candidates.size)
	}

	@Test
	fun spinoffNeverAutoLinksToBaseSeries() {
		val results = listOf(
			candidate(1L, "Solo Leveling"),
		)
		val match = TrackerTitleMatcher.match(
			title = "Solo Leveling: Ragnarok",
			altTitles = emptyList(),
			candidates = results,
		)
		assertTrue(match is TrackerTitleMatcher.MatchResult.Ambiguous)
	}

	@Test
	fun emptyCandidatesReturnsNoMatch() {
		val match = TrackerTitleMatcher.match(
			title = "Unknown Original Novel",
			altTitles = emptyList(),
			candidates = emptyList(),
		)
		assertEquals(TrackerTitleMatcher.MatchResult.NoMatch, match)
	}

	@Test
	fun rankCandidatesOrdersMostProbableFirst() {
		val results = listOf(
			candidate(1L, "Completely Unrelated Series"),
			candidate(2L, "Solo Leveling: Ragnarok"),
			candidate(3L, "Solo Leveling Side Stories"),
			candidate(4L, "Solo Leveling"),
		)
		val ranked = TrackerTitleMatcher.rankCandidates(
			title = "Solo Leveling: Arise",
			altTitles = emptyList(),
			candidates = results,
		)
		assertEquals(4, ranked.size)
		assertEquals(4L, ranked.first().manga.id)
		assertTrue(ranked[0].score >= ranked[1].score)
		assertTrue(ranked[1].score >= ranked[2].score)
		assertEquals(1L, ranked.last().manga.id)
	}

	@Test
	fun cleanSearchQueryStripsTagsAndSubtitles() {
		assertEquals(
			"Omniscient Reader",
			TrackerTitleMatcher.cleanSearchQuery("[Official] Omniscient Reader: The Prophecy (Color)"),
		)
		assertEquals(
			"One Piece",
			TrackerTitleMatcher.cleanSearchQuery("One Piece - Digital Colored Comics"),
		)
	}

	@Test
	fun formatDisambiguationPreventsNovelStealingManhwaMatch() {
		val results = listOf(
			ScrobblerManga(
				id = 146878L,
				name = "Return of the Blossoming Blade",
				altName = null,
				cover = null,
				url = "https://example.com/manhwa",
				isBestMatch = false,
				extraTitles = listOf("Return of the Mount Hua Sect", "Hwasangwihwan"),
				isNovel = false,
			),
			ScrobblerManga(
				id = 161366L,
				name = "Return of the Mount Hua Sect",
				altName = null,
				cover = null,
				url = "https://example.com/novel",
				isBestMatch = true,
				extraTitles = listOf("Return of the Blossoming Blade"),
				isNovel = true,
			),
		)
		val manhwaMatch = TrackerTitleMatcher.match("Return of the Mount Hua Sect", emptyList(), results, expectNovel = false)
		assertTrue("Expected manhwa Exact match, got $manhwaMatch", manhwaMatch is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(146878L, (manhwaMatch as TrackerTitleMatcher.MatchResult.Exact).match.id)

		val novelMatch = TrackerTitleMatcher.match("Return of the Mount Hua Sect", emptyList(), results, expectNovel = true)
		assertTrue("Expected novel Exact match, got $novelMatch", novelMatch is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(161366L, (novelMatch as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun cleanExactTitleBeatsBracketedEditionVariant() {
		val results = listOf(
			candidate(1L, "Solo Leveling"),
			candidate(2L, "Solo Leveling (Comic)"),
			candidate(3L, "Solo Leveling: Ragnarok"),
		)
		val match = TrackerTitleMatcher.match("Solo Leveling", emptyList(), results)
		assertTrue("Expected clean Exact match, got $match", match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(1L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun leadingArticleDifferenceStillAutoLinksUniquely() {
		val results = listOf(
			candidate(10L, "The Regressed Mercenary's Machinations"),
			candidate(11L, "Mercenary Enrollment"),
		)
		val match = TrackerTitleMatcher.match("Regressed Mercenary's Machinations", emptyList(), results)
		assertTrue("Expected Exact match despite leading 'The', got $match", match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(10L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun buildSearchQueriesUnpacksSemicolonAltTitles() {
		val queries = TrackerTitleMatcher.buildSearchQueries(
			title = "Me, The Heavenly Destined Villain",
			altTitles = listOf("我！天命大反派 ; I Am the Fated Villain; The Villain Of Destiny"),
		)
		assertTrue("Expected unpacked English alt title in $queries", queries.any { it == "I Am the Fated Villain" })
	}

	@Test
	fun dualTitleCorroborationBreaksIdenticalTitleTie() {
		// Real MangaBaka case: two different manhwa both named "Mr. Magical Girl",
		// disambiguated by the local Korean alt title "마법소녀 아저씨".
		val results = listOf(
			candidate(186889L, "Mr. Magical Girl", extraTitles = listOf("마법중년 아저씨")),
			candidate(1475L, "Mr. Magical Girl", extraTitles = listOf("마법소녀 아저씨")),
		)
		val match = TrackerTitleMatcher.match(
			title = "Mr. Magical Girl",
			altTitles = listOf("마법소녀 아저씨 ; Magical Girl Ajussi"),
			candidates = results,
		)
		assertTrue("Expected Exact match corroborated by Korean alt title, got $match", match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(1475L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun singleCharScanlationTypoStillAutoLinksUniquely() {
		val results = listOf(
			candidate(1L, "Star-Embracing Swordmaster"),
			candidate(2L, "The Swordmaster's Son"),
		)
		val match = TrackerTitleMatcher.match("Star Embracing Swordmaste", emptyList(), results)
		assertTrue("Expected Exact match despite 1-char typo, got $match", match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(1L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun digitDifferenceNeverFalseAutoLinksSequel() {
		val results = listOf(
			candidate(2L, "Solo Leveling 2"),
		)
		val match = TrackerTitleMatcher.match("Solo Leveling", emptyList(), results)
		assertFalse("Must never auto-link base series to numbered sequel", match is TrackerTitleMatcher.MatchResult.Exact)
	}

	@Test
	fun buildSearchQueriesSkipsForeignLatinAndJunkPicksEnglishAndHangul() {
		val queries = TrackerTitleMatcher.buildSearchQueries(
			title = "A Cadet Becomes a Prophet?!",
			altTitles = listOf(
				"Updating",
				"Học Viên Trở Thành Tiên Tri?!",
				"Panduan Reformasi Wanita Bangsawan",
				"Un Cadet Devient un Prophète ?!",
				"Prophecies Are My Textbooks",
				"생도가 예언자가 됨?!",
			),
		)
		assertTrue("Expected English alt title in $queries", "Prophecies Are My Textbooks" in queries)
		assertTrue("Expected Korean Hangul alt title in $queries", "생도가 예언자가 됨?!" in queries)
		assertFalse("Should not include junk status 'Updating'", "Updating" in queries)
		assertFalse("Should skip Vietnamese alt when English exists", "Học Viên Trở Thành Tiên Tri?!" in queries)
	}

	@Test
	fun bookSubtitleMatchesBaseTitleWhenExpectNovel() {
		val results = listOf(
			candidate(1L, "Atomic Habits: An Easy & Proven Way to Build Good Habits & Break Bad Ones", isNovel = true),
			candidate(2L, "The Power of Habit", isNovel = true),
		)
		val match = TrackerTitleMatcher.match("Atomic Habits", emptyList(), results, expectNovel = true)
		assertTrue("Expected Exact book match despite subtitle, got $match", match is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(1L, (match as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}
}
