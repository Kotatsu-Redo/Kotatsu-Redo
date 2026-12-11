package org.koitharu.kotatsu.scrobbling.discord.ui

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.LocalizedAppContext
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.DefaultActivityLifecycleCallbacks
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordPresence
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCard
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCards
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shows the browsing card on Discord while the app is open, and takes it down when the app is left. Runs on the main
 * thread, like the callbacks it listens to.
 */
@Singleton
class DiscordAppStatus @Inject constructor(
	@LocalizedAppContext private val context: Context,
	private val settings: AppSettings,
	private val presence: DiscordPresence,
) : DefaultActivityLifecycleCallbacks {

	private var started = 0
	private var changingConfiguration = false
	private var openedAt = 0L
	private var card: DiscordCard? = null

	// Preferences hold their listeners weakly, so this one has to be kept here
	private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
		if (key == null || key == AppSettings.KEY_DISCORD_RPC) {
			refresh()
		}
	}

	init {
		settings.subscribe(prefsListener)
	}

	override fun onActivityStarted(activity: Activity) {
		// A rotation stops the activity and starts it again, which is not the app being opened anew
		if (++started == 1 && !changingConfiguration) {
			openedAt = System.currentTimeMillis()
			card = null
		}
		changingConfiguration = false
		refresh()
	}

	override fun onActivityStopped(activity: Activity) {
		changingConfiguration = activity.isChangingConfigurations
		if (--started < 0) {
			started = 0
		}
		refresh()
	}

	private fun refresh() {
		val inForeground = started > 0 || changingConfiguration
		presence.setAppCard(if (inForeground && settings.isDiscordRpcEnabled) browsingCard() else null)
	}

	// Built once per time the app is open, so that equal cards compare equal and the status is not sent again
	private fun browsingCard(): DiscordCard {
		card?.let { return it }
		val appName = context.getString(R.string.app_name)
		return DiscordCards.browsing(
			appName = appName,
			appIconUrl = context.getString(R.string.app_icon_url),
			downloadUrl = context.getString(R.string.url_download),
			downloadLabel = context.getString(R.string.discord_download_s, appName),
			text = context.getString(R.string.discord_browsing),
			startedAt = openedAt,
		).also { card = it }
	}
}
