package org.koitharu.kotatsu.scrobbling.mal.data

import android.content.Context
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSONNotNull
import org.koitharu.kotatsu.parsers.util.parseJson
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
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

private const val REDIRECT_URI = "kotatsu://mal-auth"
private const val BASE_WEB_URL = "https://myanimelist.net"
private const val BASE_API_URL = "https://api.myanimelist.net/v2"
private const val MAX_LIST_PAGES = 20

@Singleton
class MALRepository @Inject constructor(
	@ApplicationContext context: Context,
	@ScrobblerType(ScrobblerService.MAL) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.MAL) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) : ScrobblerRepository {

	private val clientId = context.getString(R.string.mal_clientId)
	private val codeVerifier: String by lazy(::generateCodeVerifier)

	override val isTestSandbox: Boolean
		get() = storage.accessToken == null && settings.isTrackerTestMode

	override val oauthUrl: String
		get() = "$BASE_WEB_URL/v1/oauth2/authorize?" +
			"response_type=code" +
			"&client_id=$clientId" +
			"&redirect_uri=$REDIRECT_URI" +
			"&code_challenge=$codeVerifier" +
			"&code_challenge_method=plain"

	override val isAuthorized: Boolean
		get() = storage.accessToken != null || settings.isTrackerTestMode

	override val cachedUser: ScrobblerUser?
		get() {
			return storage.user ?: if (isTestSandbox) TEST_MODE_USER else null
		}

	override suspend fun authorize(code: String?) {
		val body = FormBody.Builder()
			.add("client_id", clientId)
		if (code != null) {
			body.add("grant_type", "authorization_code")
			body.add("code", code)
			body.add("redirect_uri", REDIRECT_URI)
			body.add("code_verifier", codeVerifier)
		} else {
			body.add("grant_type", "refresh_token")
			body.add("refresh_token", checkNotNull(storage.refreshToken) { "Missing MAL refresh token" })
		}
		val request = Request.Builder()
			.post(body.build())
			.url("${BASE_WEB_URL}/v1/oauth2/token")

		val response = okHttp.newCall(request.build()).await().parseJson()
		storage.accessToken = response.getString("access_token")
		storage.refreshToken = response.getString("refresh_token")
	}

	override suspend fun loadUser(): ScrobblerUser {
		if (isTestSandbox) return TEST_MODE_USER
		val request = Request.Builder()
			.get()
			.url("${BASE_API_URL}/users/@me")
		val response = okHttp.newCall(request.build()).await().parseJson()
		return MALUser(response).also { storage.user = it }
	}

	override suspend fun unregister(mangaId: Long) {
		return db.getScrobblingDao().delete(ScrobblerService.MAL.id, mangaId)
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addQueryParameter("offset", offset.toString())
			.addQueryParameter("limit", "20")
			.addQueryParameter("nsfw", "true")
			.addQueryParameter("fields", "alternative_titles,main_picture,media_type,num_list_users")
			// WARNING! MAL API throws a 400 when the query is over 64 characters
			.addQueryParameter("q", query.take(64))
			.build()
		val request = Request.Builder().url(url).get().build()
		val response = okHttp.newCall(request).await().parseJson()
		check(response.has("data")) { "Invalid response: \"$response\"" }
		val data = response.getJSONArray("data")
		return data.mapJSONNotNull { jsonToManga(it, query) }
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(id.toString())
			.addQueryParameter("fields", "synopsis")
			.build()
		val request = Request.Builder().url(url)
		val response = okHttp.newCall(request.build()).await().parseJson()
		return ScrobblerMangaInfo(response)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.MAL.id, mangaId)
			if (existing != null) return
			val syntheticId = -(kotlin.math.abs(scrobblerMangaId.toInt()).coerceAtLeast(1))
			db.getScrobblingDao().upsert(
				ScrobblingEntity(
					scrobbler = ScrobblerService.MAL.id,
					id = syntheticId,
					mangaId = mangaId,
					targetId = scrobblerMangaId,
					status = "reading",
					chapter = 0,
					comment = null,
					rating = 0f,
				),
			)
			return
		}
		findExistingRate(scrobblerMangaId)?.let { existing ->
			saveRate(existing, mangaId, scrobblerMangaId)
			return
		}
		val body = FormBody.Builder()
			.add("status", "reading")
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(scrobblerMangaId.toString())
			.addPathSegment("my_list_status")
			.build()
		val request = Request.Builder()
			.url(url)
			.patch(body.build())
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId, scrobblerMangaId)
	}

	private suspend fun findExistingRate(scrobblerMangaId: Long): JSONObject? {
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(scrobblerMangaId.toString())
			.addQueryParameter("fields", "my_list_status")
			.build()
		val response = runCatching {
			okHttp.newCall(Request.Builder().url(url).get().build()).await().parseJson()
		}.getOrNull() ?: return null
		val status = response.optJSONObject("my_list_status") ?: return null
		return status.takeIf { it.has("status") }
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		val username = if (isTestSandbox) TEST_PUBLIC_USERNAME else "@me"
		return fetchUserListWithClient(okHttp, username)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.MAL.id, mangaId) ?: return
			db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
			return
		}
		val body = FormBody.Builder()
			.add("num_chapters_read", chapter.toString())
		val url = BASE_API_URL.toHttpUrl().newBuilder()
			.addPathSegment("manga")
			.addPathSegment(rateId.toString())
			.addPathSegment("my_list_status")
			.build()
		val request = Request.Builder()
			.url(url)
			.patch(body.build())
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId, rateId.toLong())
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, rating: Float, status: String?, comment: String?) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.MAL.id, mangaId) ?: return
			db.getScrobblingDao().upsert(
				existing.copy(
					rating = (rating / 10f).coerceIn(0f, 1f),
					status = status ?: existing.status,
					comment = comment ?: existing.comment,
				),
			)
			return
		}
		val request = buildUpdateRateRequest(rateId, rating, status, comment)
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId, rateId.toLong())
	}

	private suspend fun saveRate(json: JSONObject, mangaId: Long, scrobblerMangaId: Long) {
		val entity = parseRateEntity(json, mangaId, scrobblerMangaId)
		db.getScrobblingDao().upsert(entity)
	}

	override fun logout() {
		storage.clear()
	}

	private fun jsonToManga(json: JSONObject, sourceTitle: String): ScrobblerManga {
		val node = json.getJSONObject("node")
		val title = node.getString("title")
		val altObj = node.optJSONObject("alternative_titles")
		val enTitle = altObj?.getStringOrNull("en")?.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
		val jaTitle = altObj?.getStringOrNull("ja")?.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
		val synonymsArr = altObj?.optJSONArray("synonyms")
		val extras = buildList {
			enTitle?.let(::add)
			jaTitle?.let(::add)
			if (synonymsArr != null) {
				for (i in 0 until synonymsArr.length()) {
					synonymsArr.optString(i)?.takeIf { it.isNotBlank() }?.let(::add)
				}
			}
		}.distinct()
		val altName = enTitle ?: extras.firstOrNull { it != jaTitle } ?: jaTitle
		val mediaType = node.getStringOrNull("media_type")?.lowercase()
		return ScrobblerManga(
			id = node.getLong("id"),
			name = title,
			altName = altName,
			cover = node.optJSONObject("main_picture")?.getStringOrNull("large")
				?: node.optJSONObject("main_picture")?.getStringOrNull("medium"),
			url = "$BASE_WEB_URL/manga/${node.getLong("id")}",
			isBestMatch = title.equals(sourceTitle, ignoreCase = true) ||
				extras.any { it.equals(sourceTitle, ignoreCase = true) },
			extraTitles = extras,
			isNovel = mediaType == "novel" || mediaType == "light_novel",
			popularity = node.optInt("num_list_users", 0),
			externalIds = mapOf(ScrobblerService.SHIKIMORI to node.getLong("id")),
		)
	}

	private fun ScrobblerMangaInfo(json: JSONObject) = ScrobblerMangaInfo(
		id = json.getLong("id"),
		name = json.getString("title"),
		cover = json.optJSONObject("main_picture")?.getStringOrNull("large")
			?: json.optJSONObject("main_picture")?.getStringOrNull("medium").orEmpty(),
		url = "$BASE_WEB_URL/manga/${json.getLong("id")}",
		descriptionHtml = json.getStringOrNull("synopsis").orEmpty(),
	)

	@Suppress("FunctionName")
	private fun MALUser(json: JSONObject) = ScrobblerUser(
		id = json.getLong("id"),
		nickname = json.getString("name"),
		avatar = json.getStringOrNull("picture"),
		service = ScrobblerService.MAL,
	)

	private fun generateCodeVerifier(): String {
		val codeVerifier = ByteArray(50)
		SecureRandom().nextBytes(codeVerifier)
		return Base64.encodeToString(codeVerifier, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
	}

	companion object {
		const val STATUS_REREADING = "rereading"
		private const val TEST_PUBLIC_USERNAME = "Xinil"
		private val TEST_MODE_USER = ScrobblerUser(
			id = 1L,
			nickname = "Test Mode (Live MAL)",
			avatar = null,
			service = ScrobblerService.MAL,
		)

		internal fun buildUpdateRateRequest(
			rateId: Int,
			rating: Float,
			status: String?,
			comment: String?,
		): Request {
			val body = FormBody.Builder()
			when (status) {
				STATUS_REREADING -> {
					body.add("status", "reading")
					body.add("is_rereading", "true")
				}
				null -> Unit
				else -> {
					body.add("status", status)
					body.add("is_rereading", "false")
				}
			}
			body.add("score", rating.roundToInt().coerceIn(0, 10).toString())
			if (comment != null) {
				body.add("comments", comment)
			}
			val url = BASE_API_URL.toHttpUrl().newBuilder()
				.addPathSegment("manga")
				.addPathSegment(rateId.toString())
				.addPathSegment("my_list_status")
				.build()
			return Request.Builder()
				.url(url)
				.patch(body.build())
				.build()
		}

		internal fun parseRateEntity(
			json: JSONObject,
			mangaId: Long,
			scrobblerMangaId: Long,
		): ScrobblingEntity {
			val rawStatus = json.getString("status")
			val effectiveStatus = if (rawStatus == "reading" && json.optBoolean("is_rereading", false)) {
				STATUS_REREADING
			} else {
				rawStatus
			}
			return ScrobblingEntity(
				scrobbler = ScrobblerService.MAL.id,
				id = scrobblerMangaId.toInt(),
				mangaId = mangaId,
				targetId = scrobblerMangaId,
				status = effectiveStatus,
				chapter = json.optInt("num_chapters_read", 0),
				comment = json.getStringOrNull("comments"),
				rating = (json.optDouble("score", 0.0).toFloat() / 10f).coerceIn(0f, 1f),
			)
		}

		internal suspend fun fetchUserListWithClient(
			okHttp: OkHttpClient,
			username: String = "@me",
		): List<ScrobblerLibraryEntry> {
			val result = ArrayList<ScrobblerLibraryEntry>()
			var nextUrl: String? = BASE_API_URL.toHttpUrl().newBuilder()
				.addPathSegment("users")
				.addPathSegment(username)
				.addPathSegment("mangalist")
				.addQueryParameter("fields", "list_status,alternative_titles,main_picture")
				.addQueryParameter("limit", if (username == "@me") "500" else "60")
				.addQueryParameter("nsfw", "true")
				.build()
				.toString()
			var pages = 0
			val maxPages = if (username == "@me") MAX_LIST_PAGES else 1
			while (nextUrl != null && pages < maxPages) {
				pages++
				val request = Request.Builder().url(nextUrl).get().build()
				val response = okHttp.newCall(request).await().parseJson()
				result.addAll(parseUserListPage(response))
				nextUrl = response.optJSONObject("paging")?.getStringOrNull("next")
			}
			return result.distinctBy { it.targetId }
		}

		internal fun parseUserListPage(response: JSONObject): List<ScrobblerLibraryEntry> {
			val data = response.optJSONArray("data") ?: return emptyList()
			val out = ArrayList<ScrobblerLibraryEntry>(data.length())
			for (i in 0 until data.length()) {
				val item = data.optJSONObject(i) ?: continue
				val node = item.optJSONObject("node") ?: continue
				val id = node.optLong("id", 0L)
				val title = node.getStringOrNull("title") ?: continue
				if (id == 0L) continue
				val listStatus = item.optJSONObject("list_status")
				val altObj = node.optJSONObject("alternative_titles")
				val alts = buildList {
					altObj?.getStringOrNull("en")?.takeIf { it.isNotBlank() }?.let(::add)
					altObj?.getStringOrNull("ja")?.takeIf { it.isNotBlank() }?.let(::add)
					val synonyms = altObj?.optJSONArray("synonyms")
					if (synonyms != null) {
						for (k in 0 until synonyms.length()) {
							synonyms.optString(k)?.takeIf { it.isNotBlank() }?.let(::add)
						}
					}
				}.filter { it != title }.distinct()
				val picture = node.optJSONObject("main_picture")
				val cover = picture?.getStringOrNull("large") ?: picture?.getStringOrNull("medium")
				val isRereading = listStatus?.optBoolean("is_rereading", false) == true
				out.add(
					ScrobblerLibraryEntry(
						service = ScrobblerService.MAL,
						rateId = id.toInt(),
						targetId = id,
						title = title,
						altTitles = alts,
						coverUrl = cover,
						status = parseMalStatus(listStatus?.getStringOrNull("status"), isRereading),
						chaptersRead = listStatus?.optInt("num_chapters_read", 0) ?: 0,
						rating = ((listStatus?.optDouble("score", 0.0)?.toFloat() ?: 0f) / 10f).coerceIn(0f, 1f),
						externalUrl = "$BASE_WEB_URL/manga/$id",
					),
				)
			}
			return out
		}

		private fun parseMalStatus(raw: String?, isRereading: Boolean): ScrobblingStatus? = when (raw) {
			"plan_to_read" -> ScrobblingStatus.PLANNED
			"reading" -> if (isRereading) ScrobblingStatus.RE_READING else ScrobblingStatus.READING
			"completed" -> ScrobblingStatus.COMPLETED
			"on_hold" -> ScrobblingStatus.ON_HOLD
			"dropped" -> ScrobblingStatus.DROPPED
			else -> null
		}
	}
}
