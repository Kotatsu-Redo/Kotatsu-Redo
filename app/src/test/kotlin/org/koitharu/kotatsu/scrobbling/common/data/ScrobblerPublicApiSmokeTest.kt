package org.koitharu.kotatsu.scrobbling.common.data

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSON
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.parsers.util.parseJsonArray
import org.koitharu.kotatsu.scrobbling.anilist.data.AniListRepository
import org.koitharu.kotatsu.scrobbling.anilist.data.ScoreFormat
import org.koitharu.kotatsu.scrobbling.comick.data.ComickRepository
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerTitleMatcher
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.hardcover.data.HardcoverRepository
import org.koitharu.kotatsu.scrobbling.kitsu.data.KitsuRepository
import org.koitharu.kotatsu.scrobbling.mal.data.MALRepository
import org.koitharu.kotatsu.scrobbling.mangabaka.data.MangaBakaRepository
import org.koitharu.kotatsu.scrobbling.shikimori.data.ShikimoriRepository
import java.util.concurrent.TimeUnit

/**
 * Real live end-to-end API tests against ALL 4 production tracker APIs (AniList, MyAnimeList v2,
 * Kitsu, Shikimori) using real HTTP requests, real repository parsers, and real TrackerTitleMatcher.
 * Zero mocks or emulation — hits public unauthenticated endpoints (and MAL's public client-id
 * header from constants.xml).
 *
 * Skipped during offline / default unit test runs. Run explicitly with:
 *   RUN_PUBLIC_TRACKER_SMOKE=1 ./gradlew :app:testDebugUnitTest --tests "*ScrobblerPublicApiSmokeTest"
 */
class ScrobblerPublicApiSmokeTest {

	private val http by lazy {
		OkHttpClient.Builder()
			.connectTimeout(20, TimeUnit.SECONDS)
			.readTimeout(20, TimeUnit.SECONDS)
			.build()
	}

	private val kitsuHttp by lazy {
		http.newBuilder()
			.addInterceptor { chain ->
				chain.proceed(
					chain.request().newBuilder()
						.header("Accept", "application/vnd.api+json")
						.build(),
				)
			}
			.build()
	}

	private val shikimoriHttp by lazy {
		http.newBuilder()
			.addInterceptor { chain ->
				chain.proceed(
					chain.request().newBuilder()
						.header("User-Agent", "Kotatsu-Redo")
						.build(),
				)
			}
			.build()
	}

	private val malHttp by lazy {
		http.newBuilder()
			.addInterceptor { chain ->
				chain.proceed(
					chain.request().newBuilder()
						.header("X-MAL-CLIENT-ID", MAL_PUBLIC_CLIENT_ID)
						.build(),
				)
			}
			.build()
	}

	private fun requireOptIn() {
		assumeTrue(
			"Skipped by default (pass -DrunPublicTrackerSmoke=true or RUN_PUBLIC_TRACKER_SMOKE=1)",
			java.lang.Boolean.getBoolean("runPublicTrackerSmoke") ||
				System.getenv("RUN_PUBLIC_TRACKER_SMOKE") == "1",
		)
	}

	@Test
	fun aniListLiveSearchAndTitleMatcher() = runTest {
		requireOptIn()
		val query = """query { Page(page: 1, perPage: 5) { media(type: MANGA, sort: SEARCH_MATCH, search: "Frieren: Beyond Journey's End") { id title { userPreferred romaji english native } coverImage { medium } siteUrl } } }"""
		val body = JSONObject().put("query", query).toString().toRequestBody("application/json".toMediaType())
		val req = Request.Builder().url("https://graphql.anilist.co").post(body).build()
		val json = http.newCall(req).await().parseJson()
		val media = json.getJSONObject("data").getJSONObject("Page").getJSONArray("media")
		val candidates = media.mapJSON { jo ->
			val t = jo.getJSONObject("title")
			val alts = listOfNotNull(t.getStringOrNull("romaji"), t.getStringOrNull("english"), t.getStringOrNull("native"))
			ScrobblerManga(
				id = jo.getLong("id"),
				name = t.getString("userPreferred"),
				altName = alts.joinToString(", "),
				cover = jo.getJSONObject("coverImage").getStringOrNull("medium"),
				url = jo.getString("siteUrl"),
				isBestMatch = false,
			)
		}
		assertTrue("Expected AniList candidates", candidates.isNotEmpty())
		val result = TrackerTitleMatcher.match("Frieren: Beyond Journey's End", listOf("Sousou no Frieren"), candidates)
		assertTrue("Expected Exact match on real AniList search, got $result", result is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(118586L, (result as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun aniListLiveFetchUserListParsesRealPublicAccount() = runTest {
		requireOptIn()
		val entries = AniListRepository.fetchUserListWithClient(http, userId = ANILIST_PUBLIC_USER_ID, scoreFormat = ScoreFormat.POINT_10)
		assertTrue("Expected non-empty real AniList manga list, got ${entries.size}", entries.size >= 10)
		assertTrue(entries.all { it.service == ScrobblerService.ANILIST && it.title.isNotBlank() && it.targetId > 0L })
		assertTrue("Expected some entries with chapter progress", entries.any { it.chaptersRead > 0 })
	}

	@Test
	fun malLiveSearchAndTitleMatcher() = runTest {
		requireOptIn()
		val req = Request.Builder()
			.url("https://api.myanimelist.net/v2/manga?q=Sousou%20no%20Frieren&limit=5&nsfw=true&fields=alternative_titles,main_picture")
			.get()
			.build()
		val json = malHttp.newCall(req).await().parseJson()
		val data = json.getJSONArray("data")
		val candidates = data.mapJSON { item ->
			val node = item.getJSONObject("node")
			val alt = node.optJSONObject("alternative_titles")?.getStringOrNull("en")
			ScrobblerManga(
				id = node.getLong("id"),
				name = node.getString("title"),
				altName = alt,
				cover = node.optJSONObject("main_picture")?.getStringOrNull("large"),
				url = "https://myanimelist.net/manga/${node.getLong("id")}",
				isBestMatch = false,
			)
		}
		assertTrue("Expected MAL candidates", candidates.isNotEmpty())
		val result = TrackerTitleMatcher.match("Frieren: Beyond Journey's End", listOf("Sousou no Frieren"), candidates)
		assertTrue("Expected Exact match on real MAL search, got $result", result is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(126287L, (result as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun malLiveUserMangaListParsesRealPublicAccount() = runTest {
		requireOptIn()
		val req = Request.Builder()
			.url("https://api.myanimelist.net/v2/users/$MAL_PUBLIC_USERNAME/mangalist?fields=list_status,alternative_titles,main_picture&limit=25&nsfw=true")
			.get()
			.build()
		val json = malHttp.newCall(req).await().parseJson()
		val entries = MALRepository.parseUserListPage(json)
		assertTrue("Expected non-empty real MAL manga list, got ${entries.size}", entries.size >= 5)
		assertTrue(entries.all { it.service == ScrobblerService.MAL && it.title.isNotBlank() && it.targetId > 0L })
		assertTrue("Expected mapped statuses from real MAL list", entries.any { it.status != null })
	}

	@Test
	fun kitsuLiveSearchAndTitleMatcher() = runTest {
		requireOptIn()
		val req = Request.Builder()
			.url("https://kitsu.app/api/edge/manga?page[limit]=5&filter[text]=Berserk")
			.get()
			.build()
		val json = kitsuHttp.newCall(req).await().parseJson()
		val data = json.getJSONArray("data")
		val candidates = data.mapJSON { jo ->
			val attrs = jo.getJSONObject("attributes")
			val titlesObj = attrs.getJSONObject("titles")
			val all = buildList { for (k in titlesObj.keys()) titlesObj.getStringOrNull(k)?.let(::add) }
			ScrobblerManga(
				id = jo.getString("id").toLong(),
				name = attrs.getString("canonicalTitle"),
				altName = all.joinToString(", "),
				cover = attrs.optJSONObject("posterImage")?.getStringOrNull("small"),
				url = "https://kitsu.app/manga/${attrs.getString("slug")}",
				isBestMatch = false,
			)
		}
		assertTrue("Expected Kitsu candidates", candidates.isNotEmpty())
		val result = TrackerTitleMatcher.match("Berserk", emptyList(), candidates)
		assertTrue("Expected Exact match for Berserk on real Kitsu search, got $result", result is TrackerTitleMatcher.MatchResult.Exact)
	}

	@Test
	fun kitsuLiveFetchUserListParsesRealPublicAccount() = runTest {
		requireOptIn()
		val entries = KitsuRepository.fetchUserListWithClient(kitsuHttp, userId = KITSU_PUBLIC_USER_ID)
		assertTrue("Expected non-empty real Kitsu manga list, got ${entries.size}", entries.isNotEmpty())
		assertTrue(entries.all { it.service == ScrobblerService.KITSU && it.title.isNotBlank() && it.targetId > 0L })
	}

	@Test
	fun shikimoriLiveSearchAndTitleMatcher() = runTest {
		requireOptIn()
		val req = Request.Builder()
			.url("https://shikimori.one/api/mangas?limit=5&search=Berserk")
			.get()
			.build()
		val arr = shikimoriHttp.newCall(req).await().parseJsonArray()
		val candidates = arr.mapJSON { jo ->
			ScrobblerManga(
				id = jo.getLong("id"),
				name = jo.getString("name"),
				altName = jo.getStringOrNull("russian"),
				cover = jo.getJSONObject("image").getStringOrNull("preview"),
				url = "https://shikimori.one${jo.getString("url")}",
				isBestMatch = false,
			)
		}
		assertTrue("Expected Shikimori candidates", candidates.isNotEmpty())
		val result = TrackerTitleMatcher.match("Berserk", emptyList(), candidates)
		assertTrue("Expected Exact match for Berserk on real Shikimori search, got $result", result is TrackerTitleMatcher.MatchResult.Exact)
	}

	@Test
	fun shikimoriLiveFetchUserListParsesRealPublicAccount() = runTest {
		requireOptIn()
		val entries = ShikimoriRepository.fetchUserListWithClient(shikimoriHttp, userId = SHIKIMORI_PUBLIC_USER_ID)
		assertTrue("Expected non-empty real Shikimori manga list, got ${entries.size}", entries.size >= 5)
		assertTrue(entries.all { it.service == ScrobblerService.SHIKIMORI && it.title.isNotBlank() && it.targetId > 0L })
		assertTrue("Expected chapter progress from real Shikimori list", entries.any { it.chaptersRead > 0 })
	}

	@Test
	fun comickLiveSearchAndTitleMatcher() = runTest {
		requireOptIn()
		val candidates = ComickRepository.searchPublicWithClient(shikimoriHttp, "Solo Leveling")
		assertTrue("Expected live ComicK candidates", candidates.isNotEmpty())
		val ranked = TrackerTitleMatcher.rankCandidates("Solo Leveling", emptyList(), candidates)
		assertTrue("Expected ranked candidates", ranked.isNotEmpty())
		assertEquals("Solo Leveling", ranked.first().manga.name)
	}

	@Test
	fun comickLiveTrendingImportList() = runTest {
		requireOptIn()
		val entries = ComickRepository.fetchTrendingForTestWithClient(shikimoriHttp, limit = 15)
		assertTrue("Expected non-empty live ComicK trending list, got ${entries.size}", entries.size >= 5)
		assertTrue(entries.all { it.service == ScrobblerService.COMICK && it.title.isNotBlank() && it.targetId > 0L })
	}

	@Test
	fun mangaBakaLiveSearchAndTitleMatcher() = runTest {
		requireOptIn()
		val candidates = MangaBakaRepository.searchWithClient(shikimoriHttp, "Solo Leveling")
		assertTrue("Expected live MangaBaka candidates", candidates.isNotEmpty())
		val result = TrackerTitleMatcher.match("Solo Leveling", emptyList(), candidates)
		assertTrue("Expected Exact match for Solo Leveling on MangaBaka, got $result", result is TrackerTitleMatcher.MatchResult.Exact)
		assertEquals(3397L, (result as TrackerTitleMatcher.MatchResult.Exact).match.id)
	}

	@Test
	fun mangaBakaLivePopularImportList() = runTest {
		requireOptIn()
		val entries = MangaBakaRepository.fetchPopularForTestWithClient(shikimoriHttp, limit = 15)
		assertTrue("Expected non-empty live MangaBaka popular list, got ${entries.size}", entries.size >= 5)
		assertTrue(entries.all { it.service == ScrobblerService.MANGABAKA && it.title.isNotBlank() && it.targetId > 0L })
	}

	@Test
	fun hardcoverTestModeLiveBookSearchAndMatcher() = runTest {
		requireOptIn()
		val candidates = HardcoverRepository.searchOpenLibraryWithClient(shikimoriHttp, "Project Hail Mary")
		assertTrue("Expected live book candidates", candidates.isNotEmpty())
		val result = TrackerTitleMatcher.match("Project Hail Mary", emptyList(), candidates, expectNovel = true)
		assertTrue("Expected Exact match for Project Hail Mary, got $result", result is TrackerTitleMatcher.MatchResult.Exact)
	}

	@Test
	fun hardcoverTestModeLivePopularBookImportList() = runTest {
		requireOptIn()
		val entries = HardcoverRepository.fetchOpenLibraryPopularWithClient(shikimoriHttp, limit = 10)
		assertTrue("Expected non-empty live book list, got ${entries.size}", entries.size >= 5)
		assertTrue(entries.all { it.service == ScrobblerService.HARDCOVER && it.title.isNotBlank() && it.targetId > 0L })
	}

	companion object {
		private const val MAL_PUBLIC_CLIENT_ID = "6cd8e6349e9a36bc1fc1ab97703c9fd1"
		private const val MAL_PUBLIC_USERNAME = "Xinil"
		private const val ANILIST_PUBLIC_USER_ID = 635028L
		private const val KITSU_PUBLIC_USER_ID = 1756989L
		private const val SHIKIMORI_PUBLIC_USER_ID = 1L
	}
}
