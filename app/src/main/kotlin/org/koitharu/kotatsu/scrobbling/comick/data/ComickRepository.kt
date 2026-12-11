package org.koitharu.kotatsu.scrobbling.comick.data

import android.content.Context
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.parsers.util.parseJsonArray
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
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

private const val REDIRECT_URI = "app.kotatsuredo:/comick-auth"
private const val BASE_WEB_URL = "https://comick.dev"
private const val BASE_API_URL = "https://api.comick.dev"
private const val RESOURCE_URL = "$BASE_API_URL/integrations/v1"
private const val OAUTH_URL = "$BASE_WEB_URL/api/auth/oauth2"
private const val COVER_CDN = "https://meo.comick.pictures/"
private const val SCOPES = "library:read library:write offline_access"
private const val PAGE_SIZE = 20
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

@Singleton
class ComickRepository @Inject constructor(
	@ApplicationContext context: Context,
	@ScrobblerType(ScrobblerService.COMICK) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.COMICK) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) : ScrobblerRepository {

	private val clientId = context.getString(R.string.comick_clientId)

	@Volatile
	private var codeVerifier: String = generateCodeVerifier()

	override val isTestSandbox: Boolean
		get() = storage.accessToken == null && settings.isTrackerTestMode

	override val isAuthorized: Boolean
		get() = storage.accessToken != null || settings.isTrackerTestMode

	override val cachedUser: ScrobblerUser?
		get() = storage.user ?: if (isTestSandbox) TEST_MODE_USER else null

	override val oauthUrl: String
		get() {
			val verifier = generateCodeVerifier()
			codeVerifier = verifier
			val challenge = sha256Base64Url(verifier)
			val state = generateRandomState()
			return "$OAUTH_URL/authorize".toHttpUrl().newBuilder()
				.addQueryParameter("response_type", "code")
				.addQueryParameter("client_id", clientId)
				.addQueryParameter("redirect_uri", REDIRECT_URI)
				.addQueryParameter("scope", SCOPES)
				.addQueryParameter("resource", RESOURCE_URL)
				.addQueryParameter("state", state)
				.addQueryParameter("code_challenge", challenge)
				.addQueryParameter("code_challenge_method", "S256")
				.build()
				.toString()
		}

	override suspend fun authorize(code: String?) {
		val body = FormBody.Builder()
			.add("client_id", clientId)
			.add("resource", RESOURCE_URL)
		if (code != null) {
			body.add("grant_type", "authorization_code")
			body.add("code", code)
			body.add("redirect_uri", REDIRECT_URI)
			body.add("code_verifier", codeVerifier)
		} else {
			body.add("grant_type", "refresh_token")
			body.add("refresh_token", checkNotNull(storage.refreshToken))
		}
		val request = Request.Builder()
			.post(body.build())
			.url("$OAUTH_URL/token")
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		storage.accessToken = response.getString("access_token")
		response.getStringOrNull("refresh_token")?.let { storage.refreshToken = it }
	}

	override suspend fun loadUser(): ScrobblerUser {
		if (isTestSandbox) return TEST_MODE_USER
		val request = Request.Builder()
			.get()
			.url("$RESOURCE_URL/me")
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		val rawId = response.getStringOrNull("id").orEmpty()
		val username = response.getStringOrNull("username") ?: rawId.ifBlank { "ComicK User" }
		return ScrobblerUser(
			id = rawId.toLongOrNull() ?: rawId.hashCode().toLong(),
			nickname = username,
			avatar = null,
			service = ScrobblerService.COMICK,
		).also { storage.user = it }
	}

	override fun logout() {
		storage.clear()
	}

	override suspend fun unregister(mangaId: Long) {
		db.getScrobblingDao().delete(ScrobblerService.COMICK.id, mangaId)
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		// Always prefer the public v1.0 search API first because it returns full md_titles aliases,
		// user_follow_count popularity, and media_type (while sharing the exact same hid as /integrations/v1).
		val publicResults = try {
			searchPublicWithClient(okHttp, query, offset)
		} catch (e: org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions) {
			throw e
		} catch (e: kotlinx.coroutines.CancellationException) {
			throw e
		} catch (_: Exception) {
			null
		}
		if (!publicResults.isNullOrEmpty()) {
			return publicResults
		}
		if (!isTestSandbox && storage.accessToken != null) {
			val url = "$RESOURCE_URL/titles".toHttpUrl().newBuilder()
				.addQueryParameter("q", query.take(100))
				.addQueryParameter("media_type", "manga")
				.addQueryParameter("limit", PAGE_SIZE.toString())
				.build()
			val response = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
			val data = response.optJSONArray("data") ?: return emptyList()
			val out = ArrayList<ScrobblerManga>(data.length())
			for (i in 0 until data.length()) {
				val item = data.optJSONObject(i) ?: continue
				parseIntegrationSearchItem(item, query)?.let(out::add)
			}
			return out
		}
		return publicResults.orEmpty()
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val hid = ComickHid.encodeFromLong(id)
		if (!isTestSandbox && storage.accessToken != null) {
			val url = "$RESOURCE_URL/titles/$hid"
			val response = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
			val data = response.optJSONObject("data") ?: response
			return ScrobblerMangaInfo(
				id = id,
				name = data.getStringOrNull("title") ?: "ComicK #$hid",
				cover = data.getStringOrNull("cover_url").orEmpty(),
				url = data.getStringOrNull("url") ?: "$BASE_WEB_URL/comic/$hid",
				descriptionHtml = data.getStringOrNull("description").orEmpty(),
			)
		}
		val url = "$BASE_API_URL/comic/$hid/"
		val response = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
		val comic = response.optJSONObject("comic") ?: response
		val slug = comic.getStringOrNull("slug") ?: hid
		return ScrobblerMangaInfo(
			id = id,
			name = comic.getStringOrNull("title") ?: "ComicK #$hid",
			cover = extractPublicCover(comic).orEmpty(),
			url = "$BASE_WEB_URL/comic/$slug",
			descriptionHtml = comic.getStringOrNull("desc").orEmpty(),
		)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.COMICK.id, mangaId)
			val entity = ScrobblingEntity(
				scrobbler = ScrobblerService.COMICK.id,
				id = existing?.id ?: -abs(scrobblerMangaId.toInt()).coerceAtLeast(1),
				mangaId = mangaId,
				targetId = scrobblerMangaId,
				status = existing?.status ?: "1",
				chapter = existing?.chapter ?: 0,
				comment = existing?.comment,
				rating = existing?.rating ?: 0f,
			)
			db.getScrobblingDao().upsert(entity)
			return
		}
		val hid = ComickHid.encodeFromLong(scrobblerMangaId)
		val existingRemote = fetchExistingRate(hid)
		if (existingRemote != null) {
			saveRateEntity(existingRemote, mangaId, scrobblerMangaId)
			return
		}
		val payload = JSONObject().apply {
			put("status", 1)
			put("progress", JSONObject.NULL)
		}
		val request = Request.Builder()
			.url("$RESOURCE_URL/me/library/$hid")
			.put(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
			.build()
		okHttp.newCall(request).await().close()
		db.getScrobblingDao().upsert(
			ScrobblingEntity(
				scrobbler = ScrobblerService.COMICK.id,
				id = scrobblerMangaId.toInt(),
				mangaId = mangaId,
				targetId = scrobblerMangaId,
				status = "1",
				chapter = 0,
				comment = null,
				rating = 0f,
			),
		)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.COMICK.id, mangaId) ?: return
			db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
			return
		}
		val existing = db.getScrobblingDao().find(ScrobblerService.COMICK.id, mangaId) ?: return
		val hid = ComickHid.encodeFromLong(existing.targetId)
		val statusCode = existing.status?.toIntOrNull() ?: 1
		val payload = JSONObject().apply {
			put("status", statusCode)
			if (existing.rating > 0f) {
				put("rating", (existing.rating * 10f).roundToInt().coerceIn(1, 10))
			}
			put("progress", JSONObject().put("number", chapter.toString()))
		}
		val request = Request.Builder()
			.url("$RESOURCE_URL/me/library/$hid")
			.patch(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
			.build()
		okHttp.newCall(request).await().close()
		db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, rating: Float, status: String?, comment: String?) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.COMICK.id, mangaId) ?: return
			db.getScrobblingDao().upsert(
				existing.copy(
					rating = (rating / 10f).coerceIn(0f, 1f),
					status = status ?: existing.status,
					comment = comment ?: existing.comment,
				),
			)
			return
		}
		val existing = db.getScrobblingDao().find(ScrobblerService.COMICK.id, mangaId) ?: return
		val hid = ComickHid.encodeFromLong(existing.targetId)
		val statusCode = (status ?: existing.status)?.toIntOrNull() ?: 1
		val scoreInt = rating.roundToInt().coerceIn(0, 10)
		val payload = JSONObject().apply {
			put("status", statusCode)
			if (scoreInt > 0) put("rating", scoreInt) else put("rating", JSONObject.NULL)
			if (existing.chapter > 0) {
				put("progress", JSONObject().put("number", existing.chapter.toString()))
			}
		}
		val request = Request.Builder()
			.url("$RESOURCE_URL/me/library/$hid")
			.patch(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
			.build()
		okHttp.newCall(request).await().close()
		db.getScrobblingDao().upsert(
			existing.copy(
				status = statusCode.toString(),
				rating = (scoreInt / 10f).coerceIn(0f, 1f),
				comment = comment ?: existing.comment,
			),
		)
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		if (isTestSandbox) {
			return fetchTrendingForTestWithClient(okHttp)
		}
		val response = okHttp.newCall(Request.Builder().get().url("$RESOURCE_URL/me/library").build()).await().parseJson()
		val data = response.optJSONArray("data") ?: return emptyList()
		val out = ArrayList<ScrobblerLibraryEntry>(data.length())
		for (i in 0 until data.length()) {
			val item = data.optJSONObject(i) ?: continue
			val hid = item.getStringOrNull("hid") ?: continue
			val targetId = runCatching { ComickHid.decodeToLong(hid) }.getOrNull() ?: continue
			val title = item.getStringOrNull("title") ?: continue
			val chapter = item.optJSONObject("progress")?.getStringOrNull("number")?.toDoubleOrNull()?.toInt() ?: 0
			val score = item.optDouble("rating", 0.0).takeIf { !it.isNaN() }?.toFloat() ?: 0f
			out.add(
				ScrobblerLibraryEntry(
					service = ScrobblerService.COMICK,
					rateId = targetId.toInt(),
					targetId = targetId,
					title = title,
					altTitles = emptyList(),
					coverUrl = item.getStringOrNull("cover_url"),
					status = parseStatusCode(item.optInt("status", 0)),
					chaptersRead = chapter.coerceAtLeast(0),
					rating = (score / 10f).coerceIn(0f, 1f),
					externalUrl = item.getStringOrNull("url") ?: "$BASE_WEB_URL/comic/$hid",
				),
			)
		}
		return out
	}

	private suspend fun fetchExistingRate(hid: String): JSONObject? {
		val url = "$RESOURCE_URL/me/library/$hid"
		val response = runCatching {
			okHttp.newCall(Request.Builder().get().url(url).build()).await()
		}.getOrNull() ?: return null
		return response.use { res ->
			if (!res.isSuccessful) return@use null
			val body = res.body?.string().orEmpty()
			if (body.isBlank()) null else runCatching { JSONObject(body).optJSONObject("data") }.getOrNull()
		}
	}

	private suspend fun saveRateEntity(data: JSONObject, mangaId: Long, targetId: Long) {
		val chapter = data.optJSONObject("progress")?.getStringOrNull("number")?.toDoubleOrNull()?.toInt() ?: 0
		val score = data.optDouble("rating", 0.0).takeIf { !it.isNaN() }?.toFloat() ?: 0f
		val statusCode = data.optInt("status", 1)
		db.getScrobblingDao().upsert(
			ScrobblingEntity(
				scrobbler = ScrobblerService.COMICK.id,
				id = targetId.toInt(),
				mangaId = mangaId,
				targetId = targetId,
				status = statusCode.toString(),
				chapter = chapter.coerceAtLeast(0),
				comment = null,
				rating = (score / 10f).coerceIn(0f, 1f),
			),
		)
	}

	private fun generateCodeVerifier(): String {
		val bytes = ByteArray(32)
		SecureRandom().nextBytes(bytes)
		return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
	}

	private fun generateRandomState(): String {
		val bytes = ByteArray(16)
		SecureRandom().nextBytes(bytes)
		return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
	}

	private fun sha256Base64Url(input: String): String {
		val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
		return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
	}

	companion object {
		private val TEST_MODE_USER = ScrobblerUser(
			id = 1L,
			nickname = "Test Mode (Live ComicK)",
			avatar = null,
			service = ScrobblerService.COMICK,
		)

		internal suspend fun searchPublicWithClient(
			okHttp: OkHttpClient,
			query: String,
			offset: Int = 0,
		): List<ScrobblerManga> {
			val page = (offset / PAGE_SIZE) + 1
			val url = "$BASE_API_URL/v1.0/search".toHttpUrl().newBuilder()
				.addQueryParameter("q", query.take(100))
				.addQueryParameter("limit", PAGE_SIZE.toString())
				.addQueryParameter("page", page.toString())
				.build()
			val arr = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJsonArray()
			val out = ArrayList<ScrobblerManga>(arr.length())
			for (i in 0 until arr.length()) {
				val item = arr.optJSONObject(i) ?: continue
				parsePublicSearchItem(item, query)?.let(out::add)
			}
			val subOffset = offset % PAGE_SIZE
			return if (subOffset > 0) out.drop(subOffset) else out
		}

		internal suspend fun fetchTrendingForTestWithClient(
			okHttp: OkHttpClient,
			limit: Int = 30,
		): List<ScrobblerLibraryEntry> {
			val url = "$BASE_API_URL/top".toHttpUrl().newBuilder()
				.addQueryParameter("type", "trending")
				.build()
			val response = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
			val arr = response.optJSONArray("rank") ?: return emptyList()
			val count = minOf(arr.length(), limit)
			val out = ArrayList<ScrobblerLibraryEntry>(count)
			for (i in 0 until count) {
				val item = arr.optJSONObject(i) ?: continue
				val hid = item.getStringOrNull("hid") ?: continue
				val targetId = runCatching { ComickHid.decodeToLong(hid) }.getOrNull() ?: continue
				val title = item.getStringOrNull("title") ?: continue
				val slug = item.getStringOrNull("slug") ?: hid
				out.add(
					ScrobblerLibraryEntry(
						service = ScrobblerService.COMICK,
						rateId = targetId.toInt(),
						targetId = targetId,
						title = title,
						altTitles = collectEnglishAltTitles(item.optJSONArray("md_titles"), title),
						coverUrl = extractPublicCover(item),
						status = ScrobblingStatus.READING,
						chaptersRead = 0,
						rating = 0f,
						externalUrl = "$BASE_WEB_URL/comic/$slug",
					),
				)
			}
			return out
		}

		internal fun parsePublicSearchItem(item: JSONObject, query: String): ScrobblerManga? {
			val hid = item.getStringOrNull("hid") ?: return null
			val targetId = runCatching { ComickHid.decodeToLong(hid) }.getOrNull() ?: return null
			val title = item.getStringOrNull("title")?.takeIf { it.isNotBlank() } ?: return null
			val slug = item.getStringOrNull("slug") ?: hid
			val mdTitles = item.optJSONArray("md_titles")
			val englishAlts = collectEnglishAltTitles(mdTitles, title)
			val allAlts = collectAllAltTitles(mdTitles, title)
			val mediaType = item.getStringOrNull("media_type")?.lowercase()
			return ScrobblerManga(
				id = targetId,
				name = title,
				altName = englishAlts.take(2).joinToString(", ").ifBlank { null },
				cover = extractPublicCover(item),
				url = "$BASE_WEB_URL/comic/$slug",
				isBestMatch = title.equals(query, ignoreCase = true) ||
					allAlts.any { it.equals(query, ignoreCase = true) },
				extraTitles = allAlts,
				isNovel = mediaType == "novel",
				popularity = item.optInt("user_follow_count", 0),
			)
		}

		private fun collectAllAltTitles(arr: JSONArray?, primary: String): List<String> {
			if (arr == null) return emptyList()
			val seen = LinkedHashSet<String>()
			for (i in 0 until arr.length()) {
				val obj = arr.optJSONObject(i) ?: continue
				val t = obj.getStringOrNull("title")?.trim() ?: continue
				if (t.isNotEmpty() && !t.equals(primary, ignoreCase = true)) {
					seen.add(t)
				}
			}
			return seen.toList()
		}

		internal fun parseIntegrationSearchItem(item: JSONObject, query: String): ScrobblerManga? {
			val hid = item.getStringOrNull("hid") ?: return null
			val targetId = runCatching { ComickHid.decodeToLong(hid) }.getOrNull() ?: return null
			val title = item.getStringOrNull("title")?.takeIf { it.isNotBlank() } ?: return null
			return ScrobblerManga(
				id = targetId,
				name = title,
				altName = null,
				cover = item.getStringOrNull("cover_url"),
				url = item.getStringOrNull("url") ?: "$BASE_WEB_URL/comic/$hid",
				isBestMatch = title.equals(query, ignoreCase = true),
			)
		}

		private fun extractPublicCover(item: JSONObject): String? {
			val covers = item.optJSONArray("md_covers") ?: return null
			val b2key = covers.optJSONObject(0)?.getStringOrNull("b2key") ?: return null
			return COVER_CDN + b2key
		}

		private fun collectEnglishAltTitles(arr: JSONArray?, primary: String): List<String> {
			if (arr == null) return emptyList()
			val seen = LinkedHashSet<String>()
			for (i in 0 until arr.length()) {
				val obj = arr.optJSONObject(i) ?: continue
				val lang = obj.getStringOrNull("lang")
				if (lang != null && lang != "en") continue
				val t = obj.getStringOrNull("title")?.trim() ?: continue
				if (t.isNotEmpty() && !t.equals(primary, ignoreCase = true)) {
					seen.add(t)
				}
			}
			return seen.toList()
		}

		private fun parseStatusCode(code: Int): ScrobblingStatus? = when (code) {
			1 -> ScrobblingStatus.READING
			2 -> ScrobblingStatus.COMPLETED
			3 -> ScrobblingStatus.ON_HOLD
			4 -> ScrobblingStatus.DROPPED
			5 -> ScrobblingStatus.PLANNED
			else -> null
		}
	}
}
