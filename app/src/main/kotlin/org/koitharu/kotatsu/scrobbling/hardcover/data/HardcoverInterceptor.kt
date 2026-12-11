package org.koitharu.kotatsu.scrobbling.hardcover.data

import okhttp3.Interceptor
import okhttp3.Response
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.ScrobblerAuthRequiredException
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.net.HttpURLConnection

private const val USER_AGENT_HARDCOVER = "Kotatsu-Redo/1.0 (Android; https://github.com/Kotatsu-Redo/Kotatsu-Redo)"
private const val JSON = "application/json"

class HardcoverInterceptor(private val storage: ScrobblerStorage) : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		val sourceRequest = chain.request()
		val request = sourceRequest.newBuilder()
			.header(CommonHeaders.USER_AGENT, USER_AGENT_HARDCOVER)
			.header(CommonHeaders.ACCEPT, JSON)
		val isHardcoverHost = sourceRequest.url.host.endsWith("hardcover.app", ignoreCase = true)
		val isOAuthRequest = sourceRequest.url.pathSegments.contains("oauth2")
		if (isHardcoverHost && !isOAuthRequest) {
			storage.accessToken?.trim()?.takeIf { it.isNotEmpty() }?.let { rawToken ->
				val token = rawToken.removePrefix("Bearer ").removePrefix("bearer ").trim()
				request.header(CommonHeaders.AUTHORIZATION, "Bearer $token")
			}
		}
		val response = chain.proceed(request.build())
		if (isHardcoverHost && !isOAuthRequest && response.code == HttpURLConnection.HTTP_UNAUTHORIZED && storage.accessToken != null) {
			throw ScrobblerAuthRequiredException(ScrobblerService.HARDCOVER)
		}
		return response
	}
}
