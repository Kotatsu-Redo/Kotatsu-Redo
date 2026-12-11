package org.koitharu.kotatsu.scrobbling.discord.data

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCard
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordFrames
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "KotatsuDiscord"
private const val READY_TIMEOUT_MS = 5_000L
private const val UPDATE_INTERVAL_MS = 15_000L
private const val CONNECT_INTERVAL_MS = 30_000L

// Leaving the app from the reader stops the reader a moment before the app itself is seen to leave. Without this wait
// Discord would be sent the browsing card and, in the same instant, the clear.
private const val APP_CARD_SETTLE_MS = 2_000L
private const val FIRST_CLOSE_CODE_REFUSED = 4000

sealed interface DiscordPresenceState {

	data object Idle : DiscordPresenceState

	data object DiscordNotInstalled : DiscordPresenceState

	data object Connecting : DiscordPresenceState

	data object Shown : DiscordPresenceState

	data class Refused(val message: String) : DiscordPresenceState

	data object Disconnected : DiscordPresenceState
}

/**
 * Keeps the reading status on the Discord profile through the Discord app installed on the same phone.
 * Everything runs on one thread at a time, so the fields below need no locks.
 */
@Singleton
class DiscordPresence internal constructor(
	private val appId: Long?,
	private val linkFactory: DiscordLinkFactory,
	private val now: () -> Long,
	dispatcher: CoroutineDispatcher,
	private val log: (String) -> Unit,
) {

	@Inject
	constructor(@ApplicationContext context: Context) : this(
		appId = context.getString(R.string.discord_app_id).toLongOrNull(),
		linkFactory = DiscordLinkFactory { appId, listener, scope ->
			DiscordAppConnection(context, appId, listener, scope)
		},
		now = SystemClock::elapsedRealtime,
		dispatcher = Dispatchers.Default,
		log = { Log.d(TAG, it) },
	)

	private val scope = CoroutineScope(SupervisorJob() + dispatcher.limitedParallelism(1))
	private val mutableState = MutableStateFlow<DiscordPresenceState>(DiscordPresenceState.Idle)

	val state: StateFlow<DiscordPresenceState> = mutableState.asStateFlow()

	/** The card of what is being read, set by the reader. */
	private var reading: DiscordCard? = null

	/** The card for when the app is open and nothing is being read. */
	private var appCard: DiscordCard? = null

	/** Since when the app card, and no reading card, has been the wanted one without interruption. */
	private var appCardSince: Long? = null
	private var link: DiscordLink? = null
	private var linkId = 0
	private var linkReady = false

	/** The Discord app answered on this link, which a link only assumed ready after waiting has not. */
	private var linkAnswered = false
	private var lastSentCard: DiscordCard? = null
	private var lastCardSentAt: Long? = null
	private var lastOpenAt: Long? = null
	private var readyTimeoutJob: Job? = null
	private var sendJob: Job? = null
	private var reopenJob: Job? = null

	private fun wantedCard(): DiscordCard? = reading ?: appCard

	/** Sets the card of what is being read. */
	fun show(card: DiscordCard) {
		if (appId == null || appId <= 0L) {
			return
		}
		scope.launch {
			reading = card
			update(appId)
		}
	}

	/**
	 * Forgets the card of what is being read. If there is an app card it becomes the wanted one, and nothing is
	 * cleared.
	 */
	fun clear() {
		if (appId == null || appId <= 0L) {
			return
		}
		scope.launch {
			reading = null
			update(appId)
		}
	}

	/**
	 * Sets the card for when the app is open and nothing is being read, or null if the app is not in the foreground
	 * or the feature is off.
	 */
	fun setAppCard(card: DiscordCard?) {
		if (appId == null || appId <= 0L) {
			return
		}
		scope.launch {
			appCard = card
			update(appId)
		}
	}

	private fun update(appId: Long) {
		appCardSince = if (reading == null && appCard != null) appCardSince ?: now() else null
		if (wantedCard() == null) {
			stop()
			return
		}
		// What is waited for depends on which card is wanted now, so the wait starts over
		sendJob?.cancel()
		sendJob = null
		if (link == null) {
			open(appId)
		} else {
			scheduleSend()
		}
	}

	private fun stop() {
		lastSentCard = null
		sendJob?.cancel()
		sendJob = null
		readyTimeoutJob?.cancel()
		readyTimeoutJob = null
		reopenJob?.cancel()
		reopenJob = null
		val current = link ?: return
		link = null
		linkReady = false
		if (linkAnswered) {
			// A link that worked and was closed from here is no failure to wait after: leaving the reader for
			// a moment and coming back shows the status again at once
			lastOpenAt = null
		}
		linkAnswered = false
		current.send(DiscordFrames.clearActivity(UUID.randomUUID().toString()))
		current.close()
		log("Status cleared")
		// What Discord refused stays to be read in the settings
		if (mutableState.value !is DiscordPresenceState.Refused) {
			mutableState.value = DiscordPresenceState.Idle
		}
	}

	private fun open(appId: Long) {
		val time = now()
		val last = lastOpenAt
		if (last != null && time - last < CONNECT_INTERVAL_MS) {
			// Too soon after the last attempt. Tried once when the wait is over, if a card is still wanted then:
			// somebody reading one long page turns none, and would otherwise never be asked for again
			if (reopenJob?.isActive != true) {
				reopenJob = scope.launch {
					delay(last + CONNECT_INTERVAL_MS - time)
					reopenJob = null
					if (wantedCard() != null && link == null) {
						open(appId)
					}
				}
			}
			return
		}
		reopenJob?.cancel()
		reopenJob = null
		lastOpenAt = time
		val id = ++linkId
		linkReady = false
		linkAnswered = false
		lastSentCard = null
		mutableState.value = DiscordPresenceState.Connecting
		val newLink = linkFactory.create(appId, Listener(id), scope)
		link = newLink
		log("Connection opened")
		readyTimeoutJob = scope.launch {
			delay(READY_TIMEOUT_MS)
			if (id == linkId && !linkReady) {
				log("No ready frame in time, sending anyway")
				onReady(id, answered = false)
			}
		}
		newLink.open()
	}

	private fun onReady(id: Int, answered: Boolean) {
		if (id != linkId || link == null) {
			return
		}
		readyTimeoutJob?.cancel()
		readyTimeoutJob = null
		if (!linkReady) {
			log("Ready")
		}
		linkReady = true
		if (answered) {
			linkAnswered = true
		}
		scheduleSend()
	}

	private fun scheduleSend() {
		if (!linkReady || sendJob?.isActive == true) {
			return
		}
		val id = linkId
		sendJob = scope.launch {
			while (true) {
				var wait = 0L
				lastCardSentAt?.let { wait = it + UPDATE_INTERVAL_MS - now() }
				val since = appCardSince
				if (since != null) {
					// The longer of the two waits counts, they are not added
					wait = maxOf(wait, since + APP_CARD_SETTLE_MS - now())
				}
				if (wait <= 0) {
					break
				}
				delay(wait)
			}
			// The newest card is taken only now, after the wait
			val card = wantedCard()
			val current = link
			if (id != linkId || card == null || current == null || card == lastSentCard) {
				return@launch
			}
			val frame = DiscordFrames.setActivity(UUID.randomUUID().toString(), card)
			if (current.send(frame)) {
				lastSentCard = card
				lastCardSentAt = now()
				log("Card sent")
				mutableState.value = DiscordPresenceState.Shown
			}
		}
	}

	private fun onError(id: Int, code: Int, message: String) {
		if (id != linkId) {
			return
		}
		log("Error $code: $message")
		mutableState.value = DiscordPresenceState.Refused(message.ifEmpty { "code $code" })
	}

	private fun onClosed(id: Int, reason: DiscordCloseReason) {
		if (id != linkId || link == null) {
			return
		}
		link = null
		linkReady = false
		linkAnswered = false
		lastSentCard = null
		readyTimeoutJob?.cancel()
		readyTimeoutJob = null
		sendJob?.cancel()
		sendJob = null
		when (reason) {
			DiscordCloseReason.NotInstalled -> {
				log("Closed: Discord is not installed")
				mutableState.value = DiscordPresenceState.DiscordNotInstalled
			}

			is DiscordCloseReason.Remote -> {
				log("Closed with code ${reason.code}")
				mutableState.value = if (reason.code >= FIRST_CLOSE_CODE_REFUSED) {
					DiscordPresenceState.Refused(reason.message.ifEmpty { "code ${reason.code}" })
				} else {
					DiscordPresenceState.Disconnected
				}
			}

			is DiscordCloseReason.Failed -> {
				log("Closed: ${reason.message}")
				mutableState.value = DiscordPresenceState.Disconnected
			}
		}
	}

	private inner class Listener(private val id: Int) : DiscordLinkListener {

		override fun onReady() {
			scope.launch { onReady(id, answered = true) }
		}

		override fun onError(code: Int, message: String) {
			scope.launch { onError(id, code, message) }
		}

		override fun onClosed(reason: DiscordCloseReason) {
			scope.launch { onClosed(id, reason) }
		}
	}
}
