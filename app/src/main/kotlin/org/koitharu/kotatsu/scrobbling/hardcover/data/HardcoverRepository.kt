package org.koitharu.kotatsu.scrobbling.hardcover.data

import android.content.Context
import android.util.Base64
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import okio.IOException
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
import org.koitharu.kotatsu.parsers.exception.GraphQLException
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.json.getStringOrNull
import org.koitharu.kotatsu.parsers.util.parseJson
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.ScrobblerAuthRequiredException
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

private const val GRAPHQL_ENDPOINT = "https://api.hardcover.app/v1/graphql"
private const val HARDCOVER_WEB_URL = "https://hardcover.app"
private const val OAUTH_AUTHORIZE_URL = "https://hardcover.app/oauth2/authorize"
private const val OAUTH_TOKEN_URL = "https://api.hardcover.app/oauth2/token"
private const val REDIRECT_URI = "kotatsu://hardcover-auth"
private const val SCOPES = "read:catalog read:library read:me:content write:library offline_access"
private const val OPEN_LIBRARY_API = "https://openlibrary.org"
private const val OPEN_LIBRARY_COVERS = "https://covers.openlibrary.org/b/id/"
private const val PAGE_SIZE = 20
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

@Singleton
class HardcoverRepository @Inject constructor(
	@ApplicationContext context: Context,
	@ScrobblerType(ScrobblerService.HARDCOVER) private val okHttp: OkHttpClient,
	@ScrobblerType(ScrobblerService.HARDCOVER) private val storage: ScrobblerStorage,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) : ScrobblerRepository {

	private val clientId = context.getString(R.string.hardcover_clientId)

	@Volatile
	private var codeVerifier: String = generateCodeVerifier()

	override val oauthUrl: String
		get() {
			val verifier = generateCodeVerifier()
			codeVerifier = verifier
			val challenge = sha256Base64Url(verifier)
			val state = generateRandomState()
			return OAUTH_AUTHORIZE_URL.toHttpUrl().newBuilder()
				.addQueryParameter("response_type", "code")
				.addQueryParameter("client_id", clientId)
				.addQueryParameter("redirect_uri", REDIRECT_URI)
				.addQueryParameter("scope", SCOPES)
				.addQueryParameter("state", state)
				.addQueryParameter("code_challenge", challenge)
				.addQueryParameter("code_challenge_method", "S256")
				.build()
				.toString()
		}

	override val isTestSandbox: Boolean
		get() = storage.accessToken == null && settings.isTrackerTestMode

	override val isAuthorized: Boolean
		get() = storage.accessToken != null || settings.isTrackerTestMode

	override val cachedUser: ScrobblerUser?
		get() = storage.user ?: if (isTestSandbox) TEST_MODE_USER else null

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
			body.add("refresh_token", checkNotNull(storage.refreshToken))
		}
		val request = Request.Builder()
			.post(body.build())
			.url(OAUTH_TOKEN_URL)
			.build()
		val response = okHttp.newCall(request).await().parseJson()
		storage.accessToken = response.getString("access_token")
		response.getStringOrNull("refresh_token")?.let { storage.refreshToken = it }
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

	override suspend fun loadUser(): ScrobblerUser {
		if (isTestSandbox) return TEST_MODE_USER
		val data = executeGraphQl(
			"""
			query Me {
				me {
					id
					username
					image { url }
				}
			}
			""".trimIndent(),
		)
		val meArr = data.optJSONArray("me")
		val me = meArr?.optJSONObject(0) ?: data.optJSONObject("me")
			?: error("Unable to load Hardcover profile. Check your API token.")
		val user = ScrobblerUser(
			id = me.optLong("id", 0L),
			nickname = me.getStringOrNull("username") ?: "Hardcover Reader",
			avatar = me.optJSONObject("image")?.getStringOrNull("url"),
			service = ScrobblerService.HARDCOVER,
		)
		storage.user = user
		return user
	}

	override fun logout() {
		storage.clear()
	}

	override suspend fun unregister(mangaId: Long) {
		db.getScrobblingDao().delete(ScrobblerService.HARDCOVER.id, mangaId)
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		if (isTestSandbox) {
			return searchOpenLibraryWithClient(okHttp, query, offset)
		}
		val page = (offset / PAGE_SIZE) + 1
		// Prefer Hardcover's Typesense-backed search() query for fuzzy book/novel matching;
		// fall back to SQL _ilike books query if search() fails or returns empty.
		val searchResults = try {
			searchHardcoverTypesense(query, page)
		} catch (e: org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions) {
			throw e
		} catch (e: kotlinx.coroutines.CancellationException) {
			throw e
		} catch (_: Exception) {
			null
		}
		if (!searchResults.isNullOrEmpty()) {
			val subOffset = offset % PAGE_SIZE
			return if (subOffset > 0) searchResults.drop(subOffset) else searchResults
		}
		val ilike = searchHardcoverIlike(query, offset)
		if (ilike.isNotEmpty()) return ilike
		val cleaned = org.koitharu.kotatsu.scrobbling.common.domain.TrackerTitleMatcher.cleanSearchQuery(query)
		if (cleaned.length >= 3 && !cleaned.equals(query, ignoreCase = true)) {
			return searchHardcoverIlike(cleaned, offset)
		}
		return emptyList()
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		if (isTestSandbox) {
			return fetchOpenLibraryWorkInfo(id)
		}
		val data = executeGraphQl(
			"""
			query BookInfo(${'$'}id: Int!) {
				books_by_pk(id: ${'$'}id) {
					id
					title
					slug
					description
					image { url }
				}
			}
			""".trimIndent(),
			JSONObject().put("id", id.toInt()),
		)
		val book = data.optJSONObject("books_by_pk") ?: error("Book #$id not found on Hardcover")
		val slug = book.getStringOrNull("slug")
		return ScrobblerMangaInfo(
			id = book.optLong("id", id),
			name = book.getStringOrNull("title") ?: "Book #$id",
			cover = book.optJSONObject("image")?.getStringOrNull("url").orEmpty(),
			url = if (!slug.isNullOrBlank()) "$HARDCOVER_WEB_URL/books/$slug" else "$HARDCOVER_WEB_URL/books/$id",
			descriptionHtml = book.getStringOrNull("description").orEmpty(),
		)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		if (isTestSandbox) {
			val existing = db.getScrobblingDao().find(ScrobblerService.HARDCOVER.id, mangaId)
			val entity = ScrobblingEntity(
				scrobbler = ScrobblerService.HARDCOVER.id,
				id = existing?.id ?: -abs(scrobblerMangaId.toInt()).coerceAtLeast(1),
				mangaId = mangaId,
				targetId = scrobblerMangaId,
				status = existing?.status ?: "2",
				chapter = existing?.chapter ?: 0,
				comment = existing?.comment,
				rating = existing?.rating ?: 0f,
			)
			db.getScrobblingDao().upsert(entity)
			return
		}
		val existingRemote = findExistingUserBook(scrobblerMangaId)
		if (existingRemote != null) {
			saveUserBookEntity(existingRemote, mangaId, scrobblerMangaId)
			return
		}
		val (rateId, statusId, ratingVal) = insertUserBookRemote(scrobblerMangaId, statusId = 2)
		db.getScrobblingDao().upsert(
			ScrobblingEntity(
				scrobbler = ScrobblerService.HARDCOVER.id,
				id = rateId,
				mangaId = mangaId,
				targetId = scrobblerMangaId,
				status = statusId.toString(),
				chapter = 0,
				comment = null,
				rating = (ratingVal / 5f).coerceIn(0f, 1f),
			),
		)
	}

	private suspend fun insertUserBookRemote(bookId: Long, statusId: Int): Triple<Int, Int, Float> {
		val input = JSONObject()
			.put("book_id", bookId.toInt())
			.put("status_id", statusId)
		val data = executeGraphQl(
			"""
			mutation AddUserBook(${'$'}object: UserBookCreateInput!) {
				insert_user_book(object: ${'$'}object) {
					id
					error
					user_book {
						id
						status_id
						rating
					}
				}
			}
			""".trimIndent(),
			JSONObject().put("object", input),
		)
		val res = data.optJSONObject("insert_user_book")
			?: error("Hardcover did not return insert_user_book result")
		val err = res.getStringOrNull("error")
		if (!err.isNullOrBlank()) {
			Log.w(TAG, "insert_user_book($bookId) action error: $err")
			error("Hardcover error: $err")
		}
		val ub = res.optJSONObject("user_book")
		var rateId = ub?.optInt("id", 0)?.takeIf { it > 0 }
			?: res.optInt("id", 0).takeIf { it > 0 }
			?: 0
		var resolvedStatus = ub?.optInt("status_id", statusId) ?: statusId
		var ratingVal = ub?.optDouble("rating", 0.0)?.takeIf { !it.isNaN() }?.toFloat() ?: 0f
		if (rateId <= 0) {
			val lookedUp = findExistingUserBook(bookId)
			if (lookedUp != null) {
				rateId = lookedUp.optInt("id", 0)
				resolvedStatus = lookedUp.optInt("status_id", resolvedStatus)
				ratingVal = lookedUp.optDouble("rating", ratingVal.toDouble()).takeIf { !it.isNaN() }?.toFloat() ?: ratingVal
			}
		}
		if (rateId <= 0) {
			Log.w(TAG, "insert_user_book($bookId) returned no user_book id: $res")
			error("Hardcover failed to add book #$bookId to your library")
		}
		return Triple(rateId, resolvedStatus, ratingVal)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		var existing = db.getScrobblingDao().find(ScrobblerService.HARDCOVER.id, mangaId) ?: return
		if (isTestSandbox) {
			db.getScrobblingDao().upsert(existing.copy(chapter = chapter))
			return
		}
		// Self-heal legacy/broken rows where rateId accidentally stored book_id instead of user_book.id
		if (existing.id <= 0 || existing.id.toLong() == existing.targetId) {
			val remote = findExistingUserBook(existing.targetId)
			val healedId = remote?.optInt("id", 0)?.takeIf { it > 0 }
				?: insertUserBookRemote(existing.targetId, statusId = existing.status?.toIntOrNull() ?: 2).first
			existing = ScrobblingEntity(
				scrobbler = existing.scrobbler,
				id = healedId,
				mangaId = existing.mangaId,
				targetId = existing.targetId,
				status = existing.status,
				chapter = existing.chapter,
				comment = existing.comment,
				rating = existing.rating,
			)
			db.getScrobblingDao().upsert(existing)
		}

		val history = runCatching { db.getHistoryDao().find(mangaId) }.getOrNull()
		val percent = (history?.percent ?: 0f).coerceIn(0f, 1f)
		val targetStatus = when {
			percent >= 0.98f -> "3" // Read / Completed
			existing.status == "1" && (chapter > 0 || percent > 0f) -> "2" // Want to Read -> Currently Reading
			else -> existing.status ?: "2"
		}
		if (targetStatus != existing.status) {
			runCatching {
				val resData = executeGraphQl(
					"""
					mutation UpdateUserBook(${'$'}id: Int!, ${'$'}object: UserBookUpdateInput!) {
						update_user_book(id: ${'$'}id, object: ${'$'}object) {
							id
							error
							user_book { id status_id }
						}
					}
					""".trimIndent(),
					JSONObject()
						.put("id", existing.id)
						.put("object", JSONObject().put("status_id", targetStatus.toIntOrNull() ?: 2)),
				)
				val err = resData.optJSONObject("update_user_book")?.getStringOrNull("error")
				if (!err.isNullOrBlank()) Log.w(TAG, "update_user_book(${existing.id}) error: $err")
			}.onFailure {
				Log.w(TAG, "update_user_book(${existing.id}) failed", it)
			}
		}

		// Sync reading progress (pages read) to Hardcover user_book_reads when we have reading %
		if (percent > 0f && existing.id > 0) {
			runCatching {
				syncHardcoverReadProgress(existing.id, existing.targetId, percent)
			}.onFailure {
				Log.w(TAG, "syncHardcoverReadProgress(${existing.id}) failed", it)
			}
		}

		db.getScrobblingDao().upsert(existing.copy(chapter = chapter, status = targetStatus))
	}

	private suspend fun syncHardcoverReadProgress(userBookId: Int, bookId: Long, percent: Float) {
		val data = executeGraphQl(
			"""
			query ReadInProgress(${'$'}id: Int!, ${'$'}bookId: Int!) {
				books_by_pk(id: ${'$'}bookId) {
					pages
				}
				user_books_by_pk(id: ${'$'}id) {
					id
					edition { pages }
					user_book_reads(where: { finished_at: { _is_null: true } }, limit: 1, order_by: { id: desc }) {
						id
						progress_pages
						edition { pages }
					}
				}
			}
			""".trimIndent(),
			JSONObject()
				.put("id", userBookId)
				.put("bookId", bookId.toInt()),
		)
		val ub = data.optJSONObject("user_books_by_pk")
		val activeRead = ub?.optJSONArray("user_book_reads")?.optJSONObject(0)
		val totalPages = activeRead?.optJSONObject("edition")?.optInt("pages", 0)?.takeIf { it > 0 }
			?: ub?.optJSONObject("edition")?.optInt("pages", 0)?.takeIf { it > 0 }
			?: data.optJSONObject("books_by_pk")?.optInt("pages", 0)?.takeIf { it > 0 }
			?: return
		val rawPages = (totalPages * percent).roundToInt()
		// Keep below totalPages unless finished so Hardcover doesn't auto-complete the book prematurely
		val progressPages = if (percent < 0.98f) {
			rawPages.coerceIn(1, (totalPages - 1).coerceAtLeast(1))
		} else {
			totalPages
		}
		val activeReadId = activeRead?.optInt("id", 0) ?: 0
		val prevPages = activeRead?.optInt("progress_pages", 0) ?: 0
		if (activeReadId > 0 && progressPages <= prevPages) return

		val readObj = JSONObject().put("progress_pages", progressPages)
		if (activeReadId > 0) {
			val res = executeGraphQl(
				"""
				mutation UpdateUserBookRead(${'$'}id: Int!, ${'$'}read: DatesReadInput!) {
					update_user_book_read(id: ${'$'}id, object: ${'$'}read) {
						id
						error
					}
				}
				""".trimIndent(),
				JSONObject()
					.put("id", activeReadId)
					.put("read", readObj),
			)
			val err = res.optJSONObject("update_user_book_read")?.getStringOrNull("error")
			if (!err.isNullOrBlank()) Log.w(TAG, "update_user_book_read($activeReadId) error: $err")
		} else {
			val res = executeGraphQl(
				"""
				mutation AddUserBookRead(${'$'}userBookId: Int!, ${'$'}read: DatesReadInput!) {
					insert_user_book_read(user_book_id: ${'$'}userBookId, user_book_read: ${'$'}read) {
						id
						error
					}
				}
				""".trimIndent(),
				JSONObject()
					.put("userBookId", userBookId)
					.put("read", readObj),
			)
			val err = res.optJSONObject("insert_user_book_read")?.getStringOrNull("error")
			if (!err.isNullOrBlank()) Log.w(TAG, "insert_user_book_read($userBookId) error: $err")
		}
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, rating: Float, status: String?, comment: String?) {
		var existing = db.getScrobblingDao().find(ScrobblerService.HARDCOVER.id, mangaId) ?: return
		val halfStarRating = ((rating * 2f).roundToInt() / 2f).coerceIn(0f, 5f)
		val newStatus = status ?: existing.status ?: "2"
		if (isTestSandbox) {
			db.getScrobblingDao().upsert(
				existing.copy(
					rating = (halfStarRating / 5f).coerceIn(0f, 1f),
					status = newStatus,
					comment = comment ?: existing.comment,
				),
			)
			return
		}
		if (existing.id <= 0 || existing.id.toLong() == existing.targetId) {
			val remote = findExistingUserBook(existing.targetId)
			val healedId = remote?.optInt("id", 0)?.takeIf { it > 0 }
				?: insertUserBookRemote(existing.targetId, statusId = newStatus.toIntOrNull() ?: 2).first
			existing = ScrobblingEntity(
				scrobbler = existing.scrobbler,
				id = healedId,
				mangaId = existing.mangaId,
				targetId = existing.targetId,
				status = existing.status,
				chapter = existing.chapter,
				comment = existing.comment,
				rating = existing.rating,
			)
			db.getScrobblingDao().upsert(existing)
		}
		val obj = JSONObject().put("status_id", newStatus.toIntOrNull() ?: 2)
		if (halfStarRating > 0f) {
			obj.put("rating", halfStarRating.toDouble())
		}
		val resData = executeGraphQl(
			"""
			mutation UpdateUserBook(${'$'}id: Int!, ${'$'}object: UserBookUpdateInput!) {
				update_user_book(id: ${'$'}id, object: ${'$'}object) {
					id
					error
					user_book { id status_id rating }
				}
			}
			""".trimIndent(),
			JSONObject()
				.put("id", existing.id)
				.put("object", obj),
		)
		val err = resData.optJSONObject("update_user_book")?.getStringOrNull("error")
		if (!err.isNullOrBlank()) {
			Log.w(TAG, "update_user_book(${existing.id}) error: $err")
			error("Hardcover error: $err")
		}
		db.getScrobblingDao().upsert(
			existing.copy(
				status = newStatus,
				rating = (halfStarRating / 5f).coerceIn(0f, 1f),
				comment = comment ?: existing.comment,
			),
		)
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		if (isTestSandbox) {
			return fetchOpenLibraryPopularWithClient(okHttp)
		}
		val userId = resolveCurrentUserId()
		val data = executeGraphQl(
			"""
			query GetLibrary(${'$'}userId: Int!) {
				user_books(
					where: { user_id: { _eq: ${'$'}userId } }
					order_by: [{ updated_at: desc_nulls_last }]
					limit: 200
				) {
					id
					status_id
					rating
					book {
						id
						title
						slug
						image { url }
					}
				}
			}
			""".trimIndent(),
			JSONObject().put("userId", userId.toInt()),
		)
		val rows = data.optJSONArray("user_books") ?: return emptyList()
		val out = ArrayList<ScrobblerLibraryEntry>(rows.length())
		for (i in 0 until rows.length()) {
			val row = rows.optJSONObject(i) ?: continue
			val book = row.optJSONObject("book") ?: continue
			val bookId = book.optLong("id", 0L)
			val title = book.getStringOrNull("title") ?: continue
			if (bookId <= 0L) continue
			val slug = book.getStringOrNull("slug")
			val score = row.optDouble("rating", 0.0).takeIf { !it.isNaN() }?.toFloat() ?: 0f
			out.add(
				ScrobblerLibraryEntry(
					service = ScrobblerService.HARDCOVER,
					rateId = row.optInt("id", bookId.toInt()),
					targetId = bookId,
					title = title,
					altTitles = emptyList(),
					coverUrl = book.optJSONObject("image")?.getStringOrNull("url"),
					status = parseStatusId(row.optInt("status_id", 0)),
					chaptersRead = 0,
					rating = (score / 5f).coerceIn(0f, 1f),
					externalUrl = if (!slug.isNullOrBlank()) "$HARDCOVER_WEB_URL/books/$slug" else "$HARDCOVER_WEB_URL/books/$bookId",
				),
			)
		}
		return out
	}

	private suspend fun searchHardcoverTypesense(query: String, page: Int): List<ScrobblerManga> {
		val data = executeGraphQl(
			"""
			query SearchBooks(${'$'}query: String!, ${'$'}page: Int!) {
				search(query: ${'$'}query, query_type: "Book", per_page: $PAGE_SIZE, page: ${'$'}page) {
					ids
					results
				}
			}
			""".trimIndent(),
			JSONObject()
				.put("query", query)
				.put("page", page),
		)
		val searchObj = data.optJSONObject("search") ?: return emptyList()
		val resultsObj = searchObj.optJSONObject("results")
			?: searchObj.getStringOrNull("results")
				?.trim()
				?.takeIf { it.startsWith("{") }
				?.let { runCatching { JSONObject(it) }.getOrNull() }
		val hits = resultsObj?.optJSONArray("hits")
		if (hits != null && hits.length() > 0) {
			val out = ArrayList<ScrobblerManga>(hits.length())
			for (i in 0 until hits.length()) {
				val doc = hits.optJSONObject(i)?.optJSONObject("document") ?: continue
				val id = doc.optString("id").toLongOrNull() ?: doc.optLong("id", 0L)
				val title = doc.getStringOrNull("title")?.takeIf { it.isNotBlank() } ?: continue
				if (id <= 0L) continue
				val subtitle = doc.getStringOrNull("subtitle")?.takeIf { it.isNotBlank() }
				val authors = doc.optJSONArray("author_names")
				val author = authors?.optString(0)?.takeIf { it.isNotBlank() }
				val altsArr = doc.optJSONArray("alternative_titles")
				val extras = buildList {
					val baseTitle = title.substringBefore(":").substringBefore(" - ").trim()
					if (baseTitle.length >= 4 && !baseTitle.equals(title, ignoreCase = true)) {
						add(baseTitle)
					}
					if (subtitle != null) add("$title: $subtitle")
					if (altsArr != null) {
						for (j in 0 until altsArr.length()) {
							altsArr.optString(j)?.takeIf { it.isNotBlank() }?.let(::add)
						}
					}
				}.distinct()
				val slug = doc.getStringOrNull("slug")
				val cover = doc.optJSONObject("image")?.getStringOrNull("url")
					?: doc.getStringOrNull("image")?.takeIf { it.startsWith("http") }
				out.add(
					ScrobblerManga(
						id = id,
						name = title,
						altName = author ?: subtitle,
						cover = cover,
						url = if (!slug.isNullOrBlank()) "$HARDCOVER_WEB_URL/books/$slug" else "$HARDCOVER_WEB_URL/books/$id",
						isBestMatch = title.equals(query, ignoreCase = true) ||
							extras.any { it.equals(query, ignoreCase = true) },
						extraTitles = extras,
						isNovel = true,
						popularity = doc.optInt("users_count", 0),
					),
				)
			}
			return out
		}
		// Fallback: hydrate book IDs if search returned ids without embedded hits
		val idsArr = searchObj.optJSONArray("ids") ?: return emptyList()
		val ids = buildList {
			for (i in 0 until idsArr.length()) {
				val v = idsArr.optInt(i, 0).takeIf { it > 0 } ?: idsArr.optString(i).toIntOrNull() ?: continue
				add(v)
			}
		}.take(PAGE_SIZE)
		if (ids.isEmpty()) return emptyList()
		return fetchBooksByIds(ids, query)
	}

	private suspend fun fetchBooksByIds(ids: List<Int>, query: String): List<ScrobblerManga> {
		val data = executeGraphQl(
			"""
			query BooksByIds(${'$'}ids: [Int!]!) {
				books(where: { id: { _in: ${'$'}ids } }, order_by: { users_count: desc }) {
					id
					title
					subtitle
					slug
					users_count
					image { url }
					contributions(limit: 1) { author { name } }
				}
			}
			""".trimIndent(),
			JSONObject().put("ids", JSONArray(ids)),
		)
		val arr = data.optJSONArray("books") ?: return emptyList()
		val out = ArrayList<ScrobblerManga>(arr.length())
		for (i in 0 until arr.length()) {
			val book = arr.optJSONObject(i) ?: continue
			val id = book.optLong("id", 0L)
			val title = book.getStringOrNull("title")?.takeIf { it.isNotBlank() } ?: continue
			if (id <= 0L) continue
			val subtitle = book.getStringOrNull("subtitle")?.takeIf { it.isNotBlank() }
			val author = book.optJSONArray("contributions")
				?.optJSONObject(0)
				?.optJSONObject("author")
				?.getStringOrNull("name")
			val slug = book.getStringOrNull("slug")
			out.add(
				ScrobblerManga(
					id = id,
					name = title,
					altName = author ?: subtitle,
					cover = book.optJSONObject("image")?.getStringOrNull("url"),
					url = if (!slug.isNullOrBlank()) "$HARDCOVER_WEB_URL/books/$slug" else "$HARDCOVER_WEB_URL/books/$id",
					isBestMatch = title.equals(query, ignoreCase = true),
					extraTitles = buildList {
						val baseTitle = title.substringBefore(":").substringBefore(" - ").trim()
						if (baseTitle.length >= 4 && !baseTitle.equals(title, ignoreCase = true)) add(baseTitle)
						subtitle?.let { add("$title: $it") }
					},
					isNovel = true,
					popularity = book.optInt("users_count", 0),
				),
			)
		}
		return out
	}

	private suspend fun searchHardcoverIlike(query: String, offset: Int): List<ScrobblerManga> {
		val data = executeGraphQl(
			"""
			query SearchBooksIlike(${'$'}pattern: String!, ${'$'}offset: Int!) {
				books(where: { title: { _ilike: ${'$'}pattern } }, order_by: { users_count: desc }, limit: $PAGE_SIZE, offset: ${'$'}offset) {
					id
					title
					subtitle
					slug
					users_count
					image { url }
					contributions(limit: 1) { author { name } }
				}
			}
			""".trimIndent(),
			JSONObject()
				.put("pattern", "%${query.trim()}%")
				.put("offset", offset),
		)
		val arr = data.optJSONArray("books") ?: return emptyList()
		val out = ArrayList<ScrobblerManga>(arr.length())
		for (i in 0 until arr.length()) {
			val book = arr.optJSONObject(i) ?: continue
			val id = book.optLong("id", 0L)
			val title = book.getStringOrNull("title")?.takeIf { it.isNotBlank() } ?: continue
			if (id <= 0L) continue
			val subtitle = book.getStringOrNull("subtitle")?.takeIf { it.isNotBlank() }
			val author = book.optJSONArray("contributions")
				?.optJSONObject(0)
				?.optJSONObject("author")
				?.getStringOrNull("name")
			val slug = book.getStringOrNull("slug")
			out.add(
				ScrobblerManga(
					id = id,
					name = title,
					altName = author ?: subtitle,
					cover = book.optJSONObject("image")?.getStringOrNull("url"),
					url = if (!slug.isNullOrBlank()) "$HARDCOVER_WEB_URL/books/$slug" else "$HARDCOVER_WEB_URL/books/$id",
					isBestMatch = title.equals(query, ignoreCase = true),
					extraTitles = buildList {
						val baseTitle = title.substringBefore(":").substringBefore(" - ").trim()
						if (baseTitle.length >= 4 && !baseTitle.equals(title, ignoreCase = true)) add(baseTitle)
						subtitle?.let { add("$title: $it") }
					},
					isNovel = true,
					popularity = book.optInt("users_count", 0),
				),
			)
		}
		return out
	}

	private suspend fun resolveCurrentUserId(): Long {
		storage.user?.id?.takeIf { it > 0L }?.let { return it }
		return loadUser().id
	}

	private suspend fun findExistingUserBook(bookId: Long): JSONObject? {
		val userId = runCatching { resolveCurrentUserId() }.getOrDefault(0L)
		val data = runCatching {
			if (userId > 0L) {
				executeGraphQl(
					"""
					query GetUserBookForBook(${'$'}userId: Int!, ${'$'}bookId: Int!) {
						user_books(where: { user_id: { _eq: ${'$'}userId }, book_id: { _eq: ${'$'}bookId } }, limit: 1) {
							id
							status_id
							rating
						}
					}
					""".trimIndent(),
					JSONObject()
						.put("userId", userId.toInt())
						.put("bookId", bookId.toInt()),
				)
			} else {
				executeGraphQl(
					"""
					query FindUserBook(${'$'}bookId: Int!) {
						me {
							user_books(where: { book_id: { _eq: ${'$'}bookId } }, limit: 1) {
								id
								status_id
								rating
							}
						}
					}
					""".trimIndent(),
					JSONObject().put("bookId", bookId.toInt()),
				)
			}
		}.onFailure {
			Log.w(TAG, "findExistingUserBook($bookId) failed", it)
		}.getOrNull() ?: return null
		data.optJSONArray("user_books")?.optJSONObject(0)?.let { return it }
		val me = data.optJSONArray("me")?.optJSONObject(0) ?: data.optJSONObject("me") ?: return null
		return me.optJSONArray("user_books")?.optJSONObject(0)
	}

	private suspend fun saveUserBookEntity(row: JSONObject, mangaId: Long, bookId: Long) {
		val score = row.optDouble("rating", 0.0).takeIf { !it.isNaN() }?.toFloat() ?: 0f
		db.getScrobblingDao().upsert(
			ScrobblingEntity(
				scrobbler = ScrobblerService.HARDCOVER.id,
				id = row.optInt("id", bookId.toInt()),
				mangaId = mangaId,
				targetId = bookId,
				status = row.optInt("status_id", 2).toString(),
				chapter = 0,
				comment = null,
				rating = (score / 5f).coerceIn(0f, 1f),
			),
		)
	}

	private suspend fun fetchOpenLibraryWorkInfo(id: Long): ScrobblerMangaInfo {
		val url = "$OPEN_LIBRARY_API/works/OL${id}W.json"
		val response = runCatching {
			okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
		}.getOrNull()
		val title = response?.getStringOrNull("title") ?: "Book #$id"
		val desc = when (val rawDesc = response?.opt("description")) {
			is String -> rawDesc
			is JSONObject -> rawDesc.getStringOrNull("value").orEmpty()
			else -> ""
		}
		val coverId = response?.optJSONArray("covers")?.optLong(0, 0L)?.takeIf { it > 0L }
		return ScrobblerMangaInfo(
			id = id,
			name = title,
			cover = if (coverId != null) "${OPEN_LIBRARY_COVERS}${coverId}-M.jpg" else "",
			url = "$OPEN_LIBRARY_API/works/OL${id}W",
			descriptionHtml = desc,
		)
	}

	private suspend fun executeGraphQl(query: String, variables: JSONObject? = null): JSONObject {
		val body = JSONObject().put("query", query)
		if (variables != null) body.put("variables", variables)
		val request = Request.Builder()
			.url(GRAPHQL_ENDPOINT)
			.post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
			.build()
		val (httpCode, rawBody) = okHttp.newCall(request).await().use { resp ->
			resp.code to resp.body?.string().orEmpty()
		}
		val json = runCatching { JSONObject(rawBody) }.getOrNull()
		if (httpCode == 401) {
			Log.w(TAG, "GraphQL HTTP 401: ${rawBody.take(300)}")
			throw ScrobblerAuthRequiredException(ScrobblerService.HARDCOVER)
		}
		if (httpCode !in 200..299) {
			val errCode = json?.getStringOrNull("error")
			val errDesc = json?.getStringOrNull("error_description")
				?: json?.getStringOrNull("message")
				?: errCode
				?: rawBody.take(240)
			val missingScope = json?.getStringOrNull("scope")
			Log.w(TAG, "GraphQL HTTP $httpCode (error=$errCode, scope=$missingScope): $errDesc")
			if (httpCode == 403 && errCode == "insufficient_scope") {
				val scopeHint = if (!missingScope.isNullOrBlank()) " ($missingScope)" else ""
				throw IllegalStateException("Hardcover permission missing$scopeHint — reconnect Hardcover and grant library write access.")
			}
			throw IOException("Hardcover API HTTP $httpCode: $errDesc")
		}
		if (json == null) {
			throw IOException("Hardcover API returned invalid JSON (HTTP $httpCode)")
		}
		json.optJSONArray("errors")?.let { errors ->
			if (errors.length() > 0) {
				Log.w(TAG, "GraphQL errors: ${errors.toString().take(400)}")
				throw GraphQLException(errors)
			}
		}
		json.getStringOrNull("error")?.takeIf { it.isNotBlank() }?.let { topErr ->
			val desc = json.getStringOrNull("error_description") ?: topErr
			Log.w(TAG, "GraphQL top-level error: $desc")
			throw IOException("Hardcover API error: $desc")
		}
		return json.optJSONObject("data") ?: JSONObject()
	}

	companion object {
		private const val TAG = "HardcoverRepository"
		private val WORK_ID_REGEX = Regex("OL(\\d+)W")

		private val TEST_MODE_USER = ScrobblerUser(
			id = 1L,
			nickname = "Test Mode (Books & Novels)",
			avatar = null,
			service = ScrobblerService.HARDCOVER,
		)

		internal suspend fun searchOpenLibraryWithClient(
			okHttp: OkHttpClient,
			query: String,
			offset: Int = 0,
		): List<ScrobblerManga> {
			val url = "$OPEN_LIBRARY_API/search.json".toHttpUrl().newBuilder()
				.addQueryParameter("q", query.take(120))
				.addQueryParameter("limit", PAGE_SIZE.toString())
				.addQueryParameter("offset", offset.toString())
				.addQueryParameter("fields", "key,title,subtitle,alternative_title,author_name,cover_i,edition_count")
				.build()
			val response = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
			val docs = response.optJSONArray("docs") ?: return emptyList()
			val out = ArrayList<ScrobblerManga>(docs.length())
			for (i in 0 until docs.length()) {
				val doc = docs.optJSONObject(i) ?: continue
				parseOpenLibraryDoc(doc, query)?.let(out::add)
			}
			return out
		}

		internal suspend fun fetchOpenLibraryPopularWithClient(
			okHttp: OkHttpClient,
			limit: Int = 25,
		): List<ScrobblerLibraryEntry> {
			val url = "$OPEN_LIBRARY_API/search.json".toHttpUrl().newBuilder()
				.addQueryParameter("q", "subject:fantasy")
				.addQueryParameter("sort", "rating")
				.addQueryParameter("limit", limit.toString())
				.addQueryParameter("fields", "key,title,alternative_title,author_name,cover_i")
				.build()
			val response = okHttp.newCall(Request.Builder().get().url(url).build()).await().parseJson()
			val docs = response.optJSONArray("docs") ?: return emptyList()
			val out = ArrayList<ScrobblerLibraryEntry>(docs.length())
			for (i in 0 until docs.length()) {
				val doc = docs.optJSONObject(i) ?: continue
				val parsed = parseOpenLibraryDoc(doc, "") ?: continue
				out.add(
					ScrobblerLibraryEntry(
						service = ScrobblerService.HARDCOVER,
						rateId = parsed.id.toInt(),
						targetId = parsed.id,
						title = parsed.name,
						altTitles = parsed.extraTitles,
						coverUrl = parsed.cover,
						status = ScrobblingStatus.READING,
						chaptersRead = 0,
						rating = 0f,
						externalUrl = parsed.url,
					),
				)
			}
			return out
		}

		private fun parseOpenLibraryDoc(doc: JSONObject, query: String): ScrobblerManga? {
			val key = doc.getStringOrNull("key") ?: return null
			val id = WORK_ID_REGEX.find(key)?.groupValues?.getOrNull(1)?.toLongOrNull()
				?: abs(key.hashCode().toLong()).coerceAtLeast(1L)
			val title = doc.getStringOrNull("title")?.takeIf { it.isNotBlank() } ?: return null
			val subtitle = doc.getStringOrNull("subtitle")?.takeIf { it.isNotBlank() }
			val author = doc.optJSONArray("author_name")?.optString(0)?.takeIf { it.isNotBlank() }
			val coverId = doc.optLong("cover_i", 0L).takeIf { it > 0L }
			val altsArr = doc.optJSONArray("alternative_title")
			val extras = buildList {
				val baseTitle = title.substringBefore(":").substringBefore(" - ").trim()
				if (baseTitle.length >= 4 && !baseTitle.equals(title, ignoreCase = true)) {
					add(baseTitle)
				}
				if (subtitle != null) add("$title: $subtitle")
				if (altsArr != null) {
					for (j in 0 until altsArr.length()) {
						altsArr.optString(j)?.takeIf { it.isNotBlank() }?.let(::add)
					}
				}
			}.distinct()
			return ScrobblerManga(
				id = id,
				name = title,
				altName = author ?: subtitle,
				cover = if (coverId != null) "${OPEN_LIBRARY_COVERS}${coverId}-M.jpg" else null,
				url = "$OPEN_LIBRARY_API$key",
				isBestMatch = title.equals(query, ignoreCase = true) ||
					extras.any { it.equals(query, ignoreCase = true) },
				extraTitles = extras,
				isNovel = true,
				popularity = doc.optInt("edition_count", 0),
			)
		}

		private fun parseStatusId(statusId: Int): ScrobblingStatus? = when (statusId) {
			1 -> ScrobblingStatus.PLANNED
			2 -> ScrobblingStatus.READING
			3 -> ScrobblingStatus.COMPLETED
			4 -> ScrobblingStatus.ON_HOLD
			5 -> ScrobblingStatus.DROPPED
			else -> null
		}
	}
}
