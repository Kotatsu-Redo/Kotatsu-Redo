package org.koitharu.kotatsu.core.util.ext

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.exceptions.CaughtException
import org.koitharu.kotatsu.core.exceptions.WrapperIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NetworkErrorTest {

	@Test
	fun `recognizes direct and wrapped network errors`() {
		assertTrue(UnknownHostException("offline").isNetworkError())
		assertTrue(ConnectException("refused").isNetworkError())
		assertTrue(NoRouteToHostException("unreachable").isNetworkError())
		assertTrue(SocketTimeoutException("timeout").isNetworkError())
		assertTrue(CaughtException(UnknownHostException("offline")).isNetworkError())
		assertTrue(WrapperIOException(ConnectException("no network")).isNetworkError())
		assertTrue(RuntimeException("outer", UnknownHostException("inner")).isNetworkError())
	}

	@Test
	fun `does not classify non-network exceptions as network errors`() {
		assertFalse(IllegalStateException("bug").isNetworkError())
		assertFalse(CaughtException(IllegalArgumentException("bad")).isNetworkError())
	}
}
