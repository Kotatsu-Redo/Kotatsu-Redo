package org.koitharu.kotatsu.scrobbling.mal.data

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.internal.closeQuietly
import okio.IOException
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.util.mimeType
import org.koitharu.kotatsu.parsers.util.parseHtml
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.ScrobblerAuthRequiredException
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.net.HttpURLConnection
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

private const val JSON = "application/json"
private const val HTML = "text/html"

class MALInterceptor(
	private val storage: ScrobblerStorage,
	private val clientId: String = "",
) : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		val sourceRequest = chain.request()
		val request = sourceRequest.newBuilder()
		request.header(CommonHeaders.ACCEPT, JSON)
		val isAuthRequest = sourceRequest.url.pathSegments.any { it.startsWith("oauth") }
		if (!isAuthRequest) {
			val token = storage.accessToken
			if (token != null) {
				request.header(CommonHeaders.AUTHORIZATION, "Bearer $token")
			} else if (clientId.isNotBlank()) {
				request.header("X-MAL-CLIENT-ID", clientId)
			}
		}
		val response = chain.proceed(request.build())
		if (!isAuthRequest && response.code == HttpURLConnection.HTTP_UNAUTHORIZED) {
			response.closeQuietly()
			throw ScrobblerAuthRequiredException(ScrobblerService.MAL)
		}
		if (response.code == 429 || response.code == HttpURLConnection.HTTP_UNAVAILABLE) {
			val retryAfter = response.header(CommonHeaders.RETRY_AFTER)?.let(::parseRetryAfter) ?: 0L
			val url = response.request.url.toString()
			response.closeQuietly()
			throw TooManyRequestExceptions(url = url, retryAfter = retryAfter)
		}
		if (response.mimeType == HTML) {
			throw IOException(response.parseHtml().title())
		}
		if (!response.isSuccessful && !response.isRedirect) {
			val bodyText = runCatching { response.body?.string() }.getOrNull().orEmpty()
			response.closeQuietly()
			throw IOException(formatErrorMessage(response.code, response.message, bodyText))
		}
		return response
	}

	private fun formatErrorMessage(code: Int, message: String, bodyText: String): String {
		val parsed = runCatching {
			val json = org.json.JSONObject(bodyText)
			json.optString("message").ifBlank { json.optString("error") }
		}.getOrNull().orEmpty()
		return if (parsed.isNotBlank()) {
			"MAL API error ($code): $parsed"
		} else {
			"$code $message".trim()
		}
	}

	private fun parseRetryAfter(value: String): Long = runCatching {
		value.toLongOrNull()?.let { TimeUnit.SECONDS.toMillis(it) }
			?: ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
	}.getOrDefault(0L)

}
