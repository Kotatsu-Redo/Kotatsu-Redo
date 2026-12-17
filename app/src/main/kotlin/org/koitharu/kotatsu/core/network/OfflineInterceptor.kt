package org.koitharu.kotatsu.core.network

import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.Response
import okio.IOException
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.sourcescore.domain.ProbeFailureFilter
import java.net.HttpURLConnection
import java.net.UnknownHostException

/**
 * Prevents OkHttp from hanging on dead/blackholed sockets when the device (or active VPN tunnel)
 * has no internet access, while still letting OkHttp serve valid disk-cached responses and
 * allowing local/LAN/Tailscale hosts through.
 *
 * Also feeds public-host network outcomes back into [NetworkState] so a silently stalled VPN
 * tunnel (whose underlying Wi-Fi/cellular still passes Android's validation) is detected passively.
 */
class OfflineInterceptor internal constructor(
	private val isOsOnline: () -> Boolean,
	private val isOnline: () -> Boolean,
	private val reportReachable: () -> Unit,
	private val reportConnectionFailure: (host: String) -> Unit,
) : Interceptor {

	constructor(networkState: NetworkState) : this(
		isOsOnline = networkState::isOsOnline,
		isOnline = networkState::isOnline,
		reportReachable = networkState::reportVpnReachable,
		reportConnectionFailure = networkState::reportVpnConnectionFailure,
	)

	override fun intercept(chain: Interceptor.Chain): Response {
		val request = chain.request()
		val host = request.url.host
		if (isLocalOrPrivateHost(host)) {
			return chain.proceed(request)
		}

		val osOnline = isOsOnline()
		val effectivelyOnline = osOnline && isOnline()
		// When OS itself says offline, never hit the network (still try HTTP cache first).
		// When only the passive VPN tunnel tracker tripped, let explicit FORCE_NETWORK / no-cache
		// requests through as a probe so a manual refresh can immediately recover.
		val blockNetwork = !osOnline || (!effectivelyOnline && !request.cacheControl.noCache)
		if (blockNetwork) {
			val cacheOnlyRequest = request.newBuilder()
				.cacheControl(CacheControl.FORCE_CACHE)
				.build()
			val cachedResponse = chain.proceed(cacheOnlyRequest)
			if (cachedResponse.code == HttpURLConnection.HTTP_GATEWAY_TIMEOUT && cachedResponse.networkResponse == null) {
				cachedResponse.close()
				throw UnknownHostException("No internet connection")
			}
			return cachedResponse
		}

		return try {
			val response = chain.proceed(request)
			if (response.networkResponse != null) {
				reportReachable()
			}
			response
		} catch (e: IOException) {
			if (ProbeFailureFilter.isConnectionLevel(e)) {
				reportConnectionFailure(host)
			}
			throw e
		}
	}

	companion object {

		/**
		 * Pure syntactic check (never triggers DNS) for loopback, LAN, and VPN-internal hosts such
		 * as self-hosted Komga/Kavita/Suwayomi/OPDS servers on private IPs or Tailscale.
		 */
		internal fun isLocalOrPrivateHost(rawHost: String): Boolean {
			val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase()
			if (host.isEmpty()) {
				return false
			}
			if (host == "localhost"
				|| host.endsWith(".localhost")
				|| host.endsWith(".local")
				|| host.endsWith(".lan")
				|| host.endsWith(".home.arpa")
				|| host.endsWith(".internal")
				|| !host.contains('.') && !host.contains(':')
			) {
				return true
			}
			if (host.contains(':')) {
				return isLocalOrPrivateIpv6(host)
			}
			return isLocalOrPrivateIpv4(host)
		}

		private fun isLocalOrPrivateIpv4(host: String): Boolean {
			val parts = host.split('.')
			if (parts.size != 4) {
				return false
			}
			val a = parts[0].toIntOrNull() ?: return false
			val b = parts[1].toIntOrNull() ?: return false
			val c = parts[2].toIntOrNull() ?: return false
			val d = parts[3].toIntOrNull() ?: return false
			if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) {
				return false
			}
			return a == 0
				|| a == 10
				|| a == 127
				|| (a == 100 && b in 64..127)
				|| (a == 169 && b == 254)
				|| (a == 172 && b in 16..31)
				|| (a == 192 && b == 168)
		}

		private fun isLocalOrPrivateIpv6(host: String): Boolean {
			val withoutZone = host.substringBefore('%')
			if (withoutZone == "::1" || withoutZone == "::" || withoutZone == "0:0:0:0:0:0:0:1") {
				return true
			}
			if (withoutZone.startsWith("::ffff:")) {
				val tail = withoutZone.removePrefix("::ffff:")
				if (tail.contains('.')) {
					return isLocalOrPrivateIpv4(tail)
				}
			}
			val firstHextet = withoutZone.substringBefore(':').toIntOrNull(16) ?: return false
			// fc00::/7 (Unique Local Addresses, including Tailscale fd7a::)
			if ((firstHextet and 0xFE00) == 0xFC00) {
				return true
			}
			// fe80::/10 (Link-local)
			if ((firstHextet and 0xFFC0) == 0xFE80) {
				return true
			}
			return false
		}
	}
}
