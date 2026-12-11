package org.koitharu.kotatsu.suggestions.data

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import java.io.File
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A record of what was suggested, shown and opened, so that a change to the ranking can be measured
 * instead of guessed at.
 *
 * It stays on this device: written to the app's own files and never sent anywhere. The backup rules
 * only take the settings, so it does not travel to another phone either. A failure to write is not worth
 * disturbing anything for, so none of these throw.
 */
@Singleton
class SuggestionLog @Inject constructor(
	@ApplicationContext private val context: Context,
) {

	private val mutex = Mutex()
	private val file by lazy { File(context.filesDir, "suggestions/log.jsonl") }
	private val shownToday = ShownTracker(ZoneId.systemDefault())
	private var isShownLoaded = false

	suspend fun logList(run: String, path: String, items: List<ListItem>) {
		if (items.isEmpty()) return
		append(ListEvent(System.currentTimeMillis(), run, path, items))
	}

	/** At most once a day for each title on each surface: the row is rebuilt whenever anything on the screen changes. */
	suspend fun logShown(surface: String, items: List<ShownItem>) {
		if (items.isEmpty()) return
		append(null) {
			loadShownLocked()
			val at = System.currentTimeMillis()
			val fresh = shownToday.claim(surface, items, at)
			if (fresh.isEmpty()) null else ShownEvent(at, surface, fresh)
		}
	}

	suspend fun logOpen(surface: String, id: Long, title: String) {
		append(OpenEvent(System.currentTimeMillis(), surface, id, title))
	}

	/** Logs the open that [markOpenedFrom] put on [intent], if there is one. */
	suspend fun logOpenedFrom(intent: Intent) {
		val surface = intent.getStringExtra(EXTRA_OPENED_FROM) ?: return
		val id = intent.getLongExtra(EXTRA_OPENED_ID, 0L)
		if (id != 0L) {
			logOpen(surface, id, intent.getStringExtra(EXTRA_OPENED_TITLE).orEmpty())
		}
	}

	/** Every event still in the file, oldest first. */
	suspend fun readAll(): List<SuggestionLogEvent> = guarded(emptyList()) {
		mutex.withLock { readLines().mapNotNull(SuggestionLogFormat::decode) }
	}

	private suspend fun append(event: SuggestionLogEvent?, produce: (() -> SuggestionLogEvent?)? = null) {
		guarded(Unit) {
			mutex.withLock {
				val toWrite = event ?: produce?.invoke() ?: return@withLock
				val target = file
				target.parentFile?.mkdirs()
				target.appendText(SuggestionLogFormat.encode(toWrite) + "\n")
				if (target.length() > SuggestionLogFormat.MAX_BYTES) {
					rewriteTrimmed()
				}
			}
		}
	}

	/** Only what the file already says about today, read once: a restart would otherwise log the same row again. */
	private fun loadShownLocked() {
		if (isShownLoaded) return
		isShownLoaded = true
		readLines().forEach { line ->
			(SuggestionLogFormat.decode(line) as? ShownEvent)?.let(shownToday::remember)
		}
	}

	private fun rewriteTrimmed() {
		val kept = SuggestionLogFormat.trim(readLines(), System.currentTimeMillis())
		// Written beside it and moved over, so that dying half way leaves the old file and not half of the new
		val temp = File(file.parentFile, "log.jsonl.tmp")
		temp.writeText(kept.joinToString(separator = "") { it + "\n" })
		if (!temp.renameTo(file)) {
			file.writeText(temp.readText())
			temp.delete()
		}
	}

	private fun readLines(): List<String> = if (file.exists()) file.readLines() else emptyList()

	companion object {

		private const val EXTRA_OPENED_FROM = "suggestion_opened_from"
		private const val EXTRA_OPENED_ID = "suggestion_opened_id"
		private const val EXTRA_OPENED_TITLE = "suggestion_opened_title"

		/** For a screen opened by tapping a suggestion somewhere that cannot log it itself, such as a notification. */
		fun markOpenedFrom(intent: Intent, surface: String, id: Long, title: String): Intent = intent
			.putExtra(EXTRA_OPENED_FROM, surface)
			.putExtra(EXTRA_OPENED_ID, id)
			.putExtra(EXTRA_OPENED_TITLE, title)
	}

	/** All file work is off the main thread, and finishes even if whoever asked has gone away. */
	private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = withContext(Dispatchers.IO + NonCancellable) {
		try {
			block()
		} catch (e: Exception) {
			e.printStackTraceDebug()
			fallback
		}
	}
}
