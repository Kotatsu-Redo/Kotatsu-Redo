package org.koitharu.kotatsu.scrobbling.shikimori.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.toRequestBody
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSON
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.parsers.util.parseJsonArray
import org.koitharu.kotatsu.parsers.util.toAbsoluteUrl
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
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private const val DOMAIN = "shikimori.one"
private const val GRAPHQL_URL = "https://shikimori.io/api/graphql"
private const val REDIRECT_URI = "kotatsu://shikimori-auth"
private const val BASE_URL = "https://$DOMAIN/"
private const val MANGA_PAGE_SIZE = 10
private const val USER_RATES_PAGE_LIMIT = 1000
private const val MANGA_BATCH_SIZE = 50
private const val MAX_LIST_PAGES = 20

@Singleton
class ShikimoriRepository @Inject constructor(
	@ApplicationContext context: Context,
	@ScrobblerType(ScrobblerService.SHIKIMORI) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.SHIKIMORI) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) : ScrobblerRepository {

	private val clientId = context.getString(R.string.shikimori_clientId)
	private val clientSecret = context.getString(R.string.shikimori_clientSecret)

	override val isTestSandbox: Boolean
		get() = storage.accessToken == null && settings.isTrackerTestMode

	override val oauthUrl: String
		get() = "${BASE_URL}oauth/authorize?client_id=$clientId&" +
			"redirect_uri=$REDIRECT_URI&response_type=code&scope="

	override val isAuthorized: Boolean
		get() = storage.accessToken != null || settings.isTrackerTestMode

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
		val request = Request.Builder()
			.get()
			.url("${BASE_URL}api/users/whoami")
		val response = okHttp.newCall(request.build()).await().parseJson()
		return ShikimoriUser(response).also { storage.user = it }
	}

	override val cachedUser: ScrobblerUser?
		get() {
			return storage.user ?: if (isTestSandbox) TEST_MODE_USER else null
		}

	override suspend fun unregister(mangaId: Long) {
		return db.getScrobblingDao().delete(ScrobblerService.SHIKIMORI.id, mangaId)
	}

	override fun logout() {
		storage.clear()
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		val page = offset / MANGA_PAGE_SIZE
		val pageOffset = offset % MANGA_PAGE_SIZE
		val gqlResult = try {
			findMangaGraphQl(query, page + 1)
		} catch (e: org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions) {
			throw e
		} catch (e: kotlinx.coroutines.CancellationException) {
			throw e
		} catch (_: Exception) {
			null
		}
		if (gqlResult != null) {
			return if (pageOffset != 0) gqlResult.drop(pageOffset) else gqlResult
		}
		val url = BASE_URL.toHttpUrl().newBuilder()
			.addPathSegment("api")
			.addPathSegment("mangas")
			.addEncodedQueryParameter("page", (page + 1).toString())
			.addEncodedQueryParameter("limit", MANGA_PAGE_SIZE.toString())
			.addEncodedQueryParameter("censored", false.toString())
			.addQueryParameter("search", query)
			.build()
		val request = Request.Builder().url(url).get().build()
		val response = okHttp.newCall(request).await().parseJsonArray()
		val list = response.mapJSON { ScrobblerManga(it, query) }
		return if (pageOffset != 0) list.drop(pageOffset) else list
	}

	private suspend fun findMangaGraphQl(query: String, page: Int): List<ScrobblerManga> {
		val gql = """
			{
				mangas(search: ${JSONObject.quote(query)}, page: $page, limit: $MANGA_PAGE_SIZE, censored: false) {
					id
					name
					english
					japanese
					russian
					synonyms
					kind
					score
					url
					poster { previewUrl mainUrl }
				}
			}
		""".trimIndent()
		val payload = JSONObject().put("query", gql)
		val request = Request.Builder()
			.url(GRAPHQL_URL)
			.post(payload.toRequestBody())
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		val arr = response.optJSONObject("data")?.optJSONArray("mangas") ?: return emptyList()
		val isCyrillicContext = Locale.getDefault().language in CYRILLIC_LOCALES ||
			query.any { Character.UnicodeBlock.of(it) == Character.UnicodeBlock.CYRILLIC }
		val out = ArrayList<ScrobblerManga>(arr.length())
		for (i in 0 until arr.length()) {
			val obj = arr.optJSONObject(i) ?: continue
			val id = obj.getStringOrNull("id")?.toLongOrNull() ?: continue
			val name = obj.getStringOrNull("name") ?: continue
			val english = obj.getStringOrNull("english")?.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
			val japanese = obj.getStringOrNull("japanese")?.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
			val russian = obj.getStringOrNull("russian")?.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
			val synonymsArr = obj.optJSONArray("synonyms")
			val extras = buildList {
				english?.let(::add)
				japanese?.let(::add)
				russian?.let(::add)
				if (synonymsArr != null) {
					for (j in 0 until synonymsArr.length()) {
						synonymsArr.optString(j)?.takeIf { it.isNotBlank() }?.let(::add)
					}
				}
			}.distinct()
			val displayAlt = english ?: if (isCyrillicContext) russian else null
			val poster = obj.optJSONObject("poster")
			val cover = poster?.getStringOrNull("previewUrl") ?: poster?.getStringOrNull("mainUrl")
			val kind = obj.getStringOrNull("kind")?.lowercase()
			val score = obj.optDouble("score", 0.0).takeIf { !it.isNaN() } ?: 0.0
			out.add(
				ScrobblerManga(
					id = id,
					name = name,
					altName = displayAlt,
					cover = cover,
					url = obj.getStringOrNull("url") ?: "${BASE_URL}mangas/$id",
					isBestMatch = name.equals(query, ignoreCase = true) ||
						extras.any { it.equals(query, ignoreCase = true) },
					extraTitles = extras,
					isNovel = kind == "novel" || kind == "light_novel",
					popularity = (score * 100.0).toInt(),
					externalIds = mapOf(ScrobblerService.MAL to id),
				),
			)
		}
		return out
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.SHIKIMORI.id, mangaId)
			if (existing != null) return
			val syntheticId = -(kotlin.math.abs(scrobblerMangaId.toInt()).coerceAtLeast(1))
			db.getScrobblingDao().upsert(
				ScrobblingEntity(
					scrobbler = ScrobblerService.SHIKIMORI.id,
					id = syntheticId,
					mangaId = mangaId,
					targetId = scrobblerMangaId,
					status = "watching",
					chapter = 0,
					comment = null,
					rating = 0f,
				),
			)
			return
		}
		val user = cachedUser ?: loadUser()
		val payload = JSONObject()
		payload.put(
			"user_rate",
			JSONObject().apply {
				put("target_id", scrobblerMangaId)
				put("target_type", "Manga")
				put("user_id", user.id)
			},
		)
		val url = BASE_URL.toHttpUrl().newBuilder()
			.addPathSegment("api")
			.addPathSegment("v2")
			.addPathSegment("user_rates")
			.build()
		val request = Request.Builder().url(url).post(payload.toRequestBody()).build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.SHIKIMORI.id, mangaId) ?: return
			db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
			return
		}
		val payload = JSONObject()
		payload.put(
			"user_rate",
			JSONObject().apply {
				put("chapters", chapter)
			},
		)
		val url = BASE_URL.toHttpUrl().newBuilder()
			.addPathSegment("api")
			.addPathSegment("v2")
			.addPathSegment("user_rates")
			.addPathSegment(rateId.toString())
			.build()
		val request = Request.Builder().url(url).patch(payload.toRequestBody()).build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, rating: Float, status: String?, comment: String?) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.SHIKIMORI.id, mangaId) ?: return
			db.getScrobblingDao().upsert(
				existing.copy(
					rating = (rating / 10f).coerceIn(0f, 1f),
					status = status ?: existing.status,
					comment = comment ?: existing.comment,
				),
			)
			return
		}
		val payload = JSONObject()
		payload.put(
			"user_rate",
			JSONObject().apply {
				put("score", rating.toString())
				if (comment != null) {
					put("text", comment)
				}
				if (status != null) {
					put("status", status)
				}
			},
		)
		val url = BASE_URL.toHttpUrl().newBuilder()
			.addPathSegment("api")
			.addPathSegment("v2")
			.addPathSegment("user_rates")
			.addPathSegment(rateId.toString())
			.build()
		val request = Request.Builder().url(url).patch(payload.toRequestBody()).build()
		val response = okHttp.newCall(request).await().parseJson()
		saveRate(response, mangaId)
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val request = Request.Builder()
			.get()
			.url("${BASE_URL}api/mangas/$id")
		val response = okHttp.newCall(request.build()).await().parseJson()
		return ScrobblerMangaInfo(response)
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		if (isTestSandbox) {
			return fetchUserListWithClient(okHttp, TEST_PUBLIC_USER_ID)
		}
		val userId = (cachedUser ?: loadUser()).id
		return fetchUserListWithClient(okHttp, userId)
	}

	private suspend fun saveRate(json: JSONObject, mangaId: Long) {
		val entity = ScrobblingEntity(
			scrobbler = ScrobblerService.SHIKIMORI.id,
			id = json.getInt("id"),
			mangaId = mangaId,
			targetId = json.getLong("target_id"),
			status = json.getString("status"),
			chapter = json.getInt("chapters"),
			comment = json.getString("text"),
			rating = (json.getDouble("score").toFloat() / 10f).coerceIn(0f, 1f),
		)
		db.getScrobblingDao().upsert(entity)
	}

	private fun ScrobblerManga(json: JSONObject, sourceTitle: String): ScrobblerManga {
		val name = json.getString("name")
		val russian = json.getStringOrNull("russian")?.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
		val showRussian = russian != null && (
			Locale.getDefault().language in CYRILLIC_LOCALES ||
				sourceTitle.any { Character.UnicodeBlock.of(it) == Character.UnicodeBlock.CYRILLIC }
			)
		return ScrobblerManga(
			id = json.getLong("id"),
			name = name,
			altName = if (showRussian) russian else null,
			cover = json.getJSONObject("image").getString("preview").toAbsoluteUrl(DOMAIN),
			url = json.getString("url").toAbsoluteUrl(DOMAIN),
			isBestMatch = sourceTitle.equals(name, ignoreCase = true)
				|| russian?.equals(sourceTitle, ignoreCase = true) == true,
		)
	}

	private fun ScrobblerMangaInfo(json: JSONObject) = ScrobblerMangaInfo(
		id = json.getLong("id"),
		name = json.getString("name"),
		cover = json.optJSONObject("image")?.getStringOrNull("preview")?.toAbsoluteUrl(DOMAIN).orEmpty(),
		url = json.getString("url").toAbsoluteUrl(DOMAIN),
		descriptionHtml = json.getStringOrNull("description_html").orEmpty(),
	)

	@Suppress("FunctionName")
	private fun ShikimoriUser(json: JSONObject) = ScrobblerUser(
		id = json.getLong("id"),
		nickname = json.getString("nickname"),
		avatar = json.getStringOrNull("avatar"),
		service = ScrobblerService.SHIKIMORI,
	)

	companion object {
		private val CYRILLIC_LOCALES = setOf("ru", "uk", "be", "kk", "bg", "sr", "mk")
		private const val TEST_PUBLIC_USER_ID = 1L
		private val TEST_MODE_USER = ScrobblerUser(
			id = TEST_PUBLIC_USER_ID,
			nickname = "Test Mode (Live Shikimori)",
			avatar = null,
			service = ScrobblerService.SHIKIMORI,
		)

		internal suspend fun fetchUserListWithClient(
			okHttp: OkHttpClient,
			userId: Long,
		): List<ScrobblerLibraryEntry> {
			val rawRates = ArrayList<JSONObject>()
			var page = 1
			while (page <= MAX_LIST_PAGES) {
				val url = BASE_URL.toHttpUrl().newBuilder()
					.addPathSegment("api")
					.addPathSegment("v2")
					.addPathSegment("user_rates")
					.addQueryParameter("user_id", userId.toString())
					.addQueryParameter("target_type", "Manga")
					.addQueryParameter("limit", USER_RATES_PAGE_LIMIT.toString())
					.addQueryParameter("page", page.toString())
					.build()
				val arr = okHttp.newCall(Request.Builder().url(url).get().build()).await().parseJsonArray()
				for (i in 0 until arr.length()) {
					arr.optJSONObject(i)?.let(rawRates::add)
				}
				if (arr.length() < USER_RATES_PAGE_LIMIT) break
				page++
			}
			if (rawRates.isEmpty()) return emptyList()
			val ids = rawRates.mapNotNull { it.optLong("target_id", 0L).takeIf { id -> id != 0L } }.distinct()
			val metadataById = HashMap<Long, JSONObject>(ids.size)
			for (chunk in ids.chunked(MANGA_BATCH_SIZE)) {
				val url = BASE_URL.toHttpUrl().newBuilder()
					.addPathSegment("api")
					.addPathSegment("mangas")
					.addQueryParameter("ids", chunk.joinToString(","))
					.addQueryParameter("limit", chunk.size.toString())
					.addQueryParameter("censored", "false")
					.build()
				val arr = okHttp.newCall(Request.Builder().url(url).get().build()).await().parseJsonArray()
				for (i in 0 until arr.length()) {
					val obj = arr.optJSONObject(i) ?: continue
					val id = obj.optLong("id", 0L)
					if (id != 0L) metadataById[id] = obj
				}
			}
			return combineUserRates(rawRates, metadataById)
		}

		internal fun combineUserRates(
			rawRates: List<JSONObject>,
			metadataById: Map<Long, JSONObject>,
		): List<ScrobblerLibraryEntry> {
			val out = ArrayList<ScrobblerLibraryEntry>(rawRates.size)
			val seen = HashSet<Long>(rawRates.size)
			for (rate in rawRates) {
				val targetId = rate.optLong("target_id", 0L)
				if (targetId == 0L || !seen.add(targetId)) continue
				val meta = metadataById[targetId] ?: continue
				val name = meta.getStringOrNull("name") ?: continue
				val russian = meta.getStringOrNull("russian")?.takeIf { it.isNotBlank() && it != name }
				val cover = meta.optJSONObject("image")?.getStringOrNull("preview")?.toAbsoluteUrl(DOMAIN)
				val url = meta.getStringOrNull("url")?.toAbsoluteUrl(DOMAIN) ?: "${BASE_URL}mangas/$targetId"
				out.add(
					ScrobblerLibraryEntry(
						service = ScrobblerService.SHIKIMORI,
						rateId = rate.optInt("id", 0),
						targetId = targetId,
						title = name,
						altTitles = listOfNotNull(russian),
						coverUrl = cover,
						status = parseShikimoriStatus(rate.getStringOrNull("status")),
						chaptersRead = rate.optInt("chapters", 0),
						rating = (rate.optDouble("score", 0.0).toFloat() / 10f).coerceIn(0f, 1f),
						externalUrl = url,
					),
				)
			}
			return out
		}

		private fun parseShikimoriStatus(raw: String?): ScrobblingStatus? = when (raw) {
			"planned" -> ScrobblingStatus.PLANNED
			"watching" -> ScrobblingStatus.READING
			"rewatching" -> ScrobblingStatus.RE_READING
			"completed" -> ScrobblingStatus.COMPLETED
			"on_hold" -> ScrobblingStatus.ON_HOLD
			"dropped" -> ScrobblingStatus.DROPPED
			else -> null
		}
	}
}
