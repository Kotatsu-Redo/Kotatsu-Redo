package org.koitharu.kotatsu.scrobbling.comick.data

import okhttp3.Interceptor
import okhttp3.Response
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.ScrobblerAuthRequiredException
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.net.HttpURLConnection

private const val USER_AGENT_COMICK = "Kotatsu-Redo/1.0 (Android; https://github.com/Kotatsu-Redo/Kotatsu-Redo)"
private const val JSON = "application/json"

class ComickInterceptor(private val storage: ScrobblerStorage) : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		val sourceRequest = chain.request()
		val request = sourceRequest.newBuilder()
			.header(CommonHeaders.USER_AGENT, USER_AGENT_COMICK)
			.header(CommonHeaders.ACCEPT, JSON)
		val isAuthRequest = sourceRequest.url.pathSegments.contains("oauth2")
		if (!isAuthRequest) {
			storage.accessToken?.let { token ->
				request.header(CommonHeaders.AUTHORIZATION, "Bearer $token")
			}
		}
		val response = chain.proceed(request.build())
		if (!isAuthRequest && response.code == HttpURLConnection.HTTP_UNAUTHORIZED && storage.accessToken != null) {
			throw ScrobblerAuthRequiredException(ScrobblerService.COMICK)
		}
		return response
	}
}
