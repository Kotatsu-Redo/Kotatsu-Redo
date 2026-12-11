package org.koitharu.kotatsu.backups.ui.restore

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.annotation.CheckResult
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.data.BackupRepository
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestoreProgress
import org.koitharu.kotatsu.backups.ui.BaseBackupRestoreService
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.getSerializableExtraCompat
import org.koitharu.kotatsu.core.util.ext.powerManager
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.withPartialWakeLock
import java.io.FileNotFoundException
import org.koitharu.kotatsu.core.exceptions.BadBackupFormatException
import java.io.EOFException
import java.text.NumberFormat
import java.util.zip.ZipInputStream
import javax.inject.Inject
import androidx.appcompat.R as appcompatR

@AndroidEntryPoint
@SuppressLint("InlinedApi")
class RestoreService : BaseBackupRestoreService() {

	override val notificationTag = TAG
	override val isRestoreService = true

	@Inject
	lateinit var repository: BackupRepository

	override suspend fun IntentJobContext.processIntent(intent: Intent) {
		val notification = buildNotification(RestoreProgress.INDETERMINATE)
		setForeground(
			FOREGROUND_NOTIFICATION_ID,
			notification,
			ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
		)
		val source = intent.getStringExtra(AppRouter.KEY_DATA)?.toUriOrNull() ?: throw FileNotFoundException()
		val sections =
			requireNotNull(intent.getSerializableExtraCompat<Array<BackupSection>>(AppRouter.KEY_ENTRIES)?.toSet())
		powerManager.withPartialWakeLock(TAG) {
			val progress = MutableStateFlow(RestoreProgress.INDETERMINATE)
			val progressUpdateJob = if (checkNotificationPermission(CHANNEL_ID)) {
				launch {
					progress.collect {
						if (!it.isIndeterminate) {
							notificationManager.notify(FOREGROUND_NOTIFICATION_ID, buildNotification(it))
							delay(NOTIFICATION_UPDATE_INTERVAL_MS)
						}
					}
				}
			} else {
				null
			}
			val result = try {
				ZipInputStream(contentResolver.openInputStream(source)).use { input ->
					repository.restoreBackup(input, sections, progress)
				}
			} catch (e: EOFException) {
				throw BadBackupFormatException(e)
			}
			progressUpdateJob?.cancelAndJoin()
			showResultNotification(source, result)
		}
	}

	private fun IntentJobContext.buildNotification(progress: RestoreProgress): Notification {
		val total = progress.totalSections.coerceAtLeast(0)
		val current = progress.completedSections.coerceIn(0, total)
		val contentText = if (progress.isIndeterminate) {
			getString(R.string.processing_)
		} else {
			val fraction = getString(R.string.fraction_pattern, current, total)
			val sectionTitle = progress.currentSection
				?.let(BackupSectionModel::titleResId)
				?.takeIf { it != 0 }
				?.let(::getString)
			formatProgressText(fraction, sectionTitle, progress.sectionItemsProcessed)
		}
		return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setContentTitle(getString(R.string.restoring_backup))
			.setPriority(NotificationCompat.PRIORITY_HIGH)
			.setDefaults(0)
			.setSilent(true)
			.setOngoing(true)
			.setProgress(total, current, progress.isIndeterminate)
			.setContentText(contentText)
			.setSmallIcon(android.R.drawable.stat_sys_upload)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.addAction(
				appcompatR.drawable.abc_ic_clear_material,
				applicationContext.getString(android.R.string.cancel),
				getCancelIntent(),
			).build()
	}

	companion object {

		private const val TAG = "RESTORE"
		private const val FOREGROUND_NOTIFICATION_ID = 39
		private const val NOTIFICATION_UPDATE_INTERVAL_MS = 250L

		internal fun formatProgressText(
			fraction: String,
			sectionTitle: String?,
			itemsProcessed: Int,
			numberFormat: NumberFormat = NumberFormat.getIntegerInstance(),
		): String = when {
			sectionTitle == null -> fraction
			itemsProcessed > 0 -> "$fraction · $sectionTitle (${numberFormat.format(itemsProcessed)})"
			else -> "$fraction · $sectionTitle"
		}

		@CheckResult
		fun start(context: Context, uri: Uri, sections: Set<BackupSection>): Boolean = try {
			val intent = Intent(context, RestoreService::class.java)
			intent.putExtra(AppRouter.KEY_DATA, uri.toString())
			intent.putExtra(AppRouter.KEY_ENTRIES, sections.toTypedArray())
			ContextCompat.startForegroundService(context, intent)
			true
		} catch (e: Exception) {
			e.printStackTraceDebug()
			false
		}
	}
}
