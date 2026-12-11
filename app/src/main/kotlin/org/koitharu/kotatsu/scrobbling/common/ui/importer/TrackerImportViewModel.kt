package org.koitharu.kotatsu.scrobbling.common.ui.importer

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
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.alternatives.domain.AlternativeSourceScope
import org.koitharu.kotatsu.alternatives.domain.AlternativesUseCase
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.model.isTextSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.explore.data.SourcePresetsRepository
import org.koitharu.kotatsu.favourites.data.toFavouriteCategory
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.domain.AutoTrackUseCase
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerTitleMatcher
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerLibraryEntry
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import org.koitharu.kotatsu.sourcescore.domain.RankedSource
import org.koitharu.kotatsu.sourcescore.domain.SourceRanker
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

@HiltViewModel
class TrackerImportViewModel @Inject constructor(
	@Suppress("UNUSED_PARAMETER") savedStateHandle: SavedStateHandle,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val sourcesRepository: MangaSourcesRepository,
	private val presetsRepository: SourcePresetsRepository,
	private val alternativesUseCase: AlternativesUseCase,
	private val searchHelperFactory: SearchV2Helper.Factory,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val mangaDataRepository: MangaDataRepository,
	private val favouritesRepository: FavouritesRepository,
	private val sourceRanker: SourceRanker,
	private val autoTrackUseCase: AutoTrackUseCase,
) : ViewModel() {

	enum class Step {
		NO_TRACKER,
		LOADING_LIST,
		PICK_ENTRIES,
		COMPARING_SOURCES,
		CHOOSE_SOURCE,
		RESOLVING_SOURCE,
		REVIEW_MATCHES,
		IMPORTING,
		DONE,
	}

	enum class MatchRowStatus {
		AUTO_MATCHED,
		MANUAL_SELECTED,
		NEEDS_MANUAL,
		IMPORTED,
		ERROR,
	}

	@Immutable
	data class ServiceLoadStatus(
		val service: ScrobblerService,
		val isLoading: Boolean = true,
		val loadedCount: Int = 0,
		val error: String? = null,
	)

	@Immutable
	data class SourceScopeOption(
		val scope: AlternativeSourceScope,
		val label: String,
	)

	@Immutable
	data class ImportSourcePlan(
		val source: MangaSource,
		val matches: Map<String, Manga>,
		val totalSampled: Int,
		val averageSimilarity: Float,
	) {
		val matchedCount: Int get() = matches.size
		val matchRate: Float get() = if (totalSampled == 0) 0f else matchedCount.toFloat() / totalSampled.toFloat()
	}

	@Immutable
	data class SourceImportUsage(
		val source: MangaSource,
		val count: Int,
	)

	@Immutable
	data class EntryUi(
		val key: String,
		val entry: ScrobblerLibraryEntry,
		val allEntries: List<ScrobblerLibraryEntry>,
		val isAlreadyLinked: Boolean,
		val isSelected: Boolean,
	) {
		val services: List<ScrobblerService>
			get() = allEntries.map { it.service }.distinct()

		val maxChaptersRead: Int
			get() = allEntries.maxOfOrNull { it.chaptersRead } ?: entry.chaptersRead

		val isBook: Boolean
			get() = entry.service.isBookTracker
	}

	@Immutable
	data class MatchRowUi(
		val key: String,
		val entry: ScrobblerLibraryEntry,
		val allEntries: List<ScrobblerLibraryEntry>,
		val matchedManga: Manga? = null,
		val candidates: List<Manga> = emptyList(),
		val isSelected: Boolean = false,
		val status: MatchRowStatus = MatchRowStatus.NEEDS_MANUAL,
		val errorMessage: String? = null,
	) {
		val services: List<ScrobblerService>
			get() = allEntries.map { it.service }.distinct()

		val maxChaptersRead: Int
			get() = allEntries.maxOfOrNull { it.chaptersRead } ?: entry.chaptersRead

		val isBook: Boolean
			get() = entry.service.isBookTracker
	}

	@Immutable
	data class UiState(
		val connectedServices: List<ScrobblerService> = emptyList(),
		val serviceStatuses: Map<ScrobblerService, ServiceLoadStatus> = emptyMap(),
		val step: Step = Step.LOADING_LIST,
		val statusFilter: Set<ScrobblingStatus> = emptySet(),
		val entries: List<EntryUi> = emptyList(),
		// Mass-migration source comparison state
		val remainingQueue: List<EntryUi> = emptyList(),
		val scopeOptions: List<SourceScopeOption> = emptyList(),
		val selectedScope: AlternativeSourceScope = AlternativeSourceScope.Enabled,
		val sourcePlans: List<ImportSourcePlan> = emptyList(),
		val activeSource: MangaSource? = null,
		val compareCompleted: Int = 0,
		val compareTotal: Int = 0,
		val compareSourcesRemaining: Int = 0,
		val compareSampleSize: Int = 0,
		// Review & import state
		val matches: List<MatchRowUi> = emptyList(),
		val categories: List<FavouriteCategory> = emptyList(),
		val selectedCategoryId: Long? = null,
		val syncProgressToHistory: Boolean = true,
		val progress: Int = 0,
		val total: Int = 0,
		val importedCount: Int = 0,
		val sourceUsage: List<SourceImportUsage> = emptyList(),
		val errorMessage: String? = null,
	) {
		val visibleEntries: List<EntryUi>
			get() = entries.filter { item ->
				!item.isAlreadyLinked && (statusFilter.isEmpty() || item.allEntries.any { it.status in statusFilter })
			}

		val selectedEntryCount: Int
			get() = visibleEntries.count { it.isSelected }

		val readyToImportCount: Int
			get() = matches.count { it.isSelected && it.matchedManga != null && it.status != MatchRowStatus.IMPORTED }
	}

	private val _uiState = MutableStateFlow(UiState())
	val uiState: StateFlow<UiState> = _uiState.asStateFlow()

	private var loadJob: Job? = null
	private var planJob: Job? = null
	private var resolveJob: Job? = null
	private var importJob: Job? = null

	private val usedSourceNames = HashSet<String>()
	private val failedSourceNames = HashSet<String>()
	private val sourceUsageMap = LinkedHashMap<String, SourceImportUsage>()

	init {
		refreshConnectedServices()
	}

	fun refreshConnectedServices() {
		val connected = scrobblers
			.filter { it.isConnected }
			.map { it.scrobblerService }
			.sortedBy { it.ordinal }
		if (connected.isEmpty()) {
			_uiState.update {
				it.copy(
					connectedServices = emptyList(),
					serviceStatuses = emptyMap(),
					step = Step.NO_TRACKER,
				)
			}
		} else {
			_uiState.update { it.copy(connectedServices = connected) }
			loadAllConnectedLists(connected)
		}
	}

	fun toggleStatusFilter(status: ScrobblingStatus) {
		_uiState.update { state ->
			val next = if (status in state.statusFilter) state.statusFilter - status else state.statusFilter + status
			state.copy(statusFilter = next)
		}
	}

	fun clearStatusFilter() {
		_uiState.update { it.copy(statusFilter = emptySet()) }
	}

	fun toggleEntrySelected(key: String) {
		_uiState.update { state ->
			state.copy(
				entries = state.entries.map { item ->
					if (item.key == key && !item.isAlreadyLinked) {
						item.copy(isSelected = !item.isSelected)
					} else {
						item
					}
				},
			)
		}
	}

	fun selectAllVisible(selected: Boolean) {
		val visibleKeys = _uiState.value.visibleEntries.mapTo(HashSet()) { it.key }
		_uiState.update { state ->
			state.copy(
				entries = state.entries.map { item ->
					if (item.key in visibleKeys) item.copy(isSelected = selected) else item
				},
			)
		}
	}

	fun backToPickEntries() {
		planJob?.cancel()
		resolveJob?.cancel()
		_uiState.update {
			it.copy(
				step = Step.PICK_ENTRIES,
				activeSource = null,
				matches = emptyList(),
			)
		}
	}

	fun backToChooseSource() {
		resolveJob?.cancel()
		_uiState.update {
			it.copy(
				step = Step.CHOOSE_SOURCE,
				activeSource = null,
				matches = emptyList(),
			)
		}
	}

	fun toggleSyncProgressToHistory() {
		_uiState.update { it.copy(syncProgressToHistory = !it.syncProgressToHistory) }
	}

	/** Step 1 -> Step 2: start mass-migration-style source comparison across candidate sources. */
	fun startSourceComparison() {
		val selectedItems = _uiState.value.visibleEntries.filter { it.isSelected }
		if (selectedItems.isEmpty()) return
		usedSourceNames.clear()
		failedSourceNames.clear()
		sourceUsageMap.clear()
		_uiState.update {
			it.copy(
				remainingQueue = selectedItems,
				importedCount = 0,
				sourceUsage = emptyList(),
				activeSource = null,
				matches = emptyList(),
			)
		}
		runSourceComparison(selectedItems, scopeOverride = null)
	}

	fun selectSourceScope(scope: AlternativeSourceScope) {
		if (_uiState.value.selectedScope == scope && _uiState.value.step == Step.CHOOSE_SOURCE) return
		val remaining = _uiState.value.remainingQueue
		if (remaining.isEmpty()) return
		failedSourceNames.clear()
		runSourceComparison(remaining, scopeOverride = scope)
	}

	/** Step 2 -> Step 3: user picked a ranked source; resolve all remaining titles against it. */
	fun selectComparisonSource(source: MangaSource) {
		val state = _uiState.value
		val remaining = state.remainingQueue
		if (remaining.isEmpty()) return
		val existingPlan = state.sourcePlans.firstOrNull { it.source.name == source.name }
		val knownMatches = existingPlan?.matches.orEmpty()

		resolveJob?.cancel()
		resolveJob = viewModelScope.launch(Dispatchers.Default) {
			_uiState.update {
				it.copy(
					step = Step.RESOLVING_SOURCE,
					activeSource = source,
					progress = knownMatches.size,
					total = remaining.size,
					matches = emptyList(),
				)
			}
			val categories = loadCategories()
			val isBookSource = source.isTextSource()
			val eligibleItems = remaining.filter { it.isBook == isBookSource }.ifEmpty { remaining }

			val resolvedMap = HashMap<String, Manga>(knownMatches)
			val completed = AtomicInteger(resolvedMap.size)
			_uiState.update { it.copy(progress = completed.get(), total = eligibleItems.size) }

			val toQuery = eligibleItems.filterNot { it.key in resolvedMap }
			val isWebView = alternativesUseCase.isWebViewSource(source)
			val sem = Semaphore(if (isWebView) 1 else MAX_RESOLVE_PARALLELISM)
			val timeout = if (isWebView) WEBVIEW_REQUEST_TIMEOUT_MS else COMPARISON_REQUEST_TIMEOUT_MS
			val mapMutex = Mutex()

			coroutineScope {
				toQuery.map { item ->
					async {
						sem.withPermit {
							val match = findBestMatchOnSource(item, source, timeout)
							if (match != null) {
								mapMutex.withLock { resolvedMap[item.key] = match.manga }
							}
							val done = completed.incrementAndGet()
							_uiState.update { it.copy(progress = done) }
						}
					}
				}.awaitAll()
			}

			val rows = eligibleItems.map { item ->
				val matched = resolvedMap[item.key]
				MatchRowUi(
					key = item.key,
					entry = item.entry,
					allEntries = item.allEntries,
					matchedManga = matched,
					candidates = listOfNotNull(matched),
					isSelected = matched != null,
					status = if (matched != null) MatchRowStatus.AUTO_MATCHED else MatchRowStatus.NEEDS_MANUAL,
				)
			}

			_uiState.update { s ->
				s.copy(
					step = Step.REVIEW_MATCHES,
					categories = categories,
					selectedCategoryId = s.selectedCategoryId ?: defaultCategoryId(categories),
					matches = rows,
				)
			}
		}
	}

	/** Open manual review directly for remaining unmatched items across all sources. */
	fun openManualReviewForRemaining() {
		val remaining = _uiState.value.remainingQueue
		if (remaining.isEmpty()) {
			_uiState.update { it.copy(step = Step.DONE) }
			return
		}
		viewModelScope.launch(Dispatchers.Default) {
			val categories = loadCategories()
			val rows = remaining.map { item ->
				MatchRowUi(
					key = item.key,
					entry = item.entry,
					allEntries = item.allEntries,
					matchedManga = null,
					candidates = emptyList(),
					isSelected = false,
					status = MatchRowStatus.NEEDS_MANUAL,
				)
			}
			_uiState.update { s ->
				s.copy(
					step = Step.REVIEW_MATCHES,
					activeSource = null,
					categories = categories,
					selectedCategoryId = s.selectedCategoryId ?: defaultCategoryId(categories),
					matches = rows,
				)
			}
		}
	}

	fun finishRemaining() {
		planJob?.cancel()
		resolveJob?.cancel()
		_uiState.update { it.copy(step = Step.DONE) }
	}

	suspend fun searchSourcesManually(query: String, isBook: Boolean = false): List<Manga> {
		if (query.isBlank()) return emptyList()
		return withContext(Dispatchers.Default) {
			val active = _uiState.value.activeSource
			val enabled = sourcesRepository.getEnabledSources()
			val filtered = buildList {
				if (active != null && active.isTextSource() == isBook) add(active)
				for (s in enabled) {
					if (s.isTextSource() == isBook && s.name != active?.name) add(s)
				}
			}.ifEmpty { enabled }.take(MAX_MANUAL_SEARCH_SOURCES)
			searchSourcesByQuery(query.trim(), filtered)
		}
	}

	fun setManualSourceMatch(key: String, manga: Manga) {
		_uiState.update { state ->
			state.copy(
				matches = state.matches.map { row ->
					if (row.key == key) {
						row.copy(
							matchedManga = manga,
							isSelected = true,
							status = MatchRowStatus.MANUAL_SELECTED,
							errorMessage = null,
						)
					} else {
						row
					}
				},
			)
		}
	}

	fun toggleMatchSelected(key: String) {
		_uiState.update { state ->
			state.copy(
				matches = state.matches.map { row ->
					if (row.key == key && row.matchedManga != null && row.status != MatchRowStatus.IMPORTED) {
						row.copy(isSelected = !row.isSelected)
					} else {
						row
					}
				},
			)
		}
	}

	fun selectCategory(categoryId: Long) {
		_uiState.update { it.copy(selectedCategoryId = categoryId) }
	}

	/** Batch-imports selected matches; if unimported titles remain, loops back to remaining sources like Mass Migration! */
	fun executeImport() {
		val state = _uiState.value
		val targets = state.matches.filter {
			it.isSelected && it.matchedManga != null && it.status != MatchRowStatus.IMPORTED
		}
		if (targets.isEmpty()) return

		importJob?.cancel()
		importJob = viewModelScope.launch(Dispatchers.Default) {
			_uiState.update { it.copy(step = Step.IMPORTING, progress = 0, total = targets.size) }
			val categoryId = resolveTargetCategoryId(state.selectedCategoryId)
			val writeHistory = state.syncProgressToHistory
			val progressCount = AtomicInteger(0)
			val importedCount = AtomicInteger(state.importedCount)
			val stateMutex = Mutex()
			val newlyImportedKeys = HashSet<String>()
			val newlyImportedForTracking = ArrayList<Pair<Manga, Int>>()
			val isWebView = state.activeSource?.let { alternativesUseCase.isWebViewSource(it) } == true
			val importSem = Semaphore(if (isWebView) 1 else MAX_IMPORT_PARALLELISM)

			coroutineScope {
				targets.map { row ->
					async {
						importSem.withPermit {
							val manga = row.matchedManga ?: return@withPermit
							val outcome = runCatchingCancellable {
								mangaDataRepository.storeManga(manga, replaceExisting = true)
								if (categoryId != null) {
									favouritesRepository.addToCategory(categoryId, listOf(manga))
								}
								for (srcEntry in row.allEntries) {
									val scrobbler = scrobblers.firstOrNull { it.scrobblerService == srcEntry.service } ?: continue
									scrobbler.saveImportedRate(manga.id, srcEntry)
								}
								val chaptersRead = row.maxChaptersRead
								val isPlannedOnly = row.allEntries.all { it.status == ScrobblingStatus.PLANNED }
								val isCompleted = row.allEntries.any { it.status == ScrobblingStatus.COMPLETED }
								if (writeHistory && (!isPlannedOnly || chaptersRead > 0)) {
									seedLocalHistory(manga, chaptersRead, isCompleted)
								}
							}
							val doneNow = progressCount.incrementAndGet()
							stateMutex.withLock {
								outcome.onSuccess {
									val totalImported = importedCount.incrementAndGet()
									newlyImportedKeys.add(row.key)
									val enrichedAlts = (manga.altTitles + row.allEntries.flatMap { it.allTitles })
										.filter { it.isNotBlank() && !it.equals(manga.title, ignoreCase = true) }
										.toSet()
									newlyImportedForTracking.add(manga.copy(altTitles = enrichedAlts) to row.maxChaptersRead)
									val prevUsage = sourceUsageMap[manga.source.name]
									sourceUsageMap[manga.source.name] = SourceImportUsage(
										source = manga.source,
										count = (prevUsage?.count ?: 0) + 1,
									)
									_uiState.update { s ->
										s.copy(
											progress = doneNow,
											importedCount = totalImported,
											sourceUsage = sourceUsageMap.values.toList(),
											matches = s.matches.map { m ->
												if (m.key == row.key) {
													m.copy(status = MatchRowStatus.IMPORTED, errorMessage = null)
												} else {
													m
												}
											},
										)
									}
								}.onFailure { err ->
									err.printStackTraceDebug()
									_uiState.update { s ->
										s.copy(
											progress = doneNow,
											matches = s.matches.map { m ->
												if (m.key == row.key) {
													m.copy(status = MatchRowStatus.ERROR, errorMessage = err.message ?: "Import failed")
												} else {
													m
												}
											},
										)
									}
								}
							}
						}
					}
				}.awaitAll()
			}

			if (newlyImportedForTracking.isNotEmpty()) {
				autoTrackUseCase.trackImportedBatchAsync(newlyImportedForTracking.toList())
			}

			state.activeSource?.let { usedSourceNames.add(it.name) }
			val stillRemaining = state.remainingQueue.filterNot { it.key in newlyImportedKeys }
			val updatedEntries = state.entries.map { e ->
				if (e.key in newlyImportedKeys) e.copy(isAlreadyLinked = true, isSelected = false) else e
			}

			if (stillRemaining.isEmpty()) {
				_uiState.update {
					it.copy(
						step = Step.DONE,
						entries = updatedEntries,
						remainingQueue = emptyList(),
						activeSource = null,
						sourceUsage = sourceUsageMap.values.toList(),
					)
				}
			} else if (state.activeSource != null) {
				// Mass-migration loop: immediately re-compare remaining titles across unused sources!
				_uiState.update {
					it.copy(
						entries = updatedEntries,
						remainingQueue = stillRemaining,
						activeSource = null,
						matches = emptyList(),
						sourceUsage = sourceUsageMap.values.toList(),
					)
				}
				runSourceComparison(stillRemaining, scopeOverride = _uiState.value.selectedScope)
			} else {
				_uiState.update {
					it.copy(
						step = Step.DONE,
						entries = updatedEntries,
						remainingQueue = stillRemaining,
						sourceUsage = sourceUsageMap.values.toList(),
					)
				}
			}
		}
	}

	private fun runSourceComparison(
		queue: List<EntryUi>,
		scopeOverride: AlternativeSourceScope?,
	) {
		planJob?.cancel()
		planJob = viewModelScope.launch(Dispatchers.Default) {
			val scopeOptions = loadScopeOptions()
			val chosenScope = scopeOverride ?: _uiState.value.selectedScope.takeIf { s ->
				scopeOptions.any { it.scope == s }
			} ?: scopeOptions.firstOrNull()?.scope ?: AlternativeSourceScope.Enabled

			val hasManga = queue.any { !it.isBook }
			val hasBooks = queue.any { it.isBook }
			val candidateSources = getCandidateSourcesForScope(chosenScope, wantManga = hasManga, wantBooks = hasBooks)
				.filterNot { it.name in usedSourceNames || it.name in failedSourceNames }

			val sample = representativeSample(queue, MAX_COMPARISON_SAMPLE)
			if (candidateSources.isEmpty() || sample.isEmpty()) {
				_uiState.update {
					it.copy(
						step = Step.CHOOSE_SOURCE,
						scopeOptions = scopeOptions,
						selectedScope = chosenScope,
						sourcePlans = emptyList(),
						compareCompleted = 0,
						compareTotal = 0,
						compareSourcesRemaining = 0,
						compareSampleSize = sample.size,
					)
				}
				return@launch
			}

			val totalChecks = candidateSources.sumOf { src ->
				val isBookSrc = src.isTextSource()
				sample.count { it.isBook == isBookSrc }.coerceAtLeast(1)
			}
			_uiState.update {
				it.copy(
					step = Step.COMPARING_SOURCES,
					scopeOptions = scopeOptions,
					selectedScope = chosenScope,
					sourcePlans = emptyList(),
					compareCompleted = 0,
					compareTotal = totalChecks,
					compareSourcesRemaining = candidateSources.size,
					compareSampleSize = sample.size,
				)
			}

			val progressLock = Any()
			var completedChecks = 0
			var completedSources = 0
			fun reportProgress(titleCompleted: Boolean = false, sourceCompleted: Boolean = false) {
				synchronized(progressLock) {
					if (titleCompleted) completedChecks++
					if (sourceCompleted) completedSources++
					_uiState.update { s ->
						s.copy(
							compareCompleted = completedChecks,
							compareSourcesRemaining = (candidateSources.size - completedSources).coerceAtLeast(0),
						)
					}
				}
			}

			val sourceSem = Semaphore(MAX_CONCURRENT_COMPARED_SOURCES)
			val plans = coroutineScope {
				candidateSources.map { source ->
					async {
						sourceSem.withPermit {
							val isBookSrc = source.isTextSource()
							val seedsForSource = sample.filter { it.isBook == isBookSrc }
							if (seedsForSource.isEmpty()) {
								reportProgress(titleCompleted = true, sourceCompleted = true)
								return@withPermit null
							}
							val comparison = compareSource(source, seedsForSource) {
								reportProgress(titleCompleted = true)
							}
							reportProgress(sourceCompleted = true)
							if (comparison.failed) {
								synchronized(progressLock) { failedSourceNames.add(source.name) }
								null
							} else if (comparison.matches.isEmpty()) {
								null
							} else {
								ImportSourcePlan(
									source = source,
									matches = comparison.matches.mapValues { it.value.manga },
									totalSampled = seedsForSource.size,
									averageSimilarity = comparison.matches.values.map { it.score }.average().toFloat(),
								)
							}
						}
					}
				}.awaitAll().filterNotNull()
			}.sortedWith(
				compareByDescending<ImportSourcePlan> { it.matchedCount }
					.thenByDescending { it.averageSimilarity },
			)

			_uiState.update {
				it.copy(
					step = Step.CHOOSE_SOURCE,
					sourcePlans = plans,
				)
			}
		}
	}

	private data class ScoredSourceMatch(val manga: Manga, val score: Float)
	private data class SeedOutcome(val match: ScoredSourceMatch?, val timedOut: Boolean, val failed: Boolean)
	private data class SourceComparisonResult(val matches: Map<String, ScoredSourceMatch>, val failed: Boolean)

	private suspend fun compareSource(
		source: MangaSource,
		seeds: List<EntryUi>,
		onTitleChecked: () -> Unit,
	): SourceComparisonResult {
		val isWebView = alternativesUseCase.isWebViewSource(source)
		val parallelism = if (isWebView) 1 else MAX_COMPARISON_PARALLELISM_PER_SOURCE
		val timeout = if (isWebView) WEBVIEW_REQUEST_TIMEOUT_MS else COMPARISON_REQUEST_TIMEOUT_MS
		val matches = LinkedHashMap<String, ScoredSourceMatch>()

		suspend fun runSeed(seed: EntryUi): SeedOutcome {
			var hadError = false
			return withTimeoutOrNull(timeout) {
				val hit = findBestMatchOnSource(seed, source, timeout, maxQueries = 1, onError = { hadError = true })
				SeedOutcome(match = hit, timedOut = false, failed = hit == null && hadError)
			} ?: SeedOutcome(match = null, timedOut = true, failed = true)
		}

		// Probe first 2 seeds (or 1 if sample has only 1) before calling a source dead —
		// avoids dropping healthy sources when a single romanized title 404s.
		var processed = 0
		var timeouts = 0
		var consecutiveFailures = 0
		val probeCount = minOf(2, seeds.size)
		for (i in 0 until probeCount) {
			val seed = seeds[i]
			val outcome = runSeed(seed)
			onTitleChecked()
			processed++
			if (outcome.match != null) {
				matches[seed.key] = outcome.match
				consecutiveFailures = 0
			} else if (outcome.failed) {
				consecutiveFailures++
				if (outcome.timedOut) timeouts++
			} else {
				consecutiveFailures = 0
			}
		}
		if (matches.isEmpty() && consecutiveFailures >= probeCount) {
			repeat((seeds.size - processed).coerceAtLeast(0)) { onTitleChecked() }
			return SourceComparisonResult(matches, failed = true)
		}

		for (batch in seeds.drop(processed).chunked(parallelism)) {
			if (timeouts >= MAX_TIMEOUTS_PER_SOURCE) break
			val results = coroutineScope {
				batch.map { seed ->
					async { seed.key to runSeed(seed) }
				}.awaitAll()
			}
			processed += batch.size
			for ((key, outcome) in results) {
				onTitleChecked()
				if (outcome.timedOut) timeouts++
				if (outcome.match != null) matches[key] = outcome.match
			}
		}
		repeat((seeds.size - processed).coerceAtLeast(0)) { onTitleChecked() }
		return SourceComparisonResult(matches, failed = false)
	}

	private suspend fun findBestMatchOnSource(
		item: EntryUi,
		source: MangaSource,
		timeoutMs: Long,
		maxQueries: Int = 2,
		onError: (() -> Unit)? = null,
	): ScoredSourceMatch? {
		val combinedTitles = item.allEntries.flatMap { it.allTitles }.distinct()
		val queries = TrackerTitleMatcher.buildSearchQueries(item.entry.title, combinedTitles).take(maxQueries)
		val searchHelper = searchHelperFactory.create(source)
		var best: ScoredSourceMatch? = null
		var anySuccess = false

		for (q in queries) {
			var queryFailed = false
			val list = withTimeoutOrNull(timeoutMs) {
				runCatchingCancellable {
					searchHelper(q, SearchKind.TITLE)?.manga
						?: mangaRepositoryFactory.create(source).getList(0, null, MangaListFilter(query = q))
				}.onFailure {
					queryFailed = true
				}.getOrNull()
			}
			if (list != null) {
				anySuccess = true
			} else if (queryFailed) {
				continue
			} else {
				continue
			}
			for (cand in list) {
				val score = TrackerTitleMatcher.scoreCandidate(
					localTitles = combinedTitles,
					candidateName = cand.title,
					candidateAltName = cand.altTitles.joinToString(", ").takeIf { it.isNotBlank() },
					expectNovel = item.isBook,
				)
				if (score >= AUTO_SOURCE_MATCH_THRESHOLD && (best == null || score > best.score)) {
					best = ScoredSourceMatch(cand, score)
				}
			}
			if (best != null && best.score >= 0.94f) break
		}
		if (!anySuccess && best == null) {
			onError?.invoke()
		}
		return best
	}

	private suspend fun loadScopeOptions(): List<SourceScopeOption> {
		val out = ArrayList<SourceScopeOption>()
		val presets = runCatching { presetsRepository.getAll() }.getOrDefault(emptyList())
		val activeId = settings.activeSourcePresetId
		val activePreset = presets.firstOrNull { it.id == activeId }
		out.add(SourceScopeOption(AlternativeSourceScope.Enabled, "Enabled sources"))
		if (activePreset != null) {
			out.add(SourceScopeOption(AlternativeSourceScope.Preset(activePreset.id), activePreset.title))
		}
		for (p in presets) {
			if (p.id != activeId) {
				out.add(SourceScopeOption(AlternativeSourceScope.Preset(p.id), p.title))
			}
		}
		out.add(SourceScopeOption(AlternativeSourceScope.Disabled, "Other sources"))
		return out
	}

	private suspend fun getCandidateSourcesForScope(
		scope: AlternativeSourceScope,
		wantManga: Boolean,
		wantBooks: Boolean,
	): List<MangaSource> {
		val raw: Collection<MangaSource> = when (scope) {
			AlternativeSourceScope.Enabled -> sourcesRepository.getEnabledSources()
			AlternativeSourceScope.Disabled -> sourcesRepository.getDisabledSources()
			is AlternativeSourceScope.Preset -> {
				val preset = runCatching { presetsRepository.getAll().firstOrNull { it.id == scope.id } }.getOrNull()
				if (preset != null) {
					sourcesRepository.allMangaSources.filter { it.name in preset.sources }
				} else {
					sourcesRepository.getEnabledSources()
				}
			}
		}
		val filtered = raw.distinctBy { it.name }
			.filter { src ->
				(!settings.isNsfwContentDisabled || !src.isNsfw()) &&
					((wantBooks && src.isTextSource()) || (wantManga && !src.isTextSource()))
			}
		val snapshot = runCatchingCancellable { sourceRanker.snapshot() }.getOrNull()
		val ranked = if (snapshot != null) {
			filtered.map { snapshot.rank(it) }
				.sortedWith(
					compareBy<RankedSource> { it.isCircuitOpen }
						.thenByDescending { it.isHot }
						.thenByDescending { it.isProven }
						.thenByDescending { it.composite },
				)
				.map { it.source }
		} else {
			filtered
		}
		if (wantBooks && wantManga && ranked.size > MAX_COMPARED_SOURCES) {
			val bookSources = ranked.filter { it.isTextSource() }.take(MAX_BOOK_SOURCES_IN_MIXED_CAP)
			val mangaSources = ranked.filterNot { it.isTextSource() }.take(MAX_COMPARED_SOURCES - bookSources.size)
			return mangaSources + bookSources
		}
		return ranked.take(MAX_COMPARED_SOURCES)
	}

	private fun representativeSample(items: List<EntryUi>, limit: Int): List<EntryUi> {
		if (items.size <= limit) return items
		val sorted = items.sortedBy { it.entry.title.lowercase(Locale.ROOT) }
		return List(limit) { index ->
			val pos = index.toDouble() * sorted.lastIndex / (limit - 1)
			sorted[pos.roundToInt()]
		}.distinctBy { it.key }
	}

	private fun loadAllConnectedLists(services: List<ScrobblerService>) {
		loadJob?.cancel()
		loadJob = viewModelScope.launch(Dispatchers.Default) {
			val initialStatuses = services.associateWith { ServiceLoadStatus(it, isLoading = true) }
			_uiState.update {
				it.copy(
					step = Step.LOADING_LIST,
					serviceStatuses = initialStatuses,
					entries = emptyList(),
					matches = emptyList(),
					errorMessage = null,
				)
			}

			val categories = loadCategories()
			val linkedByService = services.associateWith { svc ->
				runCatching { db.getScrobblingDao().findLinkedTargetIds(svc.id).toHashSet() }.getOrDefault(emptySet())
			}

			val statusMutex = Mutex()
			val statusesMap = initialStatuses.toMutableMap()
			val fetchedLists = coroutineScope {
				services.map { service ->
					async {
						val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service }
							?: return@async service to Result.failure<List<ScrobblerLibraryEntry>>(IllegalStateException("Unavailable"))
						val result = runCatchingCancellable { scrobbler.fetchUserList() }
						statusMutex.withLock {
							statusesMap[service] = result.fold(
								onSuccess = { list -> ServiceLoadStatus(service, isLoading = false, loadedCount = list.size) },
								onFailure = { err ->
									err.printStackTraceDebug()
									ServiceLoadStatus(service, isLoading = false, error = err.message ?: "Failed")
								},
							)
							_uiState.update { it.copy(serviceStatuses = statusesMap.toMap()) }
						}
						service to result
					}
				}.awaitAll()
			}

			val allFetched = ArrayList<Pair<ScrobblerLibraryEntry, Boolean>>()
			val errors = ArrayList<String>()
			for ((service, res) in fetchedLists) {
				res.onSuccess { list ->
					val linked = linkedByService[service].orEmpty()
					for (entry in list) {
						allFetched.add(entry to (entry.targetId in linked))
					}
				}.onFailure { err ->
					errors.add("${service.name}: ${err.message ?: "Failed"}")
				}
			}

			val grouped = LinkedHashMap<String, MutableList<Pair<ScrobblerLibraryEntry, Boolean>>>()
			for (pair in allFetched) {
				val entry = pair.first
				val norm = TrackerTitleMatcher.normalize(entry.title).ifEmpty { entry.targetId.toString() }
				val bucket = if (entry.service.isBookTracker) "book:$norm" else "manga:$norm"
				grouped.getOrPut(bucket) { ArrayList() }.add(pair)
			}

			val mergedItems = grouped.entries.map { (bucketKey, pairs) ->
				val allEntries = pairs.map { it.first }
				val primary = allEntries.firstOrNull { !it.coverUrl.isNullOrBlank() } ?: allEntries.first()
				val alreadyLinkedEverywhere = pairs.all { it.second }
				val defaultSelected = !alreadyLinkedEverywhere && allEntries.any {
					it.status == ScrobblingStatus.READING || it.status == ScrobblingStatus.PLANNED
				}
				EntryUi(
					key = bucketKey,
					entry = primary,
					allEntries = allEntries,
					isAlreadyLinked = alreadyLinkedEverywhere,
					isSelected = defaultSelected,
				)
			}

			_uiState.update {
				it.copy(
					step = Step.PICK_ENTRIES,
					serviceStatuses = statusesMap.toMap(),
					entries = mergedItems,
					categories = categories,
					selectedCategoryId = it.selectedCategoryId ?: defaultCategoryId(categories),
					errorMessage = if (mergedItems.isEmpty() && errors.isNotEmpty()) errors.joinToString("\n") else null,
				)
			}
		}
	}

	private fun defaultCategoryId(categories: List<FavouriteCategory>): Long {
		val existingDedicated = categories.firstOrNull {
			it.title.equals(TRACKER_IMPORT_CATEGORY_TITLE, ignoreCase = true)
		}
		return existingDedicated?.id ?: CATEGORY_TRACKER_IMPORT
	}

	private suspend fun resolveTargetCategoryId(selectedId: Long?): Long? {
		val categories = loadCategories()
		if (selectedId == null || selectedId == CATEGORY_TRACKER_IMPORT) {
			val existing = categories.firstOrNull {
				it.title.equals(TRACKER_IMPORT_CATEGORY_TITLE, ignoreCase = true)
			}
			val resolved = existing ?: favouritesRepository.createCategory(
				title = TRACKER_IMPORT_CATEGORY_TITLE,
				sortOrder = ListSortOrder.NEWEST,
				isTrackerEnabled = true,
				isVisibleOnShelf = true,
			)
			val refreshed = loadCategories()
			_uiState.update { it.copy(categories = refreshed, selectedCategoryId = resolved.id) }
			return resolved.id
		}
		return selectedId
	}

	private suspend fun loadCategories(): List<FavouriteCategory> {
		return runCatchingCancellable {
			db.getFavouriteCategoriesDao().findAll().map { it.toFavouriteCategory() }
		}.getOrDefault(emptyList())
	}

	private suspend fun searchSourcesByQuery(
		query: String,
		sources: List<MangaSource>,
	): List<Manga> = coroutineScope {
		if (sources.isEmpty()) return@coroutineScope emptyList()
		val semaphore = Semaphore(MAX_MANUAL_CONCURRENT_SOURCES)
		sources.map { source ->
			async {
				semaphore.withPermit {
					withTimeoutOrNull(MANUAL_SEARCH_TIMEOUT_MS) {
						runCatchingCancellable {
							val repo = mangaRepositoryFactory.create(source)
							repo.getList(0, null, MangaListFilter(query = query)).take(4)
						}.getOrDefault(emptyList())
					}.orEmpty()
				}
			}
		}.awaitAll().flatten()
	}

	private suspend fun seedLocalHistory(manga: Manga, chaptersRead: Int, isCompleted: Boolean) {
		val details = withTimeoutOrNull(DETAILS_TIMEOUT_MS) {
			runCatchingCancellable {
				mangaRepositoryFactory.create(manga.source).getDetails(manga)
			}.getOrNull()
		} ?: return
		val chapters = details.chapters?.takeIf { it.isNotEmpty() } ?: return
		// Prefer the branch with the best coverage (most chapters, or containing chaptersRead)
		val branches = chapters.groupBy { it.branch }
		val chosenBranch = branches.values.maxWithOrNull(
			compareBy<List<org.koitharu.kotatsu.parsers.model.MangaChapter>> { list ->
				if (chaptersRead > 0) {
					list.any { ch ->
						val num = if (ch.number > 0f) ch.number else (list.indexOf(ch) + 1).toFloat()
						abs(num - chaptersRead.toFloat()) <= 1.5f
					}
				} else {
					true
				}
			}.thenBy { it.size },
		) ?: chapters
		val targetChapter = when {
			chaptersRead > 0 -> chosenBranch.withIndex().minByOrNull { (i, ch) ->
				val num = if (ch.number > 0f) ch.number else (i + 1).toFloat()
				abs(num - chaptersRead.toFloat())
			}?.value ?: chosenBranch.first()

			isCompleted -> chosenBranch.last()
			else -> chosenBranch.first()
		}
		val idx = chosenBranch.indexOfFirst { it.id == targetChapter.id }.coerceAtLeast(0)
		val percent = if (isCompleted && chaptersRead <= 0) {
			1f
		} else {
			((idx + 1).toFloat() / chosenBranch.size.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
		}
		val now = System.currentTimeMillis()
		mangaDataRepository.storeManga(details, replaceExisting = true)
		db.getHistoryDao().upsert(
			HistoryEntity(
				mangaId = details.id,
				createdAt = now,
				updatedAt = now,
				chapterId = targetChapter.id,
				page = 0,
				scroll = 0f,
				percent = percent,
				chaptersCount = chosenBranch.size,
				deletedAt = 0L,
			),
		)
	}

	companion object {
		const val CATEGORY_TRACKER_IMPORT = -1L
		const val TRACKER_IMPORT_CATEGORY_TITLE = "Imported from Trackers"

		private const val MAX_COMPARISON_SAMPLE = 25
		private const val MAX_COMPARED_SOURCES = 25
		private const val MAX_BOOK_SOURCES_IN_MIXED_CAP = 5
		private const val MAX_CONCURRENT_COMPARED_SOURCES = 8
		private const val MAX_COMPARISON_PARALLELISM_PER_SOURCE = 3
		private const val MAX_RESOLVE_PARALLELISM = 5
		private const val MAX_IMPORT_PARALLELISM = 5
		private const val MAX_TIMEOUTS_PER_SOURCE = 3
		private const val COMPARISON_REQUEST_TIMEOUT_MS = 12_000L
		private const val WEBVIEW_REQUEST_TIMEOUT_MS = 25_000L
		private const val MAX_MANUAL_SEARCH_SOURCES = 6
		private const val MAX_MANUAL_CONCURRENT_SOURCES = 3
		private const val MANUAL_SEARCH_TIMEOUT_MS = 6_000L
		private const val DETAILS_TIMEOUT_MS = 15_000L
		private const val AUTO_SOURCE_MATCH_THRESHOLD = 0.78f
	}
}
