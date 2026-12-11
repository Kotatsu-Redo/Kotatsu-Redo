package org.koitharu.kotatsu.scrobbling.discord.data

import kotlinx.coroutines.CoroutineScope

/**
 * A connection to the Discord app, kept behind an interface so that tests can replace it.
 */
interface DiscordLink {

	fun open()

	/**
	 * @return false if the frame could not be handed to the Discord app
	 */
	fun send(frame: String): Boolean

	fun close()
}

sealed interface DiscordCloseReason {

	data object NotInstalled : DiscordCloseReason

	/** The Discord app ended the session. Codes follow Discord RPC, for example 4000 is an invalid client id. */
	data class Remote(val code: Int, val message: String) : DiscordCloseReason

	data class Failed(val message: String) : DiscordCloseReason
}

/**
 * Called from any thread. After [onClosed] nothing more is reported.
 */
interface DiscordLinkListener {

	fun onReady()

	fun onError(code: Int, message: String)

	fun onClosed(reason: DiscordCloseReason)
}

fun interface DiscordLinkFactory {

	/**
	 * @param scope the context in which the link has to do its work with binder calls
	 */
	fun create(appId: Long, listener: DiscordLinkListener, scope: CoroutineScope): DiscordLink
}
