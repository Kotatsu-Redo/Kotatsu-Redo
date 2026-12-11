package org.koitharu.kotatsu.scrobbling.hardcover.data

import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import javax.inject.Inject
import javax.inject.Provider

class HardcoverAuthenticator @Inject constructor(
	@ScrobblerType(ScrobblerService.HARDCOVER) private val storage: ScrobblerStorage,
	private val repositoryProvider: Provider<HardcoverRepository>,
) : Authenticator {

	override fun authenticate(route: Route?, response: Response): Request? {
		val accessToken = storage.accessToken ?: return null
		val header = response.request.header(CommonHeaders.AUTHORIZATION)
		if (header?.startsWith("Bearer") != true) return null
		synchronized(this) {
			val newAccessToken = storage.accessToken ?: return null
			if (accessToken != newAccessToken) {
				return response.request.newBuilder()
					.header(CommonHeaders.AUTHORIZATION, "Bearer $newAccessToken")
					.build()
			}
			val updated = runCatching {
				runBlocking { repositoryProvider.get().authorize(null) }
				storage.accessToken
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrNull() ?: return null
			return response.request.newBuilder()
				.header(CommonHeaders.AUTHORIZATION, "Bearer $updated")
				.build()
		}
	}
}
