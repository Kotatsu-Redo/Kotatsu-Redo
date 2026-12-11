package org.koitharu.kotatsu.scrobbling.common.data

import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.exception.GraphQLException
import org.koitharu.kotatsu.scrobbling.anilist.data.AniListRepository
import org.koitharu.kotatsu.scrobbling.anilist.data.ScoreFormat
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.kitsu.data.KitsuRepository
import org.koitharu.kotatsu.scrobbling.mal.data.MALRepository
import org.koitharu.kotatsu.scrobbling.shikimori.data.ShikimoriRepository
import java.io.IOException

/**
 * OkHttp wire-contract tests for all 4 real tracker repositories (AniList, MAL, Kitsu, Shikimori).
 * Uses authentic JSON fixtures and multi-page pagination with zero credentials or network calls.
 */
class ScrobblerWireContractTest {

	private fun mockClient(handler: (url: String) -> Pair<Int, String>): OkHttpClient {
		val interceptor = Interceptor { chain ->
			val req = chain.request()
			val (code, body) = handler(req.url.toString())
			Response.Builder()
				.request(req)
				.protocol(Protocol.HTTP_1_1)
				.code(code)
				.message(if (code in 200..299) "OK" else "Error")
				.body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
				.build()
		}
		return OkHttpClient.Builder().addInterceptor(interceptor).build()
	}

	@Test
	fun aniListParsesAllStatusesAltTitlesAndDeduplicates() = runTest {
		val fixture = """
			{
			  "data": {
			    "MediaListCollection": {
			      "lists": [
			        {
			          "entries": [
			            {
			              "id": 501,
			              "mediaId": 118586,
			              "status": "CURRENT",
			              "score": 9.5,
			              "progress": 118,
			              "media": {
			                "title": {
			                  "userPreferred": "Sousou no Frieren",
			                  "romaji": "Sousou no Frieren",
			                  "english": "Frieren: Beyond Journey's End",
			                  "native": "葬送のフリーレン"
			                },
			                "synonyms": ["Frieren at the Funeral"],
			                "coverImage": { "large": "https://img/frieren.jpg", "medium": "https://img/m.jpg" },
			                "siteUrl": "https://anilist.co/manga/118586"
			              }
			            },
			            {
			              "id": 502,
			              "mediaId": 30002,
			              "status": "PAUSED",
			              "score": 10.0,
			              "progress": 375,
			              "media": {
			                "title": { "userPreferred": "Berserk" },
			                "synonyms": [],
			                "coverImage": { "large": null, "medium": "https://img/berserk.jpg" },
			                "siteUrl": "https://anilist.co/manga/30002"
			              }
			            }
			          ]
			        },
			        {
			          "entries": [
			            {
			              "id": 501,
			              "mediaId": 118586,
			              "status": "CURRENT",
			              "score": 9.5,
			              "progress": 118,
			              "media": {
			                "title": { "userPreferred": "Sousou no Frieren" },
			                "coverImage": { "large": "https://img/frieren.jpg" },
			                "siteUrl": "https://anilist.co/manga/118586"
			              }
			            },
			            {
			              "id": 503,
			              "mediaId": 30656,
			              "status": "REPEATING",
			              "score": 8.0,
			              "progress": 50,
			              "media": {
			                "title": { "userPreferred": "Vagabond" },
			                "coverImage": { "large": "https://img/vagabond.jpg" },
			                "siteUrl": "https://anilist.co/manga/30656"
			              }
			            }
			          ]
			        }
			      ]
			    }
			  }
			}
		""".trimIndent()
		val client = mockClient { 200 to fixture }
		val list = AniListRepository.fetchUserListWithClient(client, userId = 42L, scoreFormat = ScoreFormat.POINT_10_DECIMAL)
		assertEquals(3, list.size)
		val frieren = list.first { it.targetId == 118586L }
		assertEquals(ScrobblerService.ANILIST, frieren.service)
		assertEquals(ScrobblingStatus.READING, frieren.status)
		assertEquals(118, frieren.chaptersRead)
		assertEquals(0.95f, frieren.rating, 0.01f)
		assertTrue("Frieren: Beyond Journey's End" in frieren.altTitles)
		assertTrue("Frieren at the Funeral" in frieren.altTitles)
		assertEquals(ScrobblingStatus.ON_HOLD, list.first { it.targetId == 30002L }.status)
		assertEquals("https://img/berserk.jpg", list.first { it.targetId == 30002L }.coverUrl)
		assertEquals(ScrobblingStatus.RE_READING, list.first { it.targetId == 30656L }.status)
	}

	@Test(expected = GraphQLException::class)
	fun aniListPropagatesGraphQLErrors() = runTest {
		val client = mockClient { 200 to """{"errors":[{"message":"Invalid token","status":401}]}""" }
		AniListRepository.fetchUserListWithClient(client, userId = 1L, scoreFormat = ScoreFormat.POINT_10)
	}

	@Test
	fun malFollowsPagingNextAndMapsStatuses() = runTest {
		var calls = 0
		val client = mockClient { url ->
			calls++
			if (!url.contains("offset=500")) {
				200 to """
					{
					  "data": [
					    {
					      "node": {
					        "id": 13,
					        "title": "One Piece",
					        "main_picture": { "large": "https://mal/op.jpg" },
					        "alternative_titles": { "en": "One Piece", "ja": "ワンピース", "synonyms": ["OP"] }
					      },
					      "list_status": { "status": "reading", "score": 9, "num_chapters_read": 1110, "is_rereading": false }
					    }
					  ],
					  "paging": { "next": "https://api.myanimelist.net/v2/users/@me/mangalist?offset=500" }
					}
				""".trimIndent()
			} else {
				200 to """
					{
					  "data": [
					    {
					      "node": {
					        "id": 2,
					        "title": "Berserk",
					        "main_picture": { "medium": "https://mal/berserk.jpg" }
					      },
					      "list_status": { "status": "reading", "score": 10, "num_chapters_read": 375, "is_rereading": true }
					    }
					  ],
					  "paging": {}
					}
				""".trimIndent()
			}
		}
		val list = MALRepository.fetchUserListWithClient(client)
		assertEquals(2, calls)
		assertEquals(2, list.size)
		assertEquals(ScrobblingStatus.READING, list[0].status)
		assertEquals(1110, list[0].chaptersRead)
		assertTrue("OP" in list[0].altTitles)
		assertEquals(ScrobblingStatus.RE_READING, list[1].status)
		assertEquals(1.0f, list[1].rating, 0.01f)
	}

	@Test
	fun kitsuJoinsIncludedMangaAndFollowsLinksNext() = runTest {
		var calls = 0
		val client = mockClient { url ->
			calls++
			if (!url.contains("page=2")) {
				200 to """
					{
					  "data": [
					    {
					      "id": "7001",
					      "type": "libraryEntries",
					      "attributes": { "status": "current", "progress": 142, "ratingTwenty": 18 },
					      "relationships": { "manga": { "data": { "type": "manga", "id": "55001" } } }
					    }
					  ],
					  "included": [
					    {
					      "id": "55001",
					      "type": "manga",
					      "attributes": {
					        "canonicalTitle": "Dandadan",
					        "slug": "dandadan",
					        "titles": { "en": "Dandadan", "ja_jp": "ダンダダン" },
					        "posterImage": { "medium": "https://kitsu/dandadan.jpg" }
					      }
					    }
					  ],
					  "links": { "next": "https://kitsu.app/api/edge/library-entries?page=2" }
					}
				""".trimIndent()
			} else {
				200 to """
					{
					  "data": [
					    {
					      "id": "7002",
					      "type": "libraryEntries",
					      "attributes": { "status": "planned", "progress": 0, "ratingTwenty": null },
					      "relationships": { "manga": { "data": { "type": "manga", "id": "55002" } } }
					    }
					  ],
					  "included": [
					    {
					      "id": "55002",
					      "type": "manga",
					      "attributes": {
					        "canonicalTitle": "Sakamoto Days",
					        "slug": "sakamoto-days",
					        "titles": { "en": "Sakamoto Days" },
					        "posterImage": { "small": "https://kitsu/sakamoto.jpg" }
					      }
					    }
					  ],
					  "links": {}
					}
				""".trimIndent()
			}
		}
		val list = KitsuRepository.fetchUserListWithClient(client, userId = 99L)
		assertEquals(2, calls)
		assertEquals(2, list.size)
		assertEquals("Dandadan", list[0].title)
		assertEquals(142, list[0].chaptersRead)
		assertEquals(0.9f, list[0].rating, 0.01f)
		assertEquals("https://kitsu.app/manga/dandadan", list[0].externalUrl)
		assertEquals(ScrobblingStatus.PLANNED, list[1].status)
	}

	@Test(expected = IOException::class)
	fun kitsuPropagatesApiErrors() = runTest {
		val client = mockClient {
			200 to """{"errors":[{"title":"Rate limit exceeded","detail":"Too many requests"}]}"""
		}
		KitsuRepository.fetchUserListWithClient(client, userId = 1L)
	}

	@Test
	fun shikimoriFetchesUserRatesAndBatchEnrichesMangaMetadata() = runTest {
		val seenUrls = ArrayList<String>()
		val client = mockClient { url ->
			seenUrls.add(url)
			if (url.contains("/api/v2/user_rates")) {
				200 to """
					[
					  { "id": 801, "target_id": 126287, "status": "watching", "chapters": 118, "score": 9 },
					  { "id": 802, "target_id": 2, "status": "completed", "chapters": 375, "score": 10 }
					]
				""".trimIndent()
			} else {
				200 to """
					[
					  {
					    "id": 126287,
					    "name": "Sousou no Frieren",
					    "russian": "Провожающая в последний путь Фрирен",
					    "image": { "preview": "/system/mangas/preview/126287.jpg" },
					    "url": "/mangas/126287-sousou-no-frieren"
					  },
					  {
					    "id": 2,
					    "name": "Berserk",
					    "russian": "Берсерк",
					    "image": { "preview": "/system/mangas/preview/2.jpg" },
					    "url": "/mangas/2-berserk"
					  }
					]
				""".trimIndent()
			}
		}
		val list = ShikimoriRepository.fetchUserListWithClient(client, userId = 77L)
		assertEquals(2, seenUrls.size)
		assertTrue(seenUrls[1].contains("ids=126287%2C2") || seenUrls[1].contains("ids=126287,2"))
		assertEquals(2, list.size)
		assertEquals("Sousou no Frieren", list[0].title)
		assertEquals(ScrobblingStatus.READING, list[0].status)
		assertEquals("https://shikimori.one/system/mangas/preview/126287.jpg", list[0].coverUrl)
		assertEquals(ScrobblingStatus.COMPLETED, list[1].status)
		assertEquals(1.0f, list[1].rating, 0.01f)
	}
}
