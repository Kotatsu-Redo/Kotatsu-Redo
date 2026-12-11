package org.koitharu.kotatsu.scrobbling.common.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight SharedPreferences-backed store for:
 * 1. Pending ambiguous tracker matches queued silently while reading, to be shown next time the
 *    user opens that manga's Details screen.
 * 2. Per-(service, mangaId) dismissals ("Don't ask again for this series").
 *
 * Kept out of MangaDatabase intentionally so zero DB migration is required.
 */
@Singleton
class TrackingPendingStore @Inject constructor(
	@ApplicationContext context: Context,
) {

	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
	private val json = Json {
		ignoreUnknownKeys = true
		encodeDefaults = true
	}
	private val lock = Any()
	private val _enqueued = MutableSharedFlow<PendingTrackerMatch>(extraBufferCapacity = 8)
	val enqueued: SharedFlow<PendingTrackerMatch> = _enqueued.asSharedFlow()

	fun isDismissed(service: ScrobblerService, mangaId: Long): Boolean {
		val set = prefs.getStringSet(dismissedKey(service.id), null) ?: return false
		return mangaId.toString() in set
	}

	fun getDismissedIds(service: ScrobblerService): Set<Long> {
		val set = prefs.getStringSet(dismissedKey(service.id), null) ?: return emptySet()
		return set.mapNotNullTo(HashSet(set.size)) { it.toLongOrNull() }
	}

	fun dismiss(service: ScrobblerService, mangaId: Long) = synchronized(lock) {
		val key = dismissedKey(service.id)
		val current = prefs.getStringSet(key, null).orEmpty().toMutableSet()
		current.add(mangaId.toString())
		prefs.edit { putStringSet(key, current) }
		removePendingLocked(mangaId, service.id)
	}

	fun clearDismissals(service: ScrobblerService) = synchronized(lock) {
		prefs.edit { remove(dismissedKey(service.id)) }
	}

	fun enqueue(match: PendingTrackerMatch) {
		synchronized(lock) {
			val list = readPendingLocked().toMutableList()
			list.removeAll { it.mangaId == match.mangaId && it.serviceId == match.serviceId }
			list.add(match)
			// Bound total stored entries so SharedPreferences stays tiny
			while (list.size > MAX_PENDING_ITEMS) {
				list.removeAt(0)
			}
			writePendingLocked(list)
		}
		_enqueued.tryEmit(match)
	}

	fun hasPending(mangaId: Long, service: ScrobblerService): Boolean = synchronized(lock) {
		readPendingLocked().any { it.mangaId == mangaId && it.serviceId == service.id }
	}

	fun peekForManga(mangaId: Long): List<PendingTrackerMatch> = synchronized(lock) {
		readPendingLocked().filter { it.mangaId == mangaId }
	}

	fun consume(mangaId: Long, service: ScrobblerService) = synchronized(lock) {
		removePendingLocked(mangaId, service.id)
	}

	fun clearForService(service: ScrobblerService) = synchronized(lock) {
		val remaining = readPendingLocked().filterNot { it.serviceId == service.id }
		writePendingLocked(remaining)
		prefs.edit { remove(dismissedKey(service.id)) }
	}

	fun clearAll() = synchronized(lock) {
		prefs.edit { clear() }
	}

	private fun removePendingLocked(mangaId: Long, serviceId: Int) {
		val current = readPendingLocked()
		val next = current.filterNot { it.mangaId == mangaId && it.serviceId == serviceId }
		if (next.size != current.size) {
			writePendingLocked(next)
		}
	}

	private fun readPendingLocked(): List<PendingTrackerMatch> {
		val raw = prefs.getString(KEY_PENDING, null) ?: return emptyList()
		return runCatching {
			json.decodeFromString<List<PendingTrackerMatch>>(raw)
		}.getOrDefault(emptyList())
	}

	private fun writePendingLocked(items: List<PendingTrackerMatch>) {
		val encoded = json.encodeToString(items)
		prefs.edit { putString(KEY_PENDING, encoded) }
	}

	private fun dismissedKey(serviceId: Int): String = "${KEY_DISMISSED_PREFIX}$serviceId"

	companion object {
		private const val PREFS_NAME = "tracking_pending_v1"
		private const val KEY_PENDING = "pending_matches"
		private const val KEY_DISMISSED_PREFIX = "dismissed_"
		private const val MAX_PENDING_ITEMS = 60
	}
}

@Serializable
data class PendingTrackerMatch(
	val mangaId: Long,
	val mangaTitle: String,
	val serviceId: Int,
	val localChapter: Int,
	val candidates: List<PendingCandidate>,
) {
	val service: ScrobblerService?
		get() = ScrobblerService.entries.firstOrNull { it.id == serviceId }

	fun toScrobblerMangaList(): List<ScrobblerManga> = candidates.map { it.toScrobblerManga() }
}

@Serializable
data class PendingCandidate(
	val id: Long,
	val name: String,
	val altName: String? = null,
	val cover: String? = null,
	val url: String = "",
	val isBestMatch: Boolean = false,
) {
	fun toScrobblerManga(): ScrobblerManga = ScrobblerManga(
		id = id,
		name = name,
		altName = altName,
		cover = cover,
		url = url,
		isBestMatch = isBestMatch,
	)

	companion object {
		fun from(manga: ScrobblerManga) = PendingCandidate(
			id = manga.id,
			name = manga.name,
			altName = manga.altName,
			cover = manga.cover,
			url = manga.url,
			isBestMatch = manga.isBestMatch,
		)
	}
}
