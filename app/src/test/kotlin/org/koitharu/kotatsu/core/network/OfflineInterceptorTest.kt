package org.koitharu.kotatsu.core.network

import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class OfflineInterceptorTest {

	@Test
	fun `recognizes loopback, lan, and tailscale hosts as local or private`() {
		val locals = listOf(
			"localhost",
			"sub.localhost",
			"komga.local",
			"kavita.lan",
			"nas.home.arpa",
			"suwayomi.internal",
			"komga",
			"127.0.0.1",
			"10.0.0.5",
			"172.16.0.1",
			"172.31.255.254",
			"192.168.1.42",
			"169.254.10.20",
			"100.64.0.1",
			"100.127.255.254",
			"::1",
			"[::1]",
			"fd7a:115c:a1e0::1",
			"fc00::1234",
			"fe80::1%wlan0",
			"::ffff:192.168.1.10",
		)
		for (host in locals) {
			assertTrue("Expected $host to be local/private", OfflineInterceptor.isLocalOrPrivateHost(host))
		}
	}

	@Test
	fun `treats public domains and ips as non-local`() {
		val publics = listOf(
			"mangadex.org",
			"api.mangadex.org",
			"1.1.1.1",
			"8.8.8.8",
			"172.15.255.255",
			"172.32.0.1",
			"100.63.255.255",
			"100.128.0.1",
			"2606:4700:4700::1111",
		)
		for (host in publics) {
			assertFalse("Expected $host to be public", OfflineInterceptor.isLocalOrPrivateHost(host))
		}
	}

	@Test
	fun `fails fast with UnknownHostException when OS offline and cache misses`() {
		var sawForceCache = false
		val interceptor = OfflineInterceptor(
			isOsOnline = { false },
			isOnline = { false },
			reportReachable = {},
			reportConnectionFailure = {},
		)
		val chain = fakeChain(Request.Builder().url("https://example.org/manga").build()) { req ->
			sawForceCache = req.cacheControl.onlyIfCached
			syntheticResponse(req, HttpURLConnection.HTTP_GATEWAY_TIMEOUT, hasNetworkResponse = false)
		}

		try {
			interceptor.intercept(chain)
			fail("Expected UnknownHostException")
		} catch (_: UnknownHostException) {
			assertTrue(sawForceCache)
		}
	}

	@Test
	fun `serves disk cache when OS offline and cache hits`() {
		val interceptor = OfflineInterceptor(
			isOsOnline = { false },
			isOnline = { false },
			reportReachable = {},
			reportConnectionFailure = {},
		)
		val chain = fakeChain(Request.Builder().url("https://example.org/manga").build()) { req ->
			assertTrue(req.cacheControl.onlyIfCached)
			syntheticResponse(req, HttpURLConnection.HTTP_OK, hasNetworkResponse = false)
		}

		val response = interceptor.intercept(chain)
		assertEquals(HttpURLConnection.HTTP_OK, response.code)
	}

	@Test
	fun `allows local and tailscale hosts even when OS is offline`() {
		var proceededWithoutForceCache = false
		val interceptor = OfflineInterceptor(
			isOsOnline = { false },
			isOnline = { false },
			reportReachable = {},
			reportConnectionFailure = {},
		)
		val chain = fakeChain(Request.Builder().url("http://100.80.10.5:8080/opds").build()) { req ->
			proceededWithoutForceCache = !req.cacheControl.onlyIfCached
			syntheticResponse(req, HttpURLConnection.HTTP_OK, hasNetworkResponse = true)
		}

		val response = interceptor.intercept(chain)
		assertEquals(HttpURLConnection.HTTP_OK, response.code)
		assertTrue(proceededWithoutForceCache)
	}

	@Test
	fun `passive vpn tunnel block fails normal requests fast but lets FORCE_NETWORK probe through`() {
		var reachableCalls = 0
		val interceptor = OfflineInterceptor(
			isOsOnline = { true },
			isOnline = { false },
			reportReachable = { reachableCalls++ },
			reportConnectionFailure = {},
		)

		val normalChain = fakeChain(Request.Builder().url("https://example.org/a").build()) { req ->
			assertTrue(req.cacheControl.onlyIfCached)
			syntheticResponse(req, HttpURLConnection.HTTP_GATEWAY_TIMEOUT, hasNetworkResponse = false)
		}
		try {
			interceptor.intercept(normalChain)
			fail("Expected UnknownHostException for normal request during VPN tunnel cooldown")
		} catch (_: UnknownHostException) {
			// expected
		}

		val forcedRequest = Request.Builder()
			.url("https://example.org/a")
			.cacheControl(CacheControl.FORCE_NETWORK)
			.build()
		val forcedChain = fakeChain(forcedRequest) { req ->
			assertFalse(req.cacheControl.onlyIfCached)
			syntheticResponse(req, HttpURLConnection.HTTP_OK, hasNetworkResponse = true)
		}
		val response = interceptor.intercept(forcedChain)
		assertEquals(HttpURLConnection.HTTP_OK, response.code)
		assertEquals(1, reachableCalls)
	}

	@Test
	fun `reports only connection-level failures to vpn tunnel tracker`() {
		val failedHosts = mutableListOf<String>()
		val interceptor = OfflineInterceptor(
			isOsOnline = { true },
			isOnline = { true },
			reportReachable = {},
			reportConnectionFailure = { failedHosts += it },
		)

		val connectFailChain = fakeChain(Request.Builder().url("https://source-a.example/list").build()) {
			throw ConnectException("Connection refused")
		}
		try {
			interceptor.intercept(connectFailChain)
			fail("Expected ConnectException")
		} catch (_: ConnectException) {
			// expected
		}
		assertEquals(listOf("source-a.example"), failedHosts)

		val readTimeoutChain = fakeChain(Request.Builder().url("https://source-b.example/list").build()) {
			throw SocketTimeoutException("Read timed out")
		}
		try {
			interceptor.intercept(readTimeoutChain)
			fail("Expected SocketTimeoutException")
		} catch (_: SocketTimeoutException) {
			// expected
		}
		assertEquals(listOf("source-a.example"), failedHosts)
	}

	private fun syntheticResponse(
		request: Request,
		code: Int,
		hasNetworkResponse: Boolean,
	): Response {
		val base = Response.Builder()
			.request(request)
			.protocol(Protocol.HTTP_1_1)
			.code(code)
			.message("msg")
			.body("".toResponseBody())
		if (hasNetworkResponse) {
			val net = Response.Builder()
				.request(request)
				.protocol(Protocol.HTTP_1_1)
				.code(code)
				.message("msg")
				.build()
			base.networkResponse(net)
		}
		return base.build()
	}

	private fun fakeChain(request: Request, onProceed: (Request) -> Response): Interceptor.Chain =
		object : Interceptor.Chain {
			override fun request(): Request = request
			override fun proceed(request: Request): Response = onProceed(request)
			override fun connection(): Connection? = null
			override fun call(): Call = throw UnsupportedOperationException()
			override fun connectTimeoutMillis(): Int = 10_000
			override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
			override fun readTimeoutMillis(): Int = 10_000
			override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
			override fun writeTimeoutMillis(): Int = 10_000
			override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
		}
}
