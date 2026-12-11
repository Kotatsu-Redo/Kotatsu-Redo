package org.koitharu.kotatsu.settings.discord

import android.os.Bundle
import android.view.View
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordPresence
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordPresenceState
import org.koitharu.kotatsu.scrobbling.discord.data.isDiscordInstalled
import javax.inject.Inject

@AndroidEntryPoint
class DiscordSettingsFragment : BasePreferenceFragment(R.string.discord) {

	@Inject
	lateinit var presence: DiscordPresence

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
		addPreferencesFromResource(R.xml.pref_discord)
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		presence.state.observe(viewLifecycleOwner) { bindStatus(it) }
	}

	override fun onResume() {
		super.onResume()
		// The Discord app may have been installed while this screen was in the background
		bindStatus(presence.state.value)
	}

	private fun bindStatus(state: DiscordPresenceState) {
		val pref = findPreference<Preference>(KEY_STATUS) ?: return
		val context = pref.context
		pref.summary = when {
			// Asked of the phone each time, and not taken from the last attempt: the app may have been installed since
			!isDiscordInstalled(context) -> context.getString(R.string.discord_status_not_installed)
			state is DiscordPresenceState.Connecting -> context.getString(R.string.discord_status_connecting)
			state is DiscordPresenceState.Shown -> context.getString(R.string.discord_status_shown)
			state is DiscordPresenceState.Refused -> context.getString(R.string.discord_status_refused, state.message)
			else -> context.getString(R.string.discord_status_ready)
		}
	}

	private companion object {

		const val KEY_STATUS = "discord_status"
	}
}
