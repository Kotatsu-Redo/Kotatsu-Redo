package org.koitharu.kotatsu.core.os

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.os.NetworkState.NetworkSnapshot
import org.koitharu.kotatsu.core.os.NetworkState.VpnTunnelHealthTracker

class NetworkStateTest {

	private fun wifi(
		hasInternet: Boolean = true,
		isValidated: Boolean = true,
		isNotSuspended: Boolean = true,
	) = NetworkSnapshot(
		hasInternet = hasInternet,
		isValidated = isValidated,
		isNotSuspended = isNotSuspended,
		isVpn = false,
		hasUsableTransport = true,
	)

	private fun vpn(
		hasInternet: Boolean = true,
		isValidated: Boolean = true,
		isNotSuspended: Boolean = true,
		hasUnderlyingTransportOnVpn: Boolean = false,
	) = NetworkSnapshot(
		hasInternet = hasInternet,
		isValidated = isValidated,
		isNotSuspended = isNotSuspended,
		isVpn = true,
		hasUsableTransport = hasUnderlyingTransportOnVpn,
	)

	@Test
	fun `normal validated physical network is online`() {
		assertTrue(
			NetworkState.evaluateOnline(
				active = wifi(),
				allNetworks = emptyList(),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `null active network is offline even if other networks exist`() {
		// e.g. Always-on VPN lockdown blocking traffic while Wi-Fi is still connected
		assertFalse(
			NetworkState.evaluateOnline(
				active = null,
				allNetworks = listOf(wifi()),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `unvalidated or suspended physical network is offline`() {
		assertFalse(NetworkState.evaluateOnline(wifi(isValidated = false), emptyList(), false))
		assertFalse(NetworkState.evaluateOnline(wifi(isNotSuspended = false), emptyList(), false))
		assertFalse(NetworkState.evaluateOnline(wifi(hasInternet = false), emptyList(), false))
	}

	@Test
	fun `vpn with no underlying physical network is offline even when vpn claims validated`() {
		val activeVpn = vpn(isValidated = true)
		assertFalse(
			NetworkState.evaluateOnline(
				active = activeVpn,
				allNetworks = listOf(activeVpn),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `vpn over unvalidated wifi or suspended cellular is offline`() {
		val activeVpn = vpn(isValidated = true, hasUnderlyingTransportOnVpn = true)
		assertFalse(
			NetworkState.evaluateOnline(
				active = activeVpn,
				allNetworks = listOf(activeVpn, wifi(isValidated = false)),
				isOfflineCheckDisabled = false,
			),
		)
		assertFalse(
			NetworkState.evaluateOnline(
				active = activeVpn,
				allNetworks = listOf(activeVpn, wifi(isNotSuspended = false)),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `unvalidated platform vpn over validated wifi is offline`() {
		val activeVpn = vpn(isValidated = false)
		assertFalse(
			NetworkState.evaluateOnline(
				active = activeVpn,
				allNetworks = listOf(activeVpn, wifi(isValidated = true)),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `validated vpn over validated underlying network is online`() {
		val activeVpn = vpn(isValidated = true)
		assertTrue(
			NetworkState.evaluateOnline(
				active = activeVpn,
				allNetworks = listOf(activeVpn, wifi(isValidated = true)),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `validated vpn over dead wifi plus validated cellular is online`() {
		val activeVpn = vpn(isValidated = true)
		assertTrue(
			NetworkState.evaluateOnline(
				active = activeVpn,
				allNetworks = listOf(activeVpn, wifi(isValidated = false), wifi(isValidated = true)),
				isOfflineCheckDisabled = false,
			),
		)
	}

	@Test
	fun `disable connectivity check setting forces online`() {
		assertTrue(
			NetworkState.evaluateOnline(
				active = null,
				allNetworks = emptyList(),
				isOfflineCheckDisabled = true,
			),
		)
		assertTrue(
			NetworkState.evaluateOnline(
				active = vpn(isValidated = false),
				allNetworks = emptyList(),
				isOfflineCheckDisabled = true,
			),
		)
	}

	@Test
	fun `vpn tunnel health ignores single host failure and duplicate host failures`() {
		var now = 1_000L
		val tracker = VpnTunnelHealthTracker { now }

		assertFalse(tracker.recordFailure("mangadex.org"))
		assertFalse(tracker.isUnreachable())

		now += 1_000L
		assertFalse(tracker.recordFailure("MANGADEX.ORG"))
		assertFalse(tracker.isUnreachable())
	}

	@Test
	fun `vpn tunnel health trips on two distinct hosts and recovers on success, reset, or cooldown`() {
		var now = 10_000L
		val tracker = VpnTunnelHealthTracker { now }

		assertFalse(tracker.recordFailure("host-a.example"))
		assertFalse(tracker.isUnreachable())

		now += 1_000L
		assertTrue(tracker.recordFailure("host-b.example"))
		assertTrue(tracker.isUnreachable())

		// Already unreachable -> does not report a new transition
		assertFalse(tracker.recordFailure("host-c.example"))

		// Cooldown expiration restores reachability automatically
		now += VpnTunnelHealthTracker.UNREACHABLE_COOLDOWN_MS
		assertFalse(tracker.isUnreachable())

		// Trip again, then recover immediately on success
		assertFalse(tracker.recordFailure("host-a.example"))
		assertTrue(tracker.recordFailure("host-b.example"))
		assertTrue(tracker.isUnreachable())
		assertTrue(tracker.recordSuccess())
		assertFalse(tracker.isUnreachable())
		assertFalse(tracker.recordSuccess())

		// Trip again, then reset on topology change
		assertFalse(tracker.recordFailure("host-a.example"))
		assertTrue(tracker.recordFailure("host-b.example"))
		assertTrue(tracker.isUnreachable())
		tracker.reset()
		assertFalse(tracker.isUnreachable())
	}

	@Test
	fun `vpn tunnel health evicts stale failures outside window`() {
		var now = 10_000L
		val tracker = VpnTunnelHealthTracker { now }

		assertFalse(tracker.recordFailure("host-a.example"))
		now += VpnTunnelHealthTracker.FAILURE_WINDOW_MS + 1L
		assertFalse(tracker.recordFailure("host-b.example"))
		assertFalse(tracker.isUnreachable())
	}
}
