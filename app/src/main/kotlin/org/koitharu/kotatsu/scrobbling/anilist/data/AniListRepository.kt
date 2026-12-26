package org.koitharu.kotatsu.scrobbling.anilist.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.exception.GraphQLException
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSON
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.parsers.util.toIntUp
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerLibraryEntry
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

private const val REDIRECT_URI = "kotatsu://anilist-auth"
private const val BASE_URL = "https://anilist.co/api/v2/"
private const val ENDPOINT = "https://graphql.anilist.co"
private const val MANGA_PAGE_SIZE = 10
private const val REQUEST_QUERY = "query"
private const val REQUEST_MUTATION = "mutation"
private const val KEY_SCORE_FORMAT = "score_format"

@Singleton
class AniListRepository @Inject constructor(
	@ApplicationContext context: Context,
	@ScrobblerType(ScrobblerService.ANILIST) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.ANILIST) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) : ScrobblerRepository {

	private val clientId = context.getString(R.string.anilist_clientId)
	private val clientSecret = context.getString(R.string.anilist_clientSecret)

	override val isTestSandbox: Boolean
		get() = storage.accessToken == null && settings.isTrackerTestMode

	override val oauthUrl: String
		get() = "${BASE_URL}oauth/authorize?client_id=$clientId&" +
			"redirect_uri=${REDIRECT_URI}&response_type=code"

	override val isAuthorized: Boolean
		get() = storage.accessToken != null || settings.isTrackerTestMode

	private val shrinkRegex = Regex("\\t+")

	override suspend fun authorize(code: String?) {
		val body = FormBody.Builder()
		body.add("client_id", clientId)
		body.add("client_secret", clientSecret)
		if (code != null) {
			body.add("grant_type", "authorization_code")
			body.add("redirect_uri", REDIRECT_URI)
			body.add("code", code)
		} else {
			body.add("grant_type", "refresh_token")
			body.add("refresh_token", checkNotNull(storage.refreshToken))
		}
		val request = Request.Builder()
			.post(body.build())
			.url("${BASE_URL}oauth/token")
		val response = okHttp.newCall(request.build()).await().parseJson()
		storage.accessToken = response.getString("access_token")
		storage.refreshToken = response.getString("refresh_token")
	}

	override suspend fun loadUser(): ScrobblerUser {
		if (isTestSandbox) return TEST_MODE_USER
		val response = doRequest(
			REQUEST_QUERY,
			"""
			AniChartUser {
				user {
					id
					name
					avatar {
						medium
					}
					mediaListOptions {
						scoreFormat
					}
				}
			}
		""",
		)
		val jo = response.getJSONObject("data").getJSONObject("AniChartUser").getJSONObject("user")
		storage[KEY_SCORE_FORMAT] = jo.getJSONObject("mediaListOptions").getString("scoreFormat")
		return AniListUser(jo).also { storage.user = it }
	}

	override val cachedUser: ScrobblerUser?
		get() {
			return storage.user ?: if (isTestSandbox) TEST_MODE_USER else null
		}

	override suspend fun unregister(mangaId: Long) {
		return db.getScrobblingDao().delete(ScrobblerService.ANILIST.id, mangaId)
	}

	override fun logout() {
		storage.clear()
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		val page = (offset / MANGA_PAGE_SIZE.toFloat()).toIntUp() + 1
		val response = doRequest(
			REQUEST_QUERY,
			"""
			Page(page: $page, perPage: ${MANGA_PAGE_SIZE}) {
				media(type: MANGA, sort: SEARCH_MATCH, search: ${JSONObject.quote(query)}) {
					id
					idMal
					format
					popularity
					title {
						userPreferred
						romaji
						english
						native
					}
					synonyms
					coverImage {
						medium
					}
					siteUrl
				}
			}
		""",
		)
		val data = response.getJSONObject("data").getJSONObject("Page").getJSONArray("media")
		return data.mapJSON { ScrobblerManga(it, query) }
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.ANILIST.id, mangaId)
			if (existing != null) return
			val syntheticId = -(kotlin.math.abs(scrobblerMangaId.toInt()).coerceAtLeast(1))
			db.getScrobblingDao().upsert(
				ScrobblingEntity(
					scrobbler = ScrobblerService.ANILIST.id,
					id = syntheticId,
					mangaId = mangaId,
					targetId = scrobblerMangaId,
					status = "CURRENT",
					chapter = 0,
					comment = null,
					rating = 0f,
				),
			)
			return
		}
		val response = doRequest(
			REQUEST_MUTATION,
			"""
				SaveMediaListEntry(mediaId: $scrobblerMangaId) {
					id
					mediaId
					status
					notes
					score
					progress
				}
			""",
		)
		saveRate(response.getJSONObject("data").getJSONObject("SaveMediaListEntry"), mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.ANILIST.id, mangaId) ?: return
			db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
			return
		}
		val response = doRequest(
			REQUEST_MUTATION,
			"""
				SaveMediaListEntry(id: $rateId, progress: $chapter) {
					id
					mediaId
					status
					notes
					score
					progress
				}
			""",
		)
		saveRate(response.getJSONObject("data").getJSONObject("SaveMediaListEntry"), mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, rating: Float, status: String?, comment: String?) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.ANILIST.id, mangaId) ?: return
			db.getScrobblingDao().upsert(
				existing.copy(
					rating = rating.coerceIn(0f, 1f),
					status = status ?: existing.status,
					comment = comment ?: existing.comment,
				),
			)
			return
		}
		val scoreRaw = (rating * 100f).roundToInt()
		val statusString = status?.let { ", status: $it" }.orEmpty()
		val notesString = comment?.let { ", notes: ${JSONObject.quote(it)}" }.orEmpty()
		val response = doRequest(
			REQUEST_MUTATION,
			"""
				SaveMediaListEntry(id: $rateId, scoreRaw: $scoreRaw$statusString$notesString) {
					id
					mediaId
					status
					notes
					score
					progress
				}
			""",
		)
		saveRate(response.getJSONObject("data").getJSONObject("SaveMediaListEntry"), mangaId)
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val response = doRequest(
			REQUEST_QUERY,
			"""
			Media(id: $id) {
				id
				title {
					userPreferred
				}
				coverImage {
					large
				}
				description
				siteUrl
			}
			""",
		)
		return ScrobblerMangaInfo(response.getJSONObject("data").getJSONObject("Media"))
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		if (isTestSandbox) {
			return fetchUserListWithClient(okHttp, TEST_PUBLIC_USER_ID, ScoreFormat.POINT_10)
		}
		val userId = (cachedUser ?: loadUser()).id
		val scoreFormat = ScoreFormat.of(storage[KEY_SCORE_FORMAT])
		return fetchUserListWithClient(okHttp, userId, scoreFormat)
	}

	private suspend fun saveRate(json: JSONObject, mangaId: Long) {
		val scoreFormat = ScoreFormat.of(storage[KEY_SCORE_FORMAT])
		val entity = ScrobblingEntity(
			scrobbler = ScrobblerService.ANILIST.id,
			id = json.getInt("id"),
			mangaId = mangaId,
			targetId = json.getLong("mediaId"),
			status = json.getString("status"),
			chapter = json.getInt("progress"),
			comment = json.getString("notes"),
			rating = scoreFormat.normalize(json.getDouble("score").toFloat()),
		)
		db.getScrobblingDao().upsert(entity)
	}

	private fun ScrobblerManga(json: JSONObject, sourceTitle: String): ScrobblerManga {
		val title = json.getJSONObject("title")
		val preferred = title.getStringOrNull("english")
			?: title.getStringOrNull("userPreferred")
			?: title.getStringOrNull("romaji")
			?: title.getString("native")
		val romaji = title.getStringOrNull("romaji")?.takeIf { !it.equals(preferred, ignoreCase = true) }
		val userPref = title.getStringOrNull("userPreferred")?.takeIf { !it.equals(preferred, ignoreCase = true) }
		val nativeTitle = title.getStringOrNull("native")?.takeIf { !it.equals(preferred, ignoreCase = true) }
		val synonymsArr = json.optJSONArray("synonyms")
		val extras = buildList {
			userPref?.let(::add)
			romaji?.let(::add)
			nativeTitle?.let(::add)
			if (synonymsArr != null) {
				for (i in 0 until synonymsArr.length()) {
					synonymsArr.optString(i)?.takeIf { it.isNotBlank() }?.let(::add)
				}
			}
		}.distinct()
		val displayAlt = romaji ?: userPref ?: nativeTitle
		val format = json.getStringOrNull("format")
		return ScrobblerManga(
			id = json.getLong("id"),
			name = preferred,
			altName = displayAlt,
			cover = json.optJSONObject("coverImage")?.getStringOrNull("medium"),
			url = json.getString("siteUrl"),
			isBestMatch = preferred.equals(sourceTitle, ignoreCase = true) ||
				extras.any { it.equals(sourceTitle, ignoreCase = true) },
			extraTitles = extras,
			isNovel = format.equals("NOVEL", ignoreCase = true),
			popularity = json.optInt("popularity", 0),
			externalIds = json.optLong("idMal", 0L).takeIf { it > 0L }?.let { malId ->
				mapOf(
					ScrobblerService.MAL to malId,
					ScrobblerService.SHIKIMORI to malId,
				)
			}.orEmpty(),
			typeLabel = format.toAnilistTypeLabel(),
		)
	}

	private fun ScrobblerMangaInfo(json: JSONObject) = ScrobblerMangaInfo(
		id = json.getLong("id"),
		name = json.getJSONObject("title").getString("userPreferred"),
		cover = json.optJSONObject("coverImage")?.getStringOrNull("large").orEmpty(),
		url = json.getString("siteUrl"),
		descriptionHtml = json.getStringOrNull("description").orEmpty(),
	)

	@Suppress("FunctionName")
	private fun AniListUser(json: JSONObject) = ScrobblerUser(
		id = json.getLong("id"),
		nickname = json.getString("name"),
		avatar = json.getJSONObject("avatar").getStringOrNull("medium"),
		service = ScrobblerService.ANILIST,
	)

	private suspend fun doRequest(type: String, payload: String): JSONObject {
		val body = JSONObject()
		body.put("query", "$type { ${payload.shrink()} }")
		val mediaType = "application/json; charset=utf-8".toMediaType()
		val requestBody = body.toString().toRequestBody(mediaType)
		val request = Request.Builder()
			.post(requestBody)
			.url(ENDPOINT)
		val json = okHttp.newCall(request.build()).await().parseJson()
		json.optJSONArray("errors")?.let {
			if (it.length() != 0) {
				throw GraphQLException(it)
			}
		}
		return json
	}

	private fun String.shrink() = replace(shrinkRegex, " ")

	private fun String?.toAnilistTypeLabel(): String? = when (this?.uppercase()) {
		"MANGA" -> "Manga"
		"NOVEL" -> "Novel"
		"LIGHT_NOVEL" -> "Light Novel"
		"ONE_SHOT" -> "One-shot"
		"MANHWA" -> "Manhwa"
		"MANHUA" -> "Manhua"
		"OEL" -> "OEL"
		null, "" -> null
		else -> this.lowercase().replace('_', ' ').replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
	}

	companion object {
		private val tabRegex = Regex("\\t+")
		private const val TEST_PUBLIC_USER_ID = 635028L
		private val TEST_MODE_USER = ScrobblerUser(
			id = TEST_PUBLIC_USER_ID,
			nickname = "Test Mode (Live AniList)",
			avatar = null,
			service = ScrobblerService.ANILIST,
		)

		internal suspend fun fetchUserListWithClient(
			okHttp: OkHttpClient,
			userId: Long,
			scoreFormat: ScoreFormat,
		): List<ScrobblerLibraryEntry> {
			val payload = """
				MediaListCollection(userId: $userId, type: MANGA) {
					lists {
						entries {
							id
							mediaId
							status
							score
							progress
							media {
								title {
									userPreferred
									romaji
									english
									native
								}
								synonyms
								coverImage {
									large
									medium
								}
								siteUrl
							}
						}
					}
				}
			""".replace(tabRegex, " ")
			val body = JSONObject().put("query", "$REQUEST_QUERY { $payload }")
			val request = Request.Builder()
				.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
				.url(ENDPOINT)
				.build()
			val json = okHttp.newCall(request).await().parseJson()
			json.optJSONArray("errors")?.let {
				if (it.length() != 0) throw GraphQLException(it)
			}
			return parseUserListResponse(json, scoreFormat)
		}

		internal fun parseUserListResponse(
			response: JSONObject,
			scoreFormat: ScoreFormat,
		): List<ScrobblerLibraryEntry> {
			val collection = response.optJSONObject("data")?.optJSONObject("MediaListCollection") ?: return emptyList()
			val lists = collection.optJSONArray("lists") ?: return emptyList()
			val seen = LinkedHashMap<Long, ScrobblerLibraryEntry>()
			for (i in 0 until lists.length()) {
				val entries = lists.optJSONObject(i)?.optJSONArray("entries") ?: continue
				for (j in 0 until entries.length()) {
					val entry = entries.optJSONObject(j) ?: continue
					val mediaId = entry.optLong("mediaId", 0L)
					if (mediaId == 0L || mediaId in seen) continue
					val media = entry.optJSONObject("media") ?: continue
					val titleObj = media.optJSONObject("title")
					val preferred = titleObj?.getStringOrNull("userPreferred")
						?: titleObj?.getStringOrNull("romaji")
						?: titleObj?.getStringOrNull("english")
						?: continue
					val alts = buildList {
						titleObj?.getStringOrNull("romaji")?.let(::add)
						titleObj?.getStringOrNull("english")?.let(::add)
						titleObj?.getStringOrNull("native")?.let(::add)
						val synonyms = media.optJSONArray("synonyms")
						if (synonyms != null) {
							for (k in 0 until synonyms.length()) {
								synonyms.optString(k)?.takeIf { it.isNotBlank() }?.let(::add)
							}
						}
					}.filter { it != preferred }.distinct()
					val coverObj = media.optJSONObject("coverImage")
					val coverUrl = coverObj?.getStringOrNull("large") ?: coverObj?.getStringOrNull("medium")
					seen[mediaId] = ScrobblerLibraryEntry(
						service = ScrobblerService.ANILIST,
						rateId = entry.optInt("id", 0),
						targetId = mediaId,
						title = preferred,
						altTitles = alts,
						coverUrl = coverUrl,
						status = parseAniListStatus(entry.getStringOrNull("status")),
						chaptersRead = entry.optInt("progress", 0),
						rating = scoreFormat.normalize(entry.optDouble("score", 0.0).toFloat()).coerceIn(0f, 1f),
						externalUrl = media.getStringOrNull("siteUrl").orEmpty(),
					)
				}
			}
			return seen.values.toList()
		}

		private fun parseAniListStatus(raw: String?): ScrobblingStatus? = when (raw) {
			"PLANNING" -> ScrobblingStatus.PLANNED
			"CURRENT" -> ScrobblingStatus.READING
			"REPEATING" -> ScrobblingStatus.RE_READING
			"COMPLETED" -> ScrobblingStatus.COMPLETED
			"PAUSED" -> ScrobblingStatus.ON_HOLD
			"DROPPED" -> ScrobblingStatus.DROPPED
			else -> null
		}
	}
}
