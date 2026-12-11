package org.koitharu.kotatsu.scrobbling.common.ui.backfill

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.data.TrackingPendingStore
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerBackfillPlanner
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerTitleMatcher
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@HiltViewModel
class TrackerBackfillViewModel @Inject constructor(
	@Suppress("UNUSED_PARAMETER") savedStateHandle: SavedStateHandle,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val planner: TrackerBackfillPlanner,
	private val pendingStore: TrackingPendingStore,
) : ViewModel() {

	enum class Phase {
		NO_TRACKER,
		SCANNING,
		STEP_AUTO,
		APPLYING_AUTO,
		STEP_MANUAL,
		DONE,
	}

	enum class RowStatus {
		AUTO_MATCHED,
		LINKED,
		SKIPPED,
		ERROR,
	}

	enum class ManualItemStatus {
		PENDING,
		LINKED,
		SKIPPED,
	}

	@Immutable
	data class ServiceScanProgress(
		val service: ScrobblerService,
		val completed: Int = 0,
		val total: Int = 0,
		val isDone: Boolean = false,
	)

	@Immutable
	data class AutoMatchRowUi(
		val service: ScrobblerService,
		val manga: Manga,
		val localChapter: Int,
		val matched: ScrobblerManga,
		val matchScore: Float = 1f,
		val orderIndex: Int = 0,
		val isSelected: Boolean = true,
		val status: RowStatus = RowStatus.AUTO_MATCHED,
		val syncedChapter: Int? = null,
		val errorMessage: String? = null,
	)

	@Immutable
	data class ManualItemUi(
		val service: ScrobblerService,
		val manga: Manga,
		val localChapter: Int,
		val orderIndex: Int = 0,
		val candidates: List<TrackerTitleMatcher.ScoredCandidate> = emptyList(),
		val status: ManualItemStatus = ManualItemStatus.PENDING,
		val linkedMatch: ScrobblerManga? = null,
		val syncedChapter: Int? = null,
	)

	@Immutable
	data class UiState(
		val connectedServices: List<ScrobblerService> = emptyList(),
		val serviceProgress: Map<ScrobblerService, ServiceScanProgress> = emptyMap(),
		val phase: Phase = Phase.SCANNING,
		val scanCompleted: Int = 0,
		val scanTotal: Int = 0,
		val applyCompleted: Int = 0,
		val applyTotal: Int = 0,
		val autoRows: List<AutoMatchRowUi> = emptyList(),
		val manualQueue: List<ManualItemUi> = emptyList(),
		val manualIndex: Int = 0,
		val isLinkingManual: Boolean = false,
		val linkingCandidateId: Long? = null,
		val manualError: String? = null,
		val autoLinkedCount: Int = 0,
		val manualLinkedCount: Int = 0,
		val manualSkippedCount: Int = 0,
	) {
		val linkedCount: Int
			get() = autoLinkedCount + manualLinkedCount

		val selectedAutoCount: Int
			get() = autoRows.count { it.isSelected && it.status != RowStatus.LINKED }

		val allAutoSelected: Boolean
			get() {
				val selectable = autoRows.filter { it.status != RowStatus.LINKED }
				return selectable.isNotEmpty() && selectable.all { it.isSelected }
			}

		val remainingManualCount: Int
			get() = manualQueue.count { it.status == ManualItemStatus.PENDING }

		val currentManualItem: ManualItemUi?
			get() = manualQueue.getOrNull(manualIndex)
	}

	private val _uiState = MutableStateFlow(UiState())
	val uiState: StateFlow<UiState> = _uiState.asStateFlow()

	private var scanJob: Job? = null
	private var applyJob: Job? = null

	init {
		val connected = scrobblers
			.filter { it.isConnected }
			.map { it.scrobblerService }
			.sortedBy { it.ordinal }
		if (connected.isEmpty()) {
			_uiState.value = UiState(connectedServices = emptyList(), phase = Phase.NO_TRACKER)
		} else {
			_uiState.value = UiState(connectedServices = connected, phase = Phase.SCANNING)
			startUnifiedScan(connected)
		}
	}

	fun rescan() {
		val connected = scrobblers
			.filter { it.isConnected }
			.map { it.scrobblerService }
			.sortedBy { it.ordinal }
		applyJob?.cancel()
		if (connected.isEmpty()) {
			_uiState.value = UiState(connectedServices = emptyList(), phase = Phase.NO_TRACKER)
			return
		}
		_uiState.update { it.copy(connectedServices = connected) }
		startUnifiedScan(connected)
	}

	/** Allows the user to stop a long scan early and proceed with the items scanned so far. */
	fun stopScanAndProceed() {
		if (_uiState.value.phase != Phase.SCANNING) return
		scanJob?.cancel()
		enterPostScanPhase()
	}

	fun toggleAutoRowSelected(service: ScrobblerService, mangaId: Long) {
		_uiState.update { state ->
			state.copy(
				autoRows = state.autoRows.map { row ->
					if (row.service == service && row.manga.id == mangaId && row.status != RowStatus.LINKED) {
						row.copy(isSelected = !row.isSelected)
					} else {
						row
					}
				},
			)
		}
	}

	fun toggleAllAutoSelected() {
		_uiState.update { state ->
			val selectAll = !state.allAutoSelected
			state.copy(
				autoRows = state.autoRows.map { row ->
					if (row.status != RowStatus.LINKED) row.copy(isSelected = selectAll) else row
				},
			)
		}
	}

	/** Step 1 CTA: link all checked auto-matched items across all connected trackers in parallel. */
	fun linkSelectedAuto() {
		val targets = _uiState.value.autoRows.filter { it.isSelected && it.status != RowStatus.LINKED }
		if (targets.isEmpty()) {
			proceedToManualStep()
			return
		}

		applyJob?.cancel()
		applyJob = viewModelScope.launch(Dispatchers.Default) {
			_uiState.update {
				it.copy(
					phase = Phase.APPLYING_AUTO,
					applyCompleted = 0,
					applyTotal = targets.size,
				)
			}
			val byService = targets.groupBy { it.service }
			val stateMutex = Mutex()
			var completed = 0
			var linked = _uiState.value.autoLinkedCount

			coroutineScope {
				byService.map { (service, rows) ->
					async {
						val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return@async
						val sem = Semaphore(linkConcurrencyFor(service))
						val paceMs = linkPaceMsFor(service)
						coroutineScope {
							rows.map { row ->
								async {
									sem.withPermit {
										val result = runCatchingCancellable {
											scrobbler.linkAndSyncNonDowngrading(
												mangaId = row.manga.id,
												targetId = row.matched.id,
												localChapter = row.localChapter,
											)
										}
										if (result.isSuccess) {
											pendingStore.consume(row.manga.id, service)
										}
										stateMutex.withLock {
											completed++
											result.onSuccess { syncedChapter ->
												linked++
												_uiState.update { state ->
													state.copy(
														applyCompleted = completed,
														autoLinkedCount = linked,
														autoRows = state.autoRows.map { r ->
															if (r.service == service && r.manga.id == row.manga.id) {
																r.copy(status = RowStatus.LINKED, syncedChapter = syncedChapter, errorMessage = null)
															} else {
																r
															}
														},
													)
												}
											}.onFailure { err ->
												err.printStackTraceDebug()
												_uiState.update { state ->
													state.copy(
														applyCompleted = completed,
														autoRows = state.autoRows.map { r ->
															if (r.service == service && r.manga.id == row.manga.id) {
																r.copy(status = RowStatus.ERROR, errorMessage = err.message ?: "Link failed")
															} else {
																r
															}
														},
													)
												}
											}
										}
										if (paceMs > 0L) delay(paceMs)
									}
								}
							}.awaitAll()
						}
					}
				}.awaitAll()
			}

			_uiState.update { state ->
				if (state.manualQueue.isNotEmpty()) {
					val firstPending = state.manualQueue.indexOfFirst { it.status == ManualItemStatus.PENDING }.coerceAtLeast(0)
					state.copy(phase = Phase.STEP_MANUAL, manualIndex = firstPending, manualError = null)
				} else {
					state.copy(phase = Phase.DONE)
				}
			}
		}
	}

	/** Jump directly from Step 1 to Step 2 manual one-by-one review. */
	fun proceedToManualStep() {
		_uiState.update { state ->
			if (state.manualQueue.isNotEmpty()) {
				val firstPending = state.manualQueue.indexOfFirst { it.status == ManualItemStatus.PENDING }.coerceAtLeast(0)
				state.copy(phase = Phase.STEP_MANUAL, manualIndex = firstPending, manualError = null)
			} else {
				state.copy(phase = Phase.DONE)
			}
		}
	}

	/** Step 2: link the current (manga, tracker) item to [candidate] immediately and advance. */
	fun linkCurrentManual(candidate: ScrobblerManga) {
		val state = _uiState.value
		val item = state.currentManualItem ?: return
		val service = item.service
		val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return
		if (state.isLinkingManual) return

		val currentIdx = state.manualIndex
		viewModelScope.launch(Dispatchers.Default) {
			_uiState.update {
				it.copy(isLinkingManual = true, linkingCandidateId = candidate.id, manualError = null)
			}
			val result = runCatchingCancellable {
				scrobbler.linkAndSyncNonDowngrading(
					mangaId = item.manga.id,
					targetId = candidate.id,
					localChapter = item.localChapter,
				)
			}
			result.onSuccess { syncedChapter ->
				pendingStore.consume(item.manga.id, service)
				_uiState.update { s ->
					val wasAlreadyLinked = s.manualQueue.getOrNull(currentIdx)?.status == ManualItemStatus.LINKED
					val wasSkipped = s.manualQueue.getOrNull(currentIdx)?.status == ManualItemStatus.SKIPPED
					val updatedQueue = s.manualQueue.mapIndexed { idx, entry ->
						if (idx == currentIdx) {
							entry.copy(
								status = ManualItemStatus.LINKED,
								linkedMatch = candidate,
								syncedChapter = syncedChapter,
							)
						} else {
							entry
						}
					}
					val nextIndex = findNextManualIndex(updatedQueue, currentIdx)
					s.copy(
						manualQueue = updatedQueue,
						manualLinkedCount = if (wasAlreadyLinked) s.manualLinkedCount else s.manualLinkedCount + 1,
						manualSkippedCount = if (wasSkipped) (s.manualSkippedCount - 1).coerceAtLeast(0) else s.manualSkippedCount,
						isLinkingManual = false,
						linkingCandidateId = null,
						manualError = null,
						manualIndex = nextIndex ?: currentIdx,
						phase = if (nextIndex == null) Phase.DONE else Phase.STEP_MANUAL,
					)
				}
			}.onFailure { err ->
				err.printStackTraceDebug()
				_uiState.update {
					it.copy(
						isLinkingManual = false,
						linkingCandidateId = null,
						manualError = err.message ?: "Failed to link",
					)
				}
			}
		}
	}

	/** Step 2: skip the current item and advance to the next item. */
	fun skipCurrentManual(dismissPermanently: Boolean = false) {
		val state = _uiState.value
		if (state.isLinkingManual) return
		val item = state.currentManualItem ?: return
		val currentIdx = state.manualIndex
		if (dismissPermanently) {
			pendingStore.dismiss(item.service, item.manga.id)
		}
		_uiState.update { s ->
			val wasSkipped = s.manualQueue.getOrNull(currentIdx)?.status == ManualItemStatus.SKIPPED
			val wasLinked = s.manualQueue.getOrNull(currentIdx)?.status == ManualItemStatus.LINKED
			val updatedQueue = s.manualQueue.mapIndexed { idx, entry ->
				if (idx == currentIdx && entry.status != ManualItemStatus.LINKED) {
					entry.copy(status = ManualItemStatus.SKIPPED)
				} else {
					entry
				}
			}
			val nextIndex = findNextManualIndex(updatedQueue, currentIdx)
			s.copy(
				manualQueue = updatedQueue,
				manualSkippedCount = if (wasSkipped || wasLinked) s.manualSkippedCount else s.manualSkippedCount + 1,
				manualError = null,
				manualIndex = nextIndex ?: currentIdx,
				phase = if (nextIndex == null) Phase.DONE else Phase.STEP_MANUAL,
			)
		}
	}

	/** Step 2: step back to the previous item in the manual queue. */
	fun previousManual() {
		_uiState.update { s ->
			if (s.isLinkingManual || s.manualIndex <= 0) s
			else s.copy(manualIndex = s.manualIndex - 1, manualError = null)
		}
	}

	/** Step 2: jump to the completion summary keeping all links saved so far. */
	fun finishManual() {
		if (_uiState.value.isLinkingManual) return
		_uiState.update { it.copy(phase = Phase.DONE, manualError = null) }
	}

	/** Live ranked search against [service] for Step 2 manual picking. */
	suspend fun searchTrackerRanked(
		service: ScrobblerService,
		query: String,
		manga: Manga,
	): List<TrackerTitleMatcher.ScoredCandidate> {
		val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return emptyList()
		val trimmed = query.trim()
		if (trimmed.isBlank()) return emptyList()
		return withContext(Dispatchers.Default) {
			val raw = runCatchingCancellable {
				scrobbler.findManga(trimmed, 0)
			}.getOrDefault(emptyList())
			val titles = buildList {
				add(manga.title)
				addAll(manga.altTitles)
				if (!trimmed.equals(manga.title, ignoreCase = true)) add(trimmed)
			}
			TrackerTitleMatcher.rankCandidates(
				title = trimmed,
				altTitles = titles,
				candidates = raw,
				limit = 12,
				expectNovel = service.isBookTracker,
			)
		}
	}

	private fun findNextManualIndex(queue: List<ManualItemUi>, currentIdx: Int): Int? {
		for (i in (currentIdx + 1) until queue.size) {
			if (queue[i].status == ManualItemStatus.PENDING) return i
		}
		for (i in 0 until currentIdx) {
			if (queue[i].status == ManualItemStatus.PENDING) return i
		}
		return null
	}

	private fun enterPostScanPhase() {
		_uiState.update { state ->
			val sortedAuto = state.autoRows.sortedWith(compareBy<AutoMatchRowUi> { it.orderIndex }.thenBy { it.service.ordinal })
			val sortedManual = state.manualQueue.sortedWith(compareBy<ManualItemUi> { it.orderIndex }.thenBy { it.service.ordinal })
			when {
				sortedAuto.isNotEmpty() -> state.copy(
					phase = Phase.STEP_AUTO,
					autoRows = sortedAuto,
					manualQueue = sortedManual,
				)
				sortedManual.isNotEmpty() -> state.copy(
					phase = Phase.STEP_MANUAL,
					autoRows = sortedAuto,
					manualQueue = sortedManual,
					manualIndex = 0,
				)
				else -> state.copy(
					phase = Phase.STEP_AUTO,
					autoRows = sortedAuto,
					manualQueue = sortedManual,
				)
			}
		}
	}

	private fun startUnifiedScan(services: List<ScrobblerService>) {
		scanJob?.cancel()
		scanJob = viewModelScope.launch(Dispatchers.Default) {
			_uiState.update {
				it.copy(
					phase = Phase.SCANNING,
					serviceProgress = services.associateWith { svc -> ServiceScanProgress(svc) },
					scanCompleted = 0,
					scanTotal = 0,
					autoRows = emptyList(),
					manualQueue = emptyList(),
					manualIndex = 0,
					autoLinkedCount = 0,
					manualLinkedCount = 0,
					manualSkippedCount = 0,
					manualError = null,
				)
			}

			val targetsByService = runCatchingCancellable {
				planner.loadUnlinkedLibraryItemsByService(services, includeDismissed = false)
			}.getOrDefault(emptyMap())

			val totalTasks = targetsByService.values.sumOf { it.size }
			val initialProgress = services.associateWith { svc ->
				val count = targetsByService[svc].orEmpty().size
				ServiceScanProgress(service = svc, completed = 0, total = count, isDone = count == 0)
			}

			if (totalTasks == 0) {
				_uiState.update {
					it.copy(
						phase = Phase.STEP_AUTO,
						serviceProgress = initialProgress,
						scanCompleted = 0,
						scanTotal = 0,
					)
				}
				return@launch
			}

			_uiState.update {
				it.copy(
					scanTotal = totalTasks,
					serviceProgress = initialProgress,
				)
			}

			val mutex = Mutex()
			val autoList = ArrayList<AutoMatchRowUi>()
			val manualList = ArrayList<ManualItemUi>()
			val progressMap = initialProgress.toMutableMap()
			var globalCompleted = 0

			// Shared cross-tracker hints populated whenever ANY tracker gets a verified Exact match:
			// 1. verifiedExternalIds: e.g. MangaBaka -> AniList/MAL/Kitsu/Shikimori, AniList -> MAL/Shikimori
			// 2. verifiedAliases: official English/Romaji/Korean/Japanese titles discovered by fast trackers (like ComicK)
			val verifiedExternalIds = ConcurrentHashMap<Long, ConcurrentHashMap<ScrobblerService, Long>>()
			val verifiedAliases = ConcurrentHashMap<Long, MutableSet<String>>()
			val rateGates = services.associateWith { TrackerBackfillPlanner.ServiceRateGate() }
			val remoteIndexes = ConcurrentHashMap<ScrobblerService, List<ScrobblerManga>>()

			fun recordVerifiedHints(mangaId: Long, match: ScrobblerManga) {
				if (match.externalIds.isNotEmpty()) {
					val idMap = verifiedExternalIds.computeIfAbsent(mangaId) { ConcurrentHashMap() }
					for ((svc, extId) in match.externalIds) {
						if (extId > 0L) idMap.putIfAbsent(svc, extId)
					}
				}
				val aliasSet = verifiedAliases.computeIfAbsent(mangaId) {
					java.util.Collections.synchronizedSet(LinkedHashSet())
				}
				if (match.name.isNotBlank()) aliasSet.add(match.name)
				match.altName?.takeIf { it.isNotBlank() }?.let(aliasSet::add)
				for (extra in match.extraTitles) {
					if (extra.isNotBlank()) aliasSet.add(extra)
				}
			}

			// Wave 1: Run ALL connected trackers simultaneously in parallel with 429-safe per-tracker gates
			coroutineScope {
				services.map { service ->
					async {
						val targets = targetsByService[service].orEmpty()
						if (targets.isEmpty()) return@async
						val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return@async
						val gate = rateGates.getValue(service)

						// Pre-fetch the user's remote library once for instant 0ms hits
						val remoteLibraryIndex = planner.prefetchRemoteLibraryAsScrobblerManga(scrobbler)
						remoteIndexes[service] = remoteLibraryIndex

						val sem = Semaphore(scanConcurrencyFor(service))
						val paceMs = scanPaceMsFor(service)
						coroutineScope {
							targets.map { target ->
								async {
									sem.withPermit {
										// Instant cross-tracker ID shortcut if another tracker already resolved exact ID
										val directId = verifiedExternalIds[target.manga.id]?.get(service)
										val outcome = if (directId != null && directId > 0L) {
											val directMatch = planner.resolveByDirectId(
												scrobbler = scrobbler,
												targetId = directId,
												fallbackTitle = target.manga.title,
												fallbackCover = target.manga.coverUrl,
												rateGate = gate,
											)
											TrackerBackfillPlanner.ScanOutcome.AutoMatched(directMatch, 1.0f)
										} else {
											val knownAliases = verifiedAliases[target.manga.id]?.let { set ->
												synchronized(set) { set.toList() }
											}.orEmpty()
											planner.scanTarget(
												scrobbler = scrobbler,
												target = target,
												remoteLibraryIndex = remoteLibraryIndex,
												extraAliases = knownAliases,
												rateGate = gate,
											)
										}

										if (outcome is TrackerBackfillPlanner.ScanOutcome.AutoMatched) {
											recordVerifiedHints(target.manga.id, outcome.match)
										}

										mutex.withLock {
											when (outcome) {
												is TrackerBackfillPlanner.ScanOutcome.AutoMatched -> {
													autoList.add(
														AutoMatchRowUi(
															service = service,
															manga = target.manga,
															localChapter = target.localChapter,
															matched = outcome.match,
															matchScore = outcome.score,
															orderIndex = target.orderIndex,
															isSelected = true,
															status = RowStatus.AUTO_MATCHED,
														),
													)
												}
												is TrackerBackfillPlanner.ScanOutcome.NeedsManual -> {
													manualList.add(
														ManualItemUi(
															service = service,
															manga = target.manga,
															localChapter = target.localChapter,
															orderIndex = target.orderIndex,
															candidates = outcome.candidates,
															status = ManualItemStatus.PENDING,
														),
													)
												}
											}
											globalCompleted++
											val prev = progressMap.getValue(service)
											val nextDone = prev.completed + 1
											progressMap[service] = prev.copy(
												completed = nextDone,
												isDone = nextDone >= prev.total,
											)
											_uiState.update { s ->
												s.copy(
													scanCompleted = globalCompleted,
													serviceProgress = progressMap.toMap(),
													autoRows = autoList.toList(),
													manualQueue = manualList.toList(),
												)
											}
										}
										if (paceMs > 0L) delay(paceMs)
									}
								}
							}.awaitAll()
						}
					}
				}.awaitAll()
			}

			// Wave 2 Rescue Pass: promote NeedsManual items using verified external IDs or aliases
			// discovered by sibling connected trackers during Wave 1!
			if (services.size > 1 && manualList.isNotEmpty()) {
				val rescueCandidates = mutex.withLock { manualList.toList() }
				val byService = rescueCandidates.groupBy { it.service }
				coroutineScope {
					byService.map { (service, items) ->
						async {
							val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return@async
							val gate = rateGates.getValue(service)
							val sem = Semaphore(scanConcurrencyFor(service))
							val paceMs = scanPaceMsFor(service)
							val remoteIdx = remoteIndexes[service].orEmpty()
							coroutineScope {
								items.map { item ->
									async {
										val directId = verifiedExternalIds[item.manga.id]?.get(service)
										val extraAliases = verifiedAliases[item.manga.id]?.let { set ->
											synchronized(set) { set.toList() }
										}.orEmpty()
										if (directId == null && extraAliases.isEmpty()) return@async

										sem.withPermit {
											val rescued: TrackerBackfillPlanner.ScanOutcome.AutoMatched? = if (directId != null && directId > 0L) {
												val directMatch = planner.resolveByDirectId(
													scrobbler = scrobbler,
													targetId = directId,
													fallbackTitle = item.manga.title,
													fallbackCover = item.manga.coverUrl,
													rateGate = gate,
												)
												TrackerBackfillPlanner.ScanOutcome.AutoMatched(directMatch, 1.0f)
											} else {
												val rescan = planner.scanTarget(
													scrobbler = scrobbler,
													target = TrackerBackfillPlanner.LibraryBackfillTarget(
														manga = item.manga,
														localChapter = item.localChapter,
														orderIndex = item.orderIndex,
													),
													remoteLibraryIndex = remoteIdx,
													extraAliases = extraAliases,
													rateGate = gate,
												)
												rescan as? TrackerBackfillPlanner.ScanOutcome.AutoMatched
											}

											if (rescued != null) {
												recordVerifiedHints(item.manga.id, rescued.match)
												mutex.withLock {
													val removed = manualList.removeAll { it.service == service && it.manga.id == item.manga.id }
													if (removed) {
														autoList.add(
															AutoMatchRowUi(
																service = service,
																manga = item.manga,
																localChapter = item.localChapter,
																matched = rescued.match,
																matchScore = rescued.score,
																orderIndex = item.orderIndex,
																isSelected = true,
																status = RowStatus.AUTO_MATCHED,
															),
														)
														_uiState.update { s ->
															s.copy(
																autoRows = autoList.toList(),
																manualQueue = manualList.toList(),
															)
														}
													}
												}
											}
											if (paceMs > 0L) delay(paceMs)
										}
									}
								}.awaitAll()
							}
						}
					}.awaitAll()
				}
			}

			enterPostScanPhase()
		}
	}

	companion object {
		/** Tuned per tracker's real rate limit so scans stay fast without triggering 429 cascades. */
		private fun scanConcurrencyFor(service: ScrobblerService): Int = when (service) {
			ScrobblerService.COMICK,
			ScrobblerService.KITSU,
			ScrobblerService.MOCK -> 4
			ScrobblerService.HARDCOVER,
			ScrobblerService.MANGABAKA,
			ScrobblerService.ANILIST,
			ScrobblerService.MAL,
			ScrobblerService.SHIKIMORI -> 2
		}

		private fun scanPaceMsFor(service: ScrobblerService): Long = when (service) {
			ScrobblerService.COMICK -> 100L
			ScrobblerService.KITSU -> 80L
			ScrobblerService.HARDCOVER -> 300L
			ScrobblerService.MAL -> 400L
			ScrobblerService.SHIKIMORI -> 450L
			ScrobblerService.MANGABAKA -> 450L
			ScrobblerService.ANILIST -> 1_050L
			ScrobblerService.MOCK -> 0L
		}

		private fun linkConcurrencyFor(service: ScrobblerService): Int = when (service) {
			ScrobblerService.COMICK,
			ScrobblerService.KITSU -> 3
			else -> 2
		}

		private fun linkPaceMsFor(service: ScrobblerService): Long = when (service) {
			ScrobblerService.ANILIST -> 700L
			ScrobblerService.MANGABAKA -> 350L
			ScrobblerService.MAL,
			ScrobblerService.SHIKIMORI -> 300L
			ScrobblerService.HARDCOVER -> 250L
			else -> 80L
		}
	}
}
