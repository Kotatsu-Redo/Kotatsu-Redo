package org.koitharu.kotatsu.scrobbling.common.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.data.PendingCandidate
import org.koitharu.kotatsu.scrobbling.common.data.PendingTrackerMatch
import org.koitharu.kotatsu.scrobbling.common.data.TrackingPendingStore
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Automatically links an unlinked manga when the user reads it on any connected tracker.
 *
 * - Confident unique matches are linked and synced (non-downgrading) silently in the background.
 * - Ambiguous or unmatched titles NEVER interrupt reading; they are queued in [TrackingPendingStore]
 *   and presented the next time the user opens that manga's details screen.
 */
@Singleton
class AutoTrackUseCase @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val pendingStore: TrackingPendingStore,
) {

	sealed interface Event {
		data class AutoLinked(
			val mangaId: Long,
			val service: ScrobblerService,
			val matchedTitle: String,
			val syncedChapter: Int,
		) : Event
	}

	private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
	val events: SharedFlow<Event> = _events.asSharedFlow()

	private val inFlight = ConcurrentHashMap.newKeySet<Pair<Int, Long>>()

	/** Fire-and-forget entry point called after reading history is persisted. */
	fun onChapterReadAsync(manga: Manga, chapterId: Long) {
		if (!settings.isAutoTrackEnabled) return
		val enabledScrobblers = scrobblers.filter {
			(it.isConnected || (BuildConfig.DEBUG && settings.isTrackerTestMode && it.isEnabled)) &&
				it.scrobblerService.supportsManga(manga)
		}
		if (enabledScrobblers.isEmpty()) return
		val localChapter = resolveChapterNumber(manga, chapterId)
		processLifecycleScope.launch(Dispatchers.Default) {
			runCatchingCancellable {
				processManga(manga, localChapter, enabledScrobblers)
			}.onFailure {
				it.printStackTraceDebug()
			}
		}
	}

	/**
	 * Fire-and-forget entry point used by Tracker Import: for every newly imported manga,
	 * automatically links & syncs it on all OTHER connected compatible trackers (and brings
	 * any lagging already-linked tracker up to [chaptersRead] without downgrading).
	 */
	fun trackImportedBatchAsync(items: List<Pair<Manga, Int>>) {
		if (items.isEmpty()) return
		val connectedScrobblers = scrobblers.filter { it.isConnected }
		if (connectedScrobblers.isEmpty()) return
		processLifecycleScope.launch(Dispatchers.Default) {
			val sem = Semaphore(3)
			coroutineScope {
				items.map { (manga, chaptersRead) ->
					async {
						sem.withPermit {
							val compatible = connectedScrobblers.filter { it.scrobblerService.supportsManga(manga) }
							for (scrobbler in compatible) {
								val service = scrobbler.scrobblerService
								val key = service.id to manga.id
								if (!inFlight.add(key)) continue
								try {
									val existing = db.getScrobblingDao().find(service.id, manga.id)
									if (existing != null) {
										if (chaptersRead > existing.chapter) {
											runCatchingCancellable {
												scrobbler.linkAndSyncNonDowngrading(
													mangaId = manga.id,
													targetId = existing.targetId,
													localChapter = chaptersRead,
												)
											}.onFailure { it.printStackTraceDebug() }
										}
									} else {
										processForScrobbler(manga, chaptersRead, scrobbler)
									}
								} catch (e: Exception) {
									e.printStackTraceDebug()
								} finally {
									inFlight.remove(key)
								}
							}
						}
					}
				}.awaitAll()
			}
		}
	}

	/** Suspendable core logic, directly unit-testable. */
	internal suspend fun processManga(
		manga: Manga,
		localChapter: Int,
		enabledScrobblers: List<Scrobbler> = scrobblers.filter { it.isEnabled },
	) {
		if (!settings.isAutoTrackEnabled) return
		for (scrobbler in enabledScrobblers) {
			val service = scrobbler.scrobblerService
			val key = service.id to manga.id
			if (!inFlight.add(key)) continue
			try {
				processForScrobbler(manga, localChapter, scrobbler)
			} catch (e: Exception) {
				e.printStackTraceDebug()
			} finally {
				inFlight.remove(key)
			}
		}
	}

	private suspend fun processForScrobbler(
		manga: Manga,
		localChapter: Int,
		scrobbler: Scrobbler,
	) {
		val service = scrobbler.scrobblerService
		if (!service.supportsManga(manga)) return
		if (db.getScrobblingDao().find(service.id, manga.id) != null) return
		if (pendingStore.isDismissed(service, manga.id)) return
		if (pendingStore.hasPending(manga.id, service)) return

		val expectNovel = service.isBookTracker
		val queries = TrackerTitleMatcher.buildSearchQueries(manga.title, manga.altTitles)
		val merged = LinkedHashMap<Long, ScrobblerManga>()
		var finalResult: TrackerTitleMatcher.MatchResult = TrackerTitleMatcher.MatchResult.NoMatch

		for (query in queries) {
			val batch = runCatchingCancellable { scrobbler.findManga(query, 0) }.getOrDefault(emptyList())
			for (cand in batch) merged.putIfAbsent(cand.id, cand)
			finalResult = TrackerTitleMatcher.match(manga.title, manga.altTitles, merged.values.toList(), expectNovel)
			if (finalResult is TrackerTitleMatcher.MatchResult.Exact) break
		}

		when (val result = finalResult) {
			is TrackerTitleMatcher.MatchResult.Exact -> {
				val synced = scrobbler.linkAndSyncNonDowngrading(
					mangaId = manga.id,
					targetId = result.match.id,
					localChapter = localChapter,
				)
				_events.tryEmit(
					Event.AutoLinked(
						mangaId = manga.id,
						service = service,
						matchedTitle = result.match.name,
						syncedChapter = synced,
					),
				)
			}

			is TrackerTitleMatcher.MatchResult.Ambiguous -> {
				pendingStore.enqueue(
					PendingTrackerMatch(
						mangaId = manga.id,
						mangaTitle = manga.title,
						serviceId = service.id,
						localChapter = localChapter,
						candidates = result.candidates.map(PendingCandidate::from),
					),
				)
			}

			TrackerTitleMatcher.MatchResult.NoMatch -> {
				pendingStore.enqueue(
					PendingTrackerMatch(
						mangaId = manga.id,
						mangaTitle = manga.title,
						serviceId = service.id,
						localChapter = localChapter,
						candidates = emptyList(),
					),
				)
			}
		}
	}

	private suspend fun searchCandidates(scrobbler: Scrobbler, manga: Manga): List<ScrobblerManga> {
		val primary = runCatchingCancellable {
			scrobbler.findManga(manga.title, 0)
		}.getOrDefault(emptyList())
		if (primary.isNotEmpty()) return primary
		val fallbackTitle = manga.altTitles.firstOrNull { it.isNotBlank() && it != manga.title } ?: return emptyList()
		return runCatchingCancellable {
			scrobbler.findManga(fallbackTitle, 0)
		}.getOrDefault(emptyList())
	}

	companion object {
		fun resolveChapterNumber(manga: Manga, chapterId: Long): Int {
			val chapters = manga.chapters ?: return 0
			val chapter = chapters.findById(chapterId) ?: return 0
			return if (chapter.number > 0f) {
				chapter.number.toInt()
			} else {
				chapters.filter { it.branch == chapter.branch }.indexOf(chapter) + 1
			}
		}
	}
}
