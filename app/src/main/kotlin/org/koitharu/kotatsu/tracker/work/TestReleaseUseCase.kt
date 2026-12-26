package org.koitharu.kotatsu.tracker.work

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.LocalizedAppContext
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
import org.koitharu.kotatsu.tracker.domain.ReleaseSimulator.Scenario
import javax.inject.Inject

/** Checks a manga with a fake release and shows the notification. The feed and counters are not changed. */
class TestReleaseUseCase @Inject constructor(
	@LocalizedAppContext private val context: Context,
	private val checkNewChaptersUseCase: CheckNewChaptersUseCase,
	private val notificationHelper: TrackerNotificationHelper,
	private val settings: AppSettings,
) {

	suspend operator fun invoke(manga: Manga, scenario: Scenario): Result {
		val updates = checkNewChaptersUseCase.simulate(manga, scenario) { chapter ->
			listOfNotNull(context.getString(R.string.tracker_test_chapter), chapter.numberString()).joinToString(" ")
		}
		if (!updates.isValid || updates.newChapters.isEmpty()) {
			return when {
				scenario == Scenario.KNOWN_CHAPTER -> Result.KNOWN_CHAPTER
				scenario == Scenario.OTHER_TRANSLATION && !settings.isTrackerAllTranslations -> Result.OTHER_TRANSLATIONS_OFF
				scenario == Scenario.OTHER_TRANSLATION && updates.lastNumber <= 0f -> Result.NO_NUMBERS
				else -> Result.NOT_FOUND
			}
		}
		if (notificationHelper.isMuted(updates.manga)) {
			return Result.MUTED
		}
		notificationHelper.updateChannels()
		if (!context.checkNotificationPermission(TrackerNotificationHelper.CHANNEL_ID)) {
			return Result.BLOCKED
		}
		val info = notificationHelper.createNotification(updates) ?: return Result.BLOCKED
		// Own tag, so it does not replace a real notification
		NotificationManagerCompat.from(context).notify(NOTIFICATION_TAG, info.id, info.notification)
		return Result.NOTIFIED
	}

	enum class Result {

		NOTIFIED,

		/** Notifications are turned off in the system settings */
		BLOCKED,

		/** NSFW notifications are turned off */
		MUTED,
		KNOWN_CHAPTER,
		OTHER_TRANSLATIONS_OFF,

		/** Chapters have no usable numbers */
		NO_NUMBERS,
		NOT_FOUND,
	}

	private companion object {

		const val NOTIFICATION_TAG = "tracker_test"
	}
}
