package org.koitharu.kotatsu.scrobbling.discord.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import com.discord.socialsdk.rpc.IDiscordRpcCallback
import com.discord.socialsdk.rpc.IDiscordRpcConnection
import com.discord.socialsdk.rpc.IDiscordRpcService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordEvent
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordFrames
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "KotatsuDiscord"
private const val DISCORD_PACKAGE = "com.discord"
private const val SERVICE_ACTION = "com.discord.socialsdk.rpc.IDiscordRpcService"
private const val PROTOCOL_VERSION = "1"

fun isDiscordInstalled(context: Context): Boolean = try {
	context.packageManager.getPackageInfo(DISCORD_PACKAGE, 0)
	true
} catch (_: Exception) {
	false
}

class DiscordAppConnection(
	context: Context,
	private val appId: Long,
	private val listener: DiscordLinkListener,
	private val scope: CoroutineScope,
) : DiscordLink {

	private val context = context.applicationContext
	private val finished = AtomicBoolean(false)

	@Volatile
	private var connection: IDiscordRpcConnection? = null

	@Volatile
	private var service: IBinder? = null

	private var unbound = false

	private val deathRecipient = IBinder.DeathRecipient { end(DiscordCloseReason.Failed("binder died"), notify = true) }

	private val callback = object : IDiscordRpcCallback.Stub() {

		override fun onFrame(frame: String?) {
			if (frame == null || finished.get()) {
				return
			}
			if (BuildConfig.DEBUG) {
				Log.d(TAG, "Frame received: $frame")
			}
			when (val event = DiscordFrames.parse(frame)) {
				DiscordEvent.Ready -> listener.onReady()
				is DiscordEvent.Error -> listener.onError(event.code, event.message)
				DiscordEvent.Other -> Unit
			}
		}

		override fun onClose(code: Int, message: String?) {
			end(DiscordCloseReason.Remote(code, message.orEmpty()), notify = true)
		}
	}

	private val serviceConnection = object : ServiceConnection {

		override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
			// Callbacks come on the main thread, and the connect call is a binder transaction
			scope.launch { handleConnected(binder) }
		}

		override fun onServiceDisconnected(name: ComponentName?) {
			scope.launch { end(DiscordCloseReason.Failed("service disconnected"), notify = true) }
		}

		override fun onNullBinding(name: ComponentName?) {
			scope.launch { end(DiscordCloseReason.Failed("null binding"), notify = true) }
		}

		override fun onBindingDied(name: ComponentName?) {
			scope.launch { end(DiscordCloseReason.Failed("binding died"), notify = true) }
		}
	}

	override fun open() {
		if (!isDiscordInstalled(context)) {
			end(DiscordCloseReason.NotInstalled, notify = true)
			return
		}
		val intent = Intent(SERVICE_ACTION).setPackage(DISCORD_PACKAGE)
		val bound = try {
			context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
		} catch (e: SecurityException) {
			Log.w(TAG, "Binding to the Discord app was refused", e)
			false
		} catch (e: RuntimeException) {
			Log.w(TAG, "Binding to the Discord app failed", e)
			false
		}
		if (!bound) {
			end(DiscordCloseReason.Failed("bind failed"), notify = true)
		}
	}

	override fun send(frame: String): Boolean {
		val conn = connection ?: return false
		if (finished.get()) {
			return false
		}
		if (BuildConfig.DEBUG) {
			Log.d(TAG, "Frame sent: $frame")
		}
		return try {
			conn.sendFrame(frame)
			true
		} catch (e: RemoteException) {
			Log.w(TAG, "Sending a frame failed", e)
			false
		} catch (e: RuntimeException) {
			Log.w(TAG, "Sending a frame failed", e)
			false
		}
	}

	override fun close() {
		end(reason = null, notify = false)
	}

	private fun handleConnected(binder: IBinder?) {
		if (finished.get()) {
			return
		}
		if (binder == null) {
			end(DiscordCloseReason.Failed("null binder"), notify = true)
			return
		}
		val conn = try {
			binder.linkToDeath(deathRecipient, 0)
			service = binder
			IDiscordRpcService.Stub.asInterface(binder)?.connect(appId, PROTOCOL_VERSION, callback)
		} catch (e: RemoteException) {
			Log.w(TAG, "Connecting to the Discord app failed", e)
			null
		} catch (e: RuntimeException) {
			Log.w(TAG, "Connecting to the Discord app failed", e)
			null
		}
		if (conn == null) {
			end(DiscordCloseReason.Failed("connect failed"), notify = true)
			return
		}
		connection = conn
		if (finished.get()) {
			// close() came while connect was in flight
			disconnectQuietly(conn)
		}
	}

	/**
	 * Ends the link exactly once: disconnects, unbinds and, if asked, tells the listener.
	 */
	private fun end(reason: DiscordCloseReason?, notify: Boolean) {
		if (!finished.compareAndSet(false, true)) {
			return
		}
		connection?.let(::disconnectQuietly)
		connection = null
		unbind()
		if (notify && reason != null) {
			listener.onClosed(reason)
		}
	}

	private fun disconnectQuietly(conn: IDiscordRpcConnection) {
		try {
			conn.disconnect()
		} catch (_: RemoteException) {
		} catch (_: RuntimeException) {
		}
	}

	@Synchronized
	private fun unbind() {
		if (unbound) {
			return
		}
		unbound = true
		try {
			service?.unlinkToDeath(deathRecipient, 0)
		} catch (_: RuntimeException) {
		}
		service = null
		try {
			context.unbindService(serviceConnection)
		} catch (_: RuntimeException) {
			// not bound
		}
	}
}
