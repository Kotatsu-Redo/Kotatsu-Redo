package org.koitharu.kotatsu.scrobbling.kitsu.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.IOException
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.parseJsonOrNull
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getFloatOrDefault
import org.koitharu.kotatsu.parsers.util.json.getIntOrDefault
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.json.mapJSON
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.parsers.util.urlEncoded
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerLibraryEntry
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.kitsu.data.KitsuInterceptor.Companion.VND_JSON

private const val BASE_WEB_URL = "https://kitsu.app"
private const val MAX_LIST_PAGES = 20

class KitsuRepository(
	@ApplicationContext context: Context,
	private val okHttp: OkHttpClient,
	private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) : ScrobblerRepository {

	// not in use yet
	private val clientId = context.getString(R.string.kitsu_clientId)
	private val clientSecret = context.getString(R.string.kitsu_clientSecret)

	override val isTestSandbox: Boolean
		get() = storage.accessToken == null && settings.isTrackerTestMode

	override val oauthUrl: String = "kotatsu+kitsu://auth"

	override val isAuthorized: Boolean
		get() = storage.accessToken != null || settings.isTrackerTestMode

	override val cachedUser: ScrobblerUser?
		get() {
			return storage.user ?: if (isTestSandbox) TEST_MODE_USER else null
		}

	override suspend fun authorize(code: String?) {
		val body = FormBody.Builder()
		if (code != null) {
			body.add("grant_type", "password")
			body.add("username", code.substringBefore(';'))
			body.add("password", code.substringAfter(';'))
		} else {
			body.add("grant_type", "refresh_token")
			body.add("refresh_token", checkNotNull(storage.refreshToken))
		}
		val request = Request.Builder()
			.post(body.build())
			.url("$BASE_WEB_URL/api/oauth/token")
		val response = okHttp.newCall(request.build()).await().parseJson()
		storage.accessToken = response.getString("access_token")
		storage.refreshToken = response.getString("refresh_token")
	}

	override suspend fun loadUser(): ScrobblerUser {
		if (isTestSandbox) return TEST_MODE_USER
		val request = Request.Builder()
			.get()
			.url("$BASE_WEB_URL/api/edge/users?filter[self]=true")
		val response = okHttp.newCall(request.build()).await().parseJson()
			.getJSONArray("data")
			.getJSONObject(0)
		return ScrobblerUser(
			id = response.getAsLong("id"),
			nickname = response.getJSONObject("attributes").getString("name"),
			avatar = response.getJSONObject("attributes").optJSONObject("avatar")?.getStringOrNull("small"),
			service = ScrobblerService.KITSU,
		).also { storage.user = it }
	}

	override fun logout() {
		storage.clear()
	}

	override suspend fun unregister(mangaId: Long) {
		return db.getScrobblingDao().delete(ScrobblerService.KITSU.id, mangaId)
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		val request = Request.Builder()
			.get()
			.url("$BASE_WEB_URL/api/edge/manga?page[limit]=20&page[offset]=$offset&filter[text]=${query.urlEncoded()}")
		val response = okHttp.newCall(request.build()).await().parseJson().ensureSuccess()
		return response.getJSONArray("data").mapJSON { jo ->
			val attrs = jo.getJSONObject("attributes")
			val titlesObj = attrs.optJSONObject("titles")
			val titleValues = titlesObj?.valuesToStringList().orEmpty()
			val canonical = attrs.getStringOrNull("canonicalTitle")
				?: titlesObj?.getStringOrNull("en")
				?: titleValues.firstOrNull()
				?: "Kitsu #${jo.getAsLong("id")}"
			val abbrArr = attrs.optJSONArray("abbreviatedTitles")
			val extras = buildList {
				for (t in titleValues) {
					if (!t.equals(canonical, ignoreCase = true)) add(t)
				}
				if (abbrArr != null) {
					for (i in 0 until abbrArr.length()) {
						abbrArr.optString(i)?.takeIf { it.isNotBlank() && !it.equals(canonical, ignoreCase = true) }?.let(::add)
					}
				}
			}.distinct()
			val subtype = attrs.getStringOrNull("subtype")
			ScrobblerManga(
				id = jo.getAsLong("id"),
				name = canonical,
				altName = extras.take(2).joinToString(", ").ifBlank { null },
				cover = attrs.optJSONObject("posterImage")?.getStringOrNull("small").orEmpty(),
				url = "$BASE_WEB_URL/manga/${attrs.getString("slug")}",
				isBestMatch = canonical.equals(query, ignoreCase = true) ||
					extras.any { it.equals(query, ignoreCase = true) },
				extraTitles = extras,
				isNovel = subtype.equals("novel", ignoreCase = true),
				popularity = attrs.optInt("userCount", 0),
			)
		}
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		val request = Request.Builder()
			.get()
			.url("$BASE_WEB_URL/api/edge/manga/$id")
		val data = okHttp.newCall(request.build()).await().parseJson().ensureSuccess().getJSONObject("data")
		val attrs = data.getJSONObject("attributes")
		return ScrobblerMangaInfo(
			id = data.getAsLong("id"),
			name = attrs.getString("canonicalTitle"),
			cover = attrs.optJSONObject("posterImage")?.getStringOrNull("medium")
				?: attrs.optJSONObject("posterImage")?.getStringOrNull("small").orEmpty(),
			url = "$BASE_WEB_URL/manga/${attrs.getString("slug")}",
			descriptionHtml = attrs.getStringOrNull("description").orEmpty().replace("\\n", "<br>"),
		)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.KITSU.id, mangaId)
			if (existing != null) return
			val syntheticId = -(kotlin.math.abs(scrobblerMangaId.toInt()).coerceAtLeast(1))
			db.getScrobblingDao().upsert(
				ScrobblingEntity(
					scrobbler = ScrobblerService.KITSU.id,
					id = syntheticId,
					mangaId = mangaId,
					targetId = scrobblerMangaId,
					status = "current",
					chapter = 0,
					comment = null,
					rating = 0f,
				),
			)
			return
		}
		findExistingRate(scrobblerMangaId)?.let {
			saveRate(it, mangaId)
			return
		}
		val user = cachedUser ?: loadUser()
		val payload = JSONObject()
		payload.putJO("data") {
			put("type", "libraryEntries")
			putJO("attributes") {
				put("status", "planned") // will be updated by next call
				put("progress", 0)
			}
			putJO("relationships") {
				putJO("manga") {
					putJO("data") {
						put("type", "manga")
						put("id", scrobblerMangaId)
					}
				}
				putJO("user") {
					putJO("data") {
						put("type", "users")
						put("id", user.id)
					}
				}
			}
		}
		val request = Request.Builder()
			.url("$BASE_WEB_URL/api/edge/library-entries?include=manga")
			.post(payload.toKitsuRequestBody())
		val response = okHttp.newCall(request.build()).await().parseJson().ensureSuccess().getJSONObject("data")
		saveRate(response, mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.KITSU.id, mangaId) ?: return
			db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
			return
		}
		val payload = JSONObject()
		payload.putJO("data") {
			put("type", "libraryEntries")
			put("id", rateId)
			putJO("attributes") {
				put("progress", chapter)
			}
		}
		val request = Request.Builder()
			.url("$BASE_WEB_URL/api/edge/library-entries/$rateId?include=manga")
			.patch(payload.toKitsuRequestBody())
		val response = okHttp.newCall(request.build()).await().parseJson().ensureSuccess().getJSONObject("data")
		saveRate(response, mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, rating: Float, status: String?, comment: String?) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.KITSU.id, mangaId) ?: return
			db.getScrobblingDao().upsert(
				existing.copy(
					rating = rating.coerceIn(0f, 1f),
					status = status ?: existing.status,
					comment = comment ?: existing.comment,
				),
			)
			return
		}
		val payload = JSONObject()
		payload.putJO("data") {
			put("type", "libraryEntries")
			put("id", rateId)
			putJO("attributes") {
				put("status", status)
				put("ratingTwenty", (rating * 20).toInt().coerceIn(2, 20))
				put("notes", comment)
			}
		}
		val request = Request.Builder()
			.url("$BASE_WEB_URL/api/edge/library-entries/$rateId?include=manga")
			.patch(payload.toKitsuRequestBody())
		val response = okHttp.newCall(request.build()).await().parseJson().ensureSuccess().getJSONObject("data")
		saveRate(response, mangaId)
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		if (isTestSandbox) {
			return fetchUserListWithClient(okHttp, TEST_PUBLIC_USER_ID)
		}
		val userId = (cachedUser ?: loadUser()).id
		return fetchUserListWithClient(okHttp, userId)
	}

	private fun JSONObject.valuesToStringList(): List<String> {
		val result = ArrayList<String>(length())
		for (key in keys()) {
			result.add(getStringOrNull(key) ?: continue)
		}
		return result
	}

	private inline fun JSONObject.putJO(name: String, init: JSONObject.() -> Unit) {
		put(name, JSONObject().apply(init))
	}

	private fun JSONObject.toKitsuRequestBody() = toString().toRequestBody(VND_JSON.toMediaType())

	private suspend fun findExistingRate(scrobblerMangaId: Long): JSONObject? {
		val userId = (cachedUser ?: loadUser()).id
		val request = Request.Builder()
			.get()
			.url("$BASE_WEB_URL/api/edge/library-entries?filter[manga_id]=$scrobblerMangaId&filter[userId]=$userId&include=manga")
		val data = okHttp.newCall(request.build()).await().parseJsonOrNull()?.optJSONArray("data") ?: return null
		return data.optJSONObject(0)
	}

	private suspend fun saveRate(json: JSONObject, mangaId: Long) {
		val attrs = json.getJSONObject("attributes")
		val manga = json.getJSONObject("relationships").getJSONObject("manga").getJSONObject("data")
		val entity = ScrobblingEntity(
			scrobbler = ScrobblerService.KITSU.id,
			id = json.getInt("id"),
			mangaId = mangaId,
			targetId = manga.getAsLong("id"),
			status = attrs.getString("status"),
			chapter = attrs.getIntOrDefault("progress", 0),
			comment = attrs.getStringOrNull("notes"),
			rating = (attrs.getFloatOrDefault("ratingTwenty", 0f) / 20f).coerceIn(0f, 1f),
		)
		db.getScrobblingDao().upsert(entity)
	}

	private fun JSONObject.ensureSuccess(): JSONObject {
		val error = optJSONArray("errors")?.optJSONObject(0) ?: return this
		val title = error.getString("title")
		val detail = error.getStringOrNull("detail")
		throw IOException("$title: $detail")
	}

	private fun JSONObject.getAsLong(name: String): Long = when (val rawValue = opt(name)) {
		is Long -> rawValue
		is Number -> rawValue.toLong()
		is String -> rawValue.toLong()
		else -> throw IllegalArgumentException("Value $rawValue at \"$name\" is not of type long")
	}

	companion object {
		private const val TEST_PUBLIC_USER_ID = 1756989L
		private val TEST_MODE_USER = ScrobblerUser(
			id = TEST_PUBLIC_USER_ID,
			nickname = "Test Mode (Live Kitsu)",
			avatar = null,
			service = ScrobblerService.KITSU,
		)

		internal suspend fun fetchUserListWithClient(
			okHttp: OkHttpClient,
			userId: Long,
		): List<ScrobblerLibraryEntry> {
			val result = ArrayList<ScrobblerLibraryEntry>()
			var nextUrl: String? =
				"$BASE_WEB_URL/api/edge/library-entries?filter[userId]=$userId&filter[kind]=manga&include=manga&page[limit]=500"
			var pages = 0
			while (nextUrl != null && pages < MAX_LIST_PAGES) {
				pages++
				val request = Request.Builder().get().url(nextUrl).build()
				val response = okHttp.newCall(request).await().parseJson().ensureKitsuSuccess()
				result.addAll(parseUserListPage(response))
				nextUrl = response.optJSONObject("links")?.getStringOrNull("next")
			}
			return result.distinctBy { it.targetId }
		}

		internal fun parseUserListPage(response: JSONObject): List<ScrobblerLibraryEntry> {
			val includedMap = HashMap<Long, JSONObject>()
			val included = response.optJSONArray("included")
			if (included != null) {
				for (i in 0 until included.length()) {
					val obj = included.optJSONObject(i) ?: continue
					if (obj.optString("type") == "manga") {
						val id = obj.optAsLongOrNull("id") ?: continue
						includedMap[id] = obj
					}
				}
			}
			val data = response.optJSONArray("data") ?: return emptyList()
			val out = ArrayList<ScrobblerLibraryEntry>(data.length())
			for (i in 0 until data.length()) {
				val entry = data.optJSONObject(i) ?: continue
				val rateId = entry.optString("id").toIntOrNull() ?: entry.optInt("id", 0)
				val attrs = entry.optJSONObject("attributes") ?: continue
				val mangaRef = entry.optJSONObject("relationships")
					?.optJSONObject("manga")
					?.optJSONObject("data") ?: continue
				val mangaId = mangaRef.optAsLongOrNull("id") ?: continue
				val mangaObj = includedMap[mangaId] ?: continue
				val mangaAttrs = mangaObj.optJSONObject("attributes") ?: continue
				val canonical = mangaAttrs.getStringOrNull("canonicalTitle")
				val titlesObj = mangaAttrs.optJSONObject("titles")
				val allTitles = buildList {
					if (titlesObj != null) {
						for (k in titlesObj.keys()) {
							titlesObj.getStringOrNull(k)?.takeIf { it.isNotBlank() }?.let(::add)
						}
					}
				}
				val primaryTitle = canonical ?: allTitles.firstOrNull() ?: continue
				val alts = allTitles.filter { it != primaryTitle }.distinct()
				val poster = mangaAttrs.optJSONObject("posterImage")
				val cover = poster?.getStringOrNull("medium") ?: poster?.getStringOrNull("small")
				val slug = mangaAttrs.getStringOrNull("slug")
				out.add(
					ScrobblerLibraryEntry(
						service = ScrobblerService.KITSU,
						rateId = rateId,
						targetId = mangaId,
						title = primaryTitle,
						altTitles = alts,
						coverUrl = cover,
						status = parseKitsuStatus(attrs.getStringOrNull("status")),
						chaptersRead = attrs.getIntOrDefault("progress", 0),
						rating = (attrs.getFloatOrDefault("ratingTwenty", 0f) / 20f).coerceIn(0f, 1f),
						externalUrl = if (slug != null) "$BASE_WEB_URL/manga/$slug" else "$BASE_WEB_URL/manga/$mangaId",
					),
				)
			}
			return out
		}

		private fun parseKitsuStatus(raw: String?): ScrobblingStatus? = when (raw) {
			"planned" -> ScrobblingStatus.PLANNED
			"current" -> ScrobblingStatus.READING
			"completed" -> ScrobblingStatus.COMPLETED
			"on_hold" -> ScrobblingStatus.ON_HOLD
			"dropped" -> ScrobblingStatus.DROPPED
			else -> null
		}

		private fun JSONObject.ensureKitsuSuccess(): JSONObject {
			val error = optJSONArray("errors")?.optJSONObject(0) ?: return this
			val title = error.optString("title", "Kitsu error")
			val detail = error.getStringOrNull("detail")
			throw IOException("$title: $detail")
		}

		private fun JSONObject.optAsLongOrNull(name: String): Long? = when (val raw = opt(name)) {
			is Long -> raw
			is Number -> raw.toLong()
			is String -> raw.toLongOrNull()
			else -> null
		}
	}
}
