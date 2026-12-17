package org.koitharu.kotatsu.core.os

import android.content.Context
import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback
import android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import coil3.network.ConnectivityChecker
import kotlinx.coroutines.flow.first
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.MediatorStateFlow
import org.koitharu.kotatsu.core.util.ext.connectivityManager
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug

class NetworkState(
	private val connectivityManager: ConnectivityManager,
	private val settings: AppSettings,
) : MediatorStateFlow<Boolean>(connectivityManager.isOnline(settings)), ConnectivityChecker {

	private val callback = NetworkCallbackImpl()
	private val defaultCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
		NetworkCallbackImpl()
	} else {
		null
	}
	private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
	private val tunnelCooldownRunnable = Runnable { invalidate() }
	private val vpnTunnelHealth = VpnTunnelHealthTracker()

	@Volatile
	private var lastActiveNetworkHandle: Long = connectivityManager.activeNetwork?.networkHandle ?: NO_NETWORK_HANDLE

	@Volatile
	private var lastOsOnline: Boolean = connectivityManager.isOnline(settings)

	init {
		activeInstance = this
	}

	override val value: Boolean
		get() = isOnline()

	override fun isOnline(): Boolean {
		if (!isOsOnline()) {
			return false
		}
		if (settings.isOfflineCheckDisabled) {
			return true
		}
		if (isActiveNetworkVpn() && vpnTunnelHealth.isUnreachable()) {
			return false
		}
		return true
	}

	/**
	 * OS-level connectivity verdict only (excludes passive VPN tunnel failure tracking).
	 */
	fun isOsOnline(): Boolean = connectivityManager.isOnline(settings)

	/**
	 * Whether the active network is currently routed through a VPN / tunnel transport.
	 */
	fun isActiveNetworkVpn(): Boolean {
		val active = connectivityManager.activeNetwork ?: return false
		val capabilities = connectivityManager.safeNetworkCapabilities(active) ?: return false
		return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
	}

	/**
	 * Records that a network response arrived from a remote host, clearing any passive VPN
	 * tunnel-unreachable state.
	 */
	fun reportVpnReachable() {
		if (vpnTunnelHealth.recordSuccess()) {
			cancelTunnelCooldown()
			invalidate()
		}
	}

	/**
	 * Records a connection-level failure to a public [host]. Only affects online state while the
	 * active network is a VPN (where Android's own validation probe runs on the underlying physical
	 * network and cannot detect a blackholed/stalled app VPN tunnel).
	 */
	fun reportVpnConnectionFailure(host: String) {
		if (settings.isOfflineCheckDisabled || !isActiveNetworkVpn()) {
			return
		}
		val transitionedToUnreachable = vpnTunnelHealth.recordFailure(host)
		if (transitionedToUnreachable) {
			invalidate()
			scheduleTunnelCooldown()
		}
	}

	@Synchronized
	override fun onActive() {
		invalidate()
		// Request NET_CAPABILITY_INTERNET without NET_CAPABILITY_NOT_VPN so we observe both
		// underlying physical networks (Wi-Fi/Cellular/Ethernet/etc.) and VPN interfaces,
		// including capability transitions like losing NET_CAPABILITY_VALIDATED.
		val request = NetworkRequest.Builder()
			.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
			.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
			.build()
		runCatching {
			connectivityManager.registerNetworkCallback(request, callback)
		}.onFailure { it.printStackTraceDebug() }
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			defaultCallback?.let { cb ->
				runCatching {
					connectivityManager.registerDefaultNetworkCallback(cb)
				}.onFailure { it.printStackTraceDebug() }
			}
		}
	}

	@Synchronized
	override fun onInactive() {
		runCatching {
			connectivityManager.unregisterNetworkCallback(callback)
		}.onFailure { it.printStackTraceDebug() }
		defaultCallback?.let { cb ->
			runCatching {
				connectivityManager.unregisterNetworkCallback(cb)
			}.onFailure { it.printStackTraceDebug() }
		}
		cancelTunnelCooldown()
	}

	fun isMetered(): Boolean {
		return connectivityManager.isActiveNetworkMetered
	}

	fun isDataSaverEnabled(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
		&& connectivityManager.restrictBackgroundStatus == RESTRICT_BACKGROUND_STATUS_ENABLED

	fun isRestricted() = isMetered() && isDataSaverEnabled()

	fun isOfflineOrRestricted() = !isOnline() || isRestricted()

	suspend fun awaitForConnection() {
		if (value) {
			return
		}
		first { it }
	}

	private fun invalidate(excludedNetwork: Network? = null) {
		val activeHandle = connectivityManager.activeNetwork
			?.takeUnless { it == excludedNetwork }
			?.networkHandle
			?: NO_NETWORK_HANDLE
		val osOnline = connectivityManager.isOnline(settings, excludedNetwork)
		lastActiveNetworkHandle = activeHandle
		lastOsOnline = osOnline
		val online = osOnline && (settings.isOfflineCheckDisabled || !isActiveNetworkVpn(excludedNetwork) || !vpnTunnelHealth.isUnreachable())
		publishValue(online)
	}

	private fun isActiveNetworkVpn(excludedNetwork: Network?): Boolean {
		val active = connectivityManager.activeNetwork ?: return false
		if (active == excludedNetwork) return false
		val capabilities = connectivityManager.safeNetworkCapabilities(active) ?: return false
		return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
	}

	private fun onNetworkTopologyChanged(excludedNetwork: Network? = null) {
		vpnTunnelHealth.reset()
		cancelTunnelCooldown()
		invalidate(excludedNetwork)
	}

	private fun onCapabilitiesUpdated() {
		val activeHandle = connectivityManager.activeNetwork?.networkHandle ?: NO_NETWORK_HANDLE
		val osOnline = connectivityManager.isOnline(settings)
		// Android fires onCapabilitiesChanged on RSSI / bandwidth fluctuations too; only reset the
		// passive VPN tunnel tracker when the active network or OS online verdict actually changed.
		if (activeHandle != lastActiveNetworkHandle || osOnline != lastOsOnline) {
			vpnTunnelHealth.reset()
			cancelTunnelCooldown()
		}
		invalidate()
	}

	private fun scheduleTunnelCooldown() {
		runCatching {
			mainHandler.removeCallbacks(tunnelCooldownRunnable)
			mainHandler.postDelayed(tunnelCooldownRunnable, VpnTunnelHealthTracker.UNREACHABLE_COOLDOWN_MS)
		}
	}

	private fun cancelTunnelCooldown() {
		runCatching {
			mainHandler.removeCallbacks(tunnelCooldownRunnable)
		}
	}

	private inner class NetworkCallbackImpl : NetworkCallback() {

		override fun onAvailable(network: Network) = onNetworkTopologyChanged()

		override fun onLost(network: Network) = onNetworkTopologyChanged(excludedNetwork = network)

		override fun onUnavailable() = onNetworkTopologyChanged()

		override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
			onCapabilitiesUpdated()
		}
	}

	internal data class NetworkSnapshot(
		val hasInternet: Boolean,
		val isValidated: Boolean,
		val isNotSuspended: Boolean,
		val isVpn: Boolean,
		val hasUsableTransport: Boolean,
	) {

		val isUsable: Boolean
			get() = hasInternet && isValidated && isNotSuspended
	}

	/**
	 * Tracks connection-level failures while a VPN is active to detect a blackholed/stalled VPN
	 * tunnel whose underlying Wi-Fi/cellular network still passes Android's own validation probe.
	 *
	 * Requires failures to at least [MIN_DISTINCT_FAILED_HOSTS] distinct public hosts within
	 * [FAILURE_WINDOW_MS] with no intervening success, so a single unreachable manga source never
	 * marks the device offline. Expires automatically after [UNREACHABLE_COOLDOWN_MS] and resets
	 * immediately on any successful response or OS network topology change.
	 */
	internal class VpnTunnelHealthTracker(
		private val clock: () -> Long = System::currentTimeMillis,
	) {

		private val recentFailedHosts = LinkedHashMap<String, Long>()
		private var unreachableUntilMs: Long = 0L

		@Synchronized
		fun isUnreachable(): Boolean {
			val now = clock()
			if (unreachableUntilMs == 0L) {
				return false
			}
			if (now >= unreachableUntilMs) {
				unreachableUntilMs = 0L
				recentFailedHosts.clear()
				return false
			}
			return true
		}

		/**
		 * @return `true` if the tracker transitioned from unreachable to reachable.
		 */
		@Synchronized
		fun recordSuccess(): Boolean {
			val wasUnreachable = unreachableUntilMs > clock()
			unreachableUntilMs = 0L
			recentFailedHosts.clear()
			return wasUnreachable
		}

		/**
		 * @return `true` if the tracker newly transitioned into the unreachable state (or refreshed it).
		 */
		@Synchronized
		fun recordFailure(host: String): Boolean {
			val normalized = host.trim().lowercase()
			if (normalized.isEmpty()) {
				return false
			}
			val now = clock()
			val cutoff = now - FAILURE_WINDOW_MS
			val iterator = recentFailedHosts.entries.iterator()
			while (iterator.hasNext()) {
				if (iterator.next().value < cutoff) {
					iterator.remove()
				}
			}
			recentFailedHosts[normalized] = now
			if (recentFailedHosts.size >= MIN_DISTINCT_FAILED_HOSTS) {
				val wasUnreachable = unreachableUntilMs > now
				unreachableUntilMs = now + UNREACHABLE_COOLDOWN_MS
				return !wasUnreachable
			}
			return false
		}

		@Synchronized
		fun reset() {
			unreachableUntilMs = 0L
			recentFailedHosts.clear()
		}

		companion object {
			const val MIN_DISTINCT_FAILED_HOSTS = 2
			const val FAILURE_WINDOW_MS = 30_000L
			const val UNREACHABLE_COOLDOWN_MS = 15_000L
		}
	}

	companion object {

		private const val NO_NETWORK_HANDLE = -1L

		@Volatile
		private var activeInstance: NetworkState? = null

		fun isOnline(context: Context): Boolean {
			activeInstance?.let { return it.isOnline() }
			return context.connectivityManager.isOnline(AppSettings(context.applicationContext))
		}

		fun ConnectivityManager.isOnline(
			settings: AppSettings,
			excludedNetwork: Network? = null,
		): Boolean {
			if (settings.isOfflineCheckDisabled) {
				return true
			}
			return hasValidatedInternet(this, excludedNetwork)
		}

		/**
		 * Android's verdict that the active network reaches the internet, ignoring the
		 * "disable connectivity check" setting. For VPN/tunneled active networks, also verifies
		 * that an underlying non-VPN network is validated and not suspended.
		 */
		fun hasValidatedInternet(
			connectivityManager: ConnectivityManager,
			excludedNetwork: Network? = null,
		): Boolean {
			val active = connectivityManager.activeNetwork
				?.takeUnless { it == excludedNetwork }
				?: return false
			val activeSnapshot = connectivityManager.safeNetworkCapabilities(active)?.toSnapshot()
				?: return false
			val allSnapshots = if (activeSnapshot.isVpn) {
				connectivityManager.snapshotAllNetworks(excludedNetwork)
			} else {
				emptyList()
			}
			return evaluateOnline(
				active = activeSnapshot,
				allNetworks = allSnapshots,
				isOfflineCheckDisabled = false,
			)
		}

		internal fun evaluateOnline(
			active: NetworkSnapshot?,
			allNetworks: List<NetworkSnapshot>,
			isOfflineCheckDisabled: Boolean,
		): Boolean {
			if (isOfflineCheckDisabled) {
				return true
			}
			if (active == null || !active.isUsable) {
				return false
			}
			if (!active.isVpn) {
				return active.hasUsableTransport
			}
			// A VPN/tunneled interface cannot reach the internet without a working underlying
			// transport. On Android, app VpnService interfaces (e.g. WireGuard, Tailscale, AdGuard,
			// NetGuard, Always-on VPN) can remain the activeNetwork—and even keep
			// NET_CAPABILITY_VALIDATED—after Wi-Fi/cellular disconnect or lose internet access.
			return allNetworks.any { !it.isVpn && it.isUsable && it.hasUsableTransport }
		}

		private fun ConnectivityManager.safeNetworkCapabilities(network: Network): NetworkCapabilities? =
			runCatching { getNetworkCapabilities(network) }.getOrNull()

		@Suppress("DEPRECATION")
		private fun ConnectivityManager.snapshotAllNetworks(excludedNetwork: Network?): List<NetworkSnapshot> {
			val networks = runCatching { allNetworks }.getOrNull() ?: return emptyList()
			return buildList(networks.size) {
				for (network in networks) {
					if (network == excludedNetwork) continue
					safeNetworkCapabilities(network)?.toSnapshot()?.let(::add)
				}
			}
		}

		private fun NetworkCapabilities.toSnapshot(): NetworkSnapshot = NetworkSnapshot(
			hasInternet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
			isValidated = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
			isNotSuspended = Build.VERSION.SDK_INT < Build.VERSION_CODES.P
				|| hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED),
			isVpn = hasTransport(NetworkCapabilities.TRANSPORT_VPN),
			hasUsableTransport = hasPhysicalInternetTransport(),
		)

		private fun NetworkCapabilities.hasPhysicalInternetTransport(): Boolean {
			if (hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
				|| hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
				|| hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
				|| hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)
			) {
				return true
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
				&& hasTransport(NetworkCapabilities.TRANSPORT_USB)
			) {
				return true
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
				&& hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE)
			) {
				return true
			}
			return false
		}
	}
}
