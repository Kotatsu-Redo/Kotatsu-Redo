package org.koitharu.kotatsu.scrobbling.common.domain

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.HttpStatusException
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.data.TrackingPendingStore
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Loads unlinked library items (Favourites + History) and plans backfill matches across trackers.
 */
@Singleton
class TrackerBackfillPlanner @Inject constructor(
	private val db: MangaDatabase,
	private val pendingStore: TrackingPendingStore,
) {

	data class LibraryBackfillTarget(
		val manga: Manga,
		val localChapter: Int,
		val orderIndex: Int = 0,
	)

	/**
	 * Shared per-tracker cooldown gate so when one worker hits HTTP 429, all workers on that
	 * tracker pause together until the server's Retry-After window clears instead of silently dropping matches.
	 */
	class ServiceRateGate {
		private val cooldownUntilMs = AtomicLong(0L)

		suspend fun awaitCooldown() {
			val wait = cooldownUntilMs.get() - System.currentTimeMillis()
			if (wait > 0L) {
				delay(wait.coerceAtMost(MAX_RETRY_WAIT_MS))
			}
		}

		fun onRateLimited(retryAfterMs: Long) {
			val delayMs = retryAfterMs.coerceIn(MIN_RETRY_WAIT_MS, MAX_RETRY_WAIT_MS)
			val target = System.currentTimeMillis() + delayMs
			cooldownUntilMs.accumulateAndGet(target) { prev, next -> maxOf(prev, next) }
		}
	}

	sealed interface ScanOutcome {
		data class AutoMatched(val match: ScrobblerManga, val score: Float = 1f) : ScanOutcome
		data class NeedsManual(val candidates: List<TrackerTitleMatcher.ScoredCandidate>) : ScanOutcome
	}

	/** Fast DB-only count used to decide whether to show the one-time post-update backfill dialog. */
	suspend fun countUnlinkedLibraryItems(service: ScrobblerService): Int {
		return loadUnlinkedLibraryItems(service, includeDismissed = false).size
	}

	/** Counts distinct library titles that are unlinked on at least one of [services]. */
	suspend fun countUnlinkedLibraryItems(services: List<ScrobblerService>): Int {
		if (services.isEmpty()) return 0
		val byService = loadUnlinkedLibraryItemsByService(services, includeDismissed = false)
		return byService.values.asSequence().flatten().map { it.manga.id }.distinct().count()
	}

	/**
	 * Loads distinct non-deleted manga from History + Favourites that are not yet linked on [service].
	 * History entries come first (most recently read first), followed by unread Favourites.
	 */
	suspend fun loadUnlinkedLibraryItems(
		service: ScrobblerService,
		includeDismissed: Boolean = false,
		limit: Int = Int.MAX_VALUE,
	): List<LibraryBackfillTarget> {
		return loadUnlinkedLibraryItemsByService(
			services = listOf(service),
			includeDismissed = includeDismissed,
			limitPerService = limit,
		)[service].orEmpty()
	}

	/**
	 * Loads History + Favourites from Room once and partitions unlinked targets cleanly across all
	 * connected [services] respecting [ScrobblerService.supportsManga] (books/novels -> Hardcover,
	 * manga/manhwa/webtoons -> manga trackers).
	 */
	suspend fun loadUnlinkedLibraryItemsByService(
		services: List<ScrobblerService>,
		includeDismissed: Boolean = false,
		limitPerService: Int = Int.MAX_VALUE,
	): Map<ScrobblerService, List<LibraryBackfillTarget>> {
		if (services.isEmpty()) return emptyMap()
		val scrobblingDao = db.getScrobblingDao()
		val linkedByService = services.associateWith { svc ->
			scrobblingDao.findLinkedMangaIds(svc.id).toHashSet()
		}
		val dismissedByService = services.associateWith { svc ->
			if (includeDismissed) emptySet() else pendingStore.getDismissedIds(svc)
		}
		val outByService = services.associateWith { ArrayList<LibraryBackfillTarget>() }
		val seenManga = HashSet<Long>()
		val chapterCache = HashMap<Long, Int>()
		var globalOrder = 0

		var historyOffset = 0
		while (outByService.values.any { it.size < limitPerService }) {
			val historyRows = db.getHistoryDao().findAll(offset = historyOffset, limit = HISTORY_PAGE_SIZE)
			if (historyRows.isEmpty()) break
			for (row in historyRows) {
				val mangaId = row.manga.id
				if (!seenManga.add(mangaId)) continue
				val manga = row.manga.toManga(row.tags.toMangaTags(), null)
				val eligibleServices = services.filter { svc ->
					val bucket = outByService.getValue(svc)
					bucket.size < limitPerService &&
						mangaId !in linkedByService.getValue(svc) &&
						mangaId !in dismissedByService.getValue(svc) &&
						svc.supportsManga(manga)
				}
				if (eligibleServices.isEmpty()) continue
				val order = globalOrder++
				val chapterNum = chapterCache.getOrPut(mangaId) {
					estimateLocalChapter(mangaId, row.history.chapterId, row.history.chaptersCount, row.history.percent)
				}
				val target = LibraryBackfillTarget(manga, chapterNum, orderIndex = order)
				for (svc in eligibleServices) {
					outByService.getValue(svc).add(target)
				}
			}
			if (historyRows.size < HISTORY_PAGE_SIZE) break
			historyOffset += historyRows.size
		}

		val favRows = db.getFavouritesDao().findAll()
		for (row in favRows) {
			val mangaId = row.manga.id
			if (!seenManga.add(mangaId)) continue
			val manga = row.manga.toManga(row.tags.toMangaTags(), null)
			val eligibleServices = services.filter { svc ->
				val bucket = outByService.getValue(svc)
				bucket.size < limitPerService &&
					mangaId !in linkedByService.getValue(svc) &&
					mangaId !in dismissedByService.getValue(svc) &&
					svc.supportsManga(manga)
			}
			if (eligibleServices.isEmpty()) continue
			val order = globalOrder++
			val target = LibraryBackfillTarget(manga, localChapter = 0, orderIndex = order)
			for (svc in eligibleServices) {
				outByService.getValue(svc).add(target)
			}
		}

		return outByService
	}

	/**
	 * Fetches the signed-in user's existing remote tracker list once so titles already on the
	 * user's tracker can auto-match in 0ms without firing per-title search requests.
	 */
	suspend fun prefetchRemoteLibraryAsScrobblerManga(scrobbler: Scrobbler): List<ScrobblerManga> {
		if (!scrobbler.isConnected) return emptyList()
		val entries = withTimeoutOrNull(PREFETCH_LIBRARY_TIMEOUT_MS) {
			runCatchingCancellable {
				scrobbler.fetchUserList()
			}.getOrDefault(emptyList())
		}.orEmpty()
		if (entries.isEmpty()) return emptyList()
		val isBook = scrobbler.scrobblerService.isBookTracker
		return entries.map { e ->
			ScrobblerManga(
				id = e.targetId,
				name = e.title,
				altName = e.altTitles.firstOrNull { it.isNotBlank() && !it.equals(e.title, ignoreCase = true) },
				cover = e.coverUrl.orEmpty(),
				url = e.externalUrl,
				isBestMatch = false,
				extraTitles = e.altTitles,
				isNovel = isBook,
			)
		}
	}

	/**
	 * Resolves a verified cross-tracker ID directly into a [ScrobblerManga] for auto-linking
	 * (e.g. MangaBaka's `source.my_anime_list.id` or AniList's `idMal`).
	 */
	suspend fun resolveByDirectId(
		scrobbler: Scrobbler,
		targetId: Long,
		fallbackTitle: String,
		fallbackCover: String?,
		rateGate: ServiceRateGate? = null,
	): ScrobblerManga {
		val info = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
			runCatchingCancellable {
				rateGate?.awaitCooldown()
				scrobbler.getMangaInfo(targetId)
			}.getOrNull()
		}
		return ScrobblerManga(
			id = targetId,
			name = info?.name?.takeIf { it.isNotBlank() } ?: fallbackTitle,
			altName = null,
			cover = info?.cover?.takeIf { it.isNotBlank() } ?: fallbackCover,
			url = info?.url.orEmpty(),
			isBestMatch = true,
			isNovel = scrobbler.scrobblerService.isBookTracker,
		)
	}

	suspend fun scanTarget(
		scrobbler: Scrobbler,
		target: LibraryBackfillTarget,
		remoteLibraryIndex: List<ScrobblerManga> = emptyList(),
		extraAliases: Collection<String> = emptyList(),
		rateGate: ServiceRateGate? = null,
	): ScanOutcome {
		val manga = target.manga
		val expectNovel = scrobbler.scrobblerService.isBookTracker
		val allAltTitles = if (extraAliases.isEmpty()) {
			manga.altTitles
		} else {
			buildSet {
				addAll(manga.altTitles)
				addAll(extraAliases)
			}
		}

		// Fast path (0ms): check if the title is already in the user's remote tracker library
		if (remoteLibraryIndex.isNotEmpty()) {
			val libraryHit = TrackerTitleMatcher.match(
				title = manga.title,
				altTitles = allAltTitles,
				candidates = remoteLibraryIndex,
				expectNovel = expectNovel,
			)
			if (libraryHit is TrackerTitleMatcher.MatchResult.Exact) {
				return ScanOutcome.AutoMatched(libraryHit.match, libraryHit.score)
			}
		}

		val queries = TrackerTitleMatcher.buildSearchQueries(manga.title, allAltTitles)
		if (queries.isEmpty()) return ScanOutcome.NeedsManual(emptyList())

		val merged = LinkedHashMap<Long, ScrobblerManga>()

		// Query #1 first (handles ~80-90% of titles in a single round-trip)
		val firstBatch = safeSearch(scrobbler, queries.first(), rateGate)
		for (cand in firstBatch) {
			merged.putIfAbsent(cand.id, cand)
		}
		val firstResult = TrackerTitleMatcher.match(
			title = manga.title,
			altTitles = allAltTitles,
			candidates = merged.values.toList(),
			expectNovel = expectNovel,
		)
		if (firstResult is TrackerTitleMatcher.MatchResult.Exact) {
			return ScanOutcome.AutoMatched(firstResult.match, firstResult.score)
		}

		// Fallback queries: run sequentially on strict rate-limited APIs, in parallel on generous APIs
		val fallbackQueries = queries.drop(1).take(MAX_FALLBACK_QUERIES)
		if (fallbackQueries.isNotEmpty()) {
			val strictApi = scrobbler.scrobblerService in STRICT_RATE_SERVICES
			if (strictApi) {
				for (q in fallbackQueries) {
					val batch = safeSearch(scrobbler, q, rateGate)
					for (cand in batch) {
						merged.putIfAbsent(cand.id, cand)
					}
					val mid = TrackerTitleMatcher.match(
						title = manga.title,
						altTitles = allAltTitles,
						candidates = merged.values.toList(),
						expectNovel = expectNovel,
					)
					if (mid is TrackerTitleMatcher.MatchResult.Exact) {
						return ScanOutcome.AutoMatched(mid.match, mid.score)
					}
				}
			} else {
				val batches = coroutineScope {
					fallbackQueries.map { q -> async { safeSearch(scrobbler, q, rateGate) } }.awaitAll()
				}
				for (batch in batches) {
					for (cand in batch) {
						merged.putIfAbsent(cand.id, cand)
					}
				}
			}
		}

		val allCandidates = merged.values.toList()
		return when (val result = TrackerTitleMatcher.match(manga.title, allAltTitles, allCandidates, expectNovel)) {
			is TrackerTitleMatcher.MatchResult.Exact -> ScanOutcome.AutoMatched(result.match, result.score)
			is TrackerTitleMatcher.MatchResult.Ambiguous -> ScanOutcome.NeedsManual(
				TrackerTitleMatcher.rankCandidates(manga.title, allAltTitles, allCandidates, expectNovel = expectNovel),
			)
			TrackerTitleMatcher.MatchResult.NoMatch -> ScanOutcome.NeedsManual(emptyList())
		}
	}

	private suspend fun safeSearch(
		scrobbler: Scrobbler,
		query: String,
		rateGate: ServiceRateGate?,
	): List<ScrobblerManga> {
		var attempt = 0
		var backoffMs = MIN_RETRY_WAIT_MS
		while (attempt <= MAX_RATE_RETRIES) {
			rateGate?.awaitCooldown()
			val outcome = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
				runCatchingCancellable {
					scrobbler.findManga(query, 0)
				}
			}
			if (outcome == null) {
				// Timed out — don't hammer a stalled server
				return emptyList()
			}
			val err = outcome.exceptionOrNull()
			if (err == null) {
				return outcome.getOrDefault(emptyList())
			}
			val retryAfterMs = extractRateLimitDelayMs(err, backoffMs)
			if (retryAfterMs != null && attempt < MAX_RATE_RETRIES) {
				rateGate?.onRateLimited(retryAfterMs)
				if (rateGate == null) {
					delay(retryAfterMs.coerceIn(MIN_RETRY_WAIT_MS, MAX_RETRY_WAIT_MS))
				}
				backoffMs = (backoffMs * 2L).coerceAtMost(MAX_RETRY_WAIT_MS)
				attempt++
				continue
			}
			return emptyList()
		}
		return emptyList()
	}

	private fun extractRateLimitDelayMs(err: Throwable, defaultBackoffMs: Long): Long? {
		return when (err) {
			is TooManyRequestExceptions -> {
				val raw = err.getRetryDelay()
				if (raw > 0L) raw.coerceIn(MIN_RETRY_WAIT_MS, MAX_RETRY_WAIT_MS) else defaultBackoffMs
			}
			is HttpStatusException -> {
				if (err.statusCode == 429 || err.statusCode == 503) defaultBackoffMs else null
			}
			else -> {
				val msg = err.message.orEmpty().lowercase()
				if ("429" in msg || "too many requests" in msg || "too_many_requests" in msg || "rate limit" in msg || "503" in msg) {
					defaultBackoffMs
				} else {
					null
				}
			}
		}
	}

	private suspend fun estimateLocalChapter(
		mangaId: Long,
		chapterId: Long,
		chaptersCount: Int,
		percent: Float,
	): Int {
		val cachedChapters = runCatching {
			db.getChaptersDao().findAll(mangaId)
		}.getOrDefault(emptyList())
		val found = cachedChapters.firstOrNull { it.chapterId == chapterId }
		if (found != null) {
			if (found.number > 0f) return found.number.toInt()
			val sameBranch = cachedChapters.filter { it.branch == found.branch }
			val idx = sameBranch.indexOfFirst { it.chapterId == chapterId }
			if (idx >= 0) return idx + 1
		}
		return if (chaptersCount > 0 && percent > 0f) {
			(chaptersCount * percent).roundToInt().coerceIn(1, chaptersCount)
		} else {
			0
		}
	}

	companion object {
		private const val HISTORY_PAGE_SIZE = 500
		private const val SEARCH_TIMEOUT_MS = 6_000L
		private const val PREFETCH_LIBRARY_TIMEOUT_MS = 5_000L
		private const val MAX_FALLBACK_QUERIES = 3
		private const val MAX_RATE_RETRIES = 2
		private const val MIN_RETRY_WAIT_MS = 1_800L
		private const val MAX_RETRY_WAIT_MS = 10_000L
		private val STRICT_RATE_SERVICES = setOf(
			ScrobblerService.MANGABAKA,
			ScrobblerService.ANILIST,
			ScrobblerService.MAL,
			ScrobblerService.SHIKIMORI,
		)
	}
}
