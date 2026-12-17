package org.koitharu.kotatsu.settings.userdata.storage

import androidx.compose.runtime.Immutable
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
import kotlinx.coroutines.flow.toCollection
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.util.ext.computeSize
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.local.data.LocalKind
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.isEpubBook
import org.koitharu.kotatsu.local.data.isPdfDocument
import org.koitharu.kotatsu.local.domain.DeleteReadChaptersUseCase
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ManageDownloadsViewModel @Inject constructor(
	private val localMangaRepository: LocalMangaRepository,
	private val deleteReadChaptersUseCase: DeleteReadChaptersUseCase,
	private val db: MangaDatabase,
) : ViewModel() {

	enum class SortMode {
		OLDEST,
		LARGEST,
		NEWEST,
		TITLE,
	}

	enum class ContentFilter {
		ALL,
		MANGA,
		BOOKS,
	}

	/** What a downloaded item is, which decides its wording: chapters for manga, parts for novels, nothing for a single file. */
	enum class ItemKind {
		MANGA,
		NOVEL,
		BOOK_FILE,
	}

	/** The file format of a single-file book; the screen turns it into a label. */
	enum class BookFileFormat {
		EPUB,
		PDF,
		FB2,
	}

	/** What a group of items has in common, so a message can name them ("3 manga", "2 books & novels"). */
	enum class GroupKind {
		MANGA,
		BOOKS,
		MIXED,
	}

	/**
	 * One-off results for the snackbar. Never English text: the screen formats each one from
	 * resources, so every message follows the app's language.
	 */
	@Immutable
	sealed interface StatusMessage {

		/** [deletedCount] items removed, freeing [freedBytes]; [failedCount] of the requested ones could not be removed. */
		data class ItemsDeleted(
			val deletedCount: Int,
			val failedCount: Int,
			val freedBytes: Long,
			val kind: GroupKind,
		) : StatusMessage

		data object ItemsDeleteFailed : StatusMessage

		data class ItemDeleted(val title: String, val freedBytes: Long) : StatusMessage

		data class ItemDeleteFailed(val title: String) : StatusMessage

		/** [includesParts]: novels kept as parts were cleaned too, so the message names parts as well as chapters. */
		data class ReadChaptersCleaned(val count: Int, val includesParts: Boolean) : StatusMessage

		data object NothingToClean : StatusMessage

		data object CleanFailed : StatusMessage

		data class PartsDeleted(val count: Int, val isBook: Boolean, val freedBytes: Long) : StatusMessage

		data class PartsDeleteFailed(val isBook: Boolean) : StatusMessage
	}

	@Immutable
	data class ChapterRowUi(
		val id: Long,
		/** The chapter's own title, or null to let the screen name it ("Chapter 12", "Part 3"). */
		val title: String?,
		/** Position in the list, from 0. */
		val index: Int,
		val number: Float,
		val branch: String?,
		val isRead: Boolean,
	)

	@Immutable
	data class DownloadedItemUi(
		val localManga: LocalManga,
		/** Unique per-file key on disk; two copies of the same manga can share [id]. */
		val key: String,
		val id: Long,
		val title: String,
		val coverUrl: String?,
		val kind: ItemKind,
		val fileFormat: BookFileFormat?,
		val sizeBytes: Long,
		val downloadedAt: Long,
		val chapterCount: Int,
		val readChapterCount: Int,
		val isSelected: Boolean = false,
	) {
		val isBook: Boolean
			get() = kind != ItemKind.MANGA

		val isSingleFileBook: Boolean
			get() = kind == ItemKind.BOOK_FILE

		val canManageParts: Boolean
			get() = !isSingleFileBook && chapterCount > 0
	}

	@Immutable
	data class PartsSheetState(
		val itemKey: String,
		val title: String,
		val coverUrl: String?,
		val kind: ItemKind,
		val fileFormat: BookFileFormat?,
		val sizeBytes: Long,
		val downloadedAt: Long,
		val isLoading: Boolean = true,
		val isDeleting: Boolean = false,
		val chapters: List<ChapterRowUi> = emptyList(),
		val selectedIds: Set<Long> = emptySet(),
	) {
		val isBook: Boolean
			get() = kind != ItemKind.MANGA

		val isSingleFileBook: Boolean
			get() = kind == ItemKind.BOOK_FILE

		val readCount: Int
			get() = chapters.count { it.isRead }

		val isAllSelected: Boolean
			get() = chapters.isNotEmpty() && selectedIds.size >= chapters.size
	}

	@Immutable
	data class UiState(
		val isLoading: Boolean = true,
		val isWorking: Boolean = false,
		val items: List<DownloadedItemUi> = emptyList(),
		val sortMode: SortMode = SortMode.OLDEST,
		val contentFilter: ContentFilter = ContentFilter.ALL,
		val searchQuery: String = "",
		val partsSheet: PartsSheetState? = null,
		val statusMessage: StatusMessage? = null,
	) {
		val totalBytes: Long
			get() = items.sumOf { it.sizeBytes }

		val mangaBytes: Long
			get() = items.sumOf { if (it.isBook) 0L else it.sizeBytes }

		val bookBytes: Long
			get() = items.sumOf { if (it.isBook) it.sizeBytes else 0L }

		val mangaCount: Int
			get() = items.count { !it.isBook }

		val bookCount: Int
			get() = items.count { it.isBook }

		val hasBothTypes: Boolean
			get() = mangaCount > 0 && bookCount > 0

		/** Something that "Clean read chapters" can act on: manga, or novels kept as separate parts. */
		val hasCleanableItems: Boolean
			get() = items.any { it.canManageParts }

		/** Novels with separate parts are among the cleanable items, so the action names parts too. */
		val cleanIncludesParts: Boolean
			get() = items.any { it.kind == ItemKind.NOVEL && it.canManageParts }

		val readChapterTotal: Int
			get() = items.sumOf { it.readChapterCount }

		val visibleItems: List<DownloadedItemUi>
			get() {
				val q = searchQuery.trim()
				val filtered = items.filter { item ->
					val matchesType = when (contentFilter) {
						ContentFilter.ALL -> true
						ContentFilter.MANGA -> !item.isBook
						ContentFilter.BOOKS -> item.isBook
					}
					val matchesQuery = q.isEmpty() || item.title.contains(q, ignoreCase = true)
					matchesType && matchesQuery
				}
				return when (sortMode) {
					SortMode.OLDEST -> filtered.sortedWith(compareBy<DownloadedItemUi> { it.downloadedAt }.thenBy { it.title.lowercase(Locale.ROOT) })
					SortMode.NEWEST -> filtered.sortedWith(compareByDescending<DownloadedItemUi> { it.downloadedAt }.thenBy { it.title.lowercase(Locale.ROOT) })
					SortMode.LARGEST -> filtered.sortedWith(compareByDescending<DownloadedItemUi> { it.sizeBytes }.thenBy { it.title.lowercase(Locale.ROOT) })
					SortMode.TITLE -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
				}
			}

		val selectedItems: List<DownloadedItemUi>
			get() = items.filter { it.isSelected }

		val selectedBytes: Long
			get() = items.sumOf { if (it.isSelected) it.sizeBytes else 0L }
	}

	private val _uiState = MutableStateFlow(UiState())
	val uiState: StateFlow<UiState> = _uiState.asStateFlow()

	private var loadJob: Job? = null
	private var sheetJob: Job? = null
	private var actionJob: Job? = null

	init {
		refresh()
	}

	fun refresh() {
		loadJob?.cancel()
		loadJob = viewModelScope.launch(Dispatchers.IO) {
			val prevSelected = _uiState.value.items.filter { it.isSelected }.mapTo(HashSet()) { it.key }
			_uiState.update { it.copy(isLoading = it.items.isEmpty()) }

			val raw = runCatchingCancellable {
				localMangaRepository.getRawListAsFlow().toCollection(ArrayList())
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrDefault(ArrayList())

			val uniqueRaw = deduplicateByFile(raw)
			val sem = Semaphore(6)
			val loaded = coroutineScope {
				uniqueRaw.map { (key, local) ->
					async {
						sem.withPermit {
							buildItemUi(local, key = key, isSelected = key in prevSelected)
						}
					}
				}.awaitAll()
			}

			_uiState.update { state ->
				val nextFilter = when {
					state.contentFilter == ContentFilter.MANGA && loaded.none { !it.isBook } -> ContentFilter.ALL
					state.contentFilter == ContentFilter.BOOKS && loaded.none { it.isBook } -> ContentFilter.ALL
					else -> state.contentFilter
				}
				state.copy(
					isLoading = false,
					items = loaded,
					contentFilter = nextFilter,
				)
			}
		}
	}

	private suspend fun buildItemUi(local: LocalManga, key: String, isSelected: Boolean): DownloadedItemUi {
		val file = local.file
		val isEpub = file.isEpubBook
		val isPdf = file.isPdfDocument
		val isSingleFile = isEpub || isPdf
		val kind = when {
			isSingleFile -> ItemKind.BOOK_FILE
			local.kind == LocalKind.BOOK -> ItemKind.NOVEL
			else -> ItemKind.MANGA
		}
		val format = when {
			isEpub -> BookFileFormat.EPUB
			isPdf -> BookFileFormat.PDF
			file.extension.equals("fb2", ignoreCase = true) -> BookFileFormat.FB2
			else -> null
		}
		val size = runCatchingCancellable { file.computeSize() }.getOrDefault(file.length().coerceAtLeast(0L))
		val downloadedAt = local.createdAt.takeIf { it > 0L } ?: file.lastModified().coerceAtLeast(0L)

		var chapterCount = 0
		var readCount = 0
		if (!isSingleFile) {
			val details = runCatchingCancellable {
				localMangaRepository.getDetails(local.manga)
			}.getOrNull()
			val chapters = details?.chapters.orEmpty()
			chapterCount = chapters.size
			if (chapters.isNotEmpty()) {
				readCount = findReadChapterIds(local.manga.id, chapters).size
			}
		}

		return DownloadedItemUi(
			localManga = local,
			key = key,
			id = local.manga.id,
			title = local.manga.title,
			coverUrl = local.manga.coverUrl,
			kind = kind,
			fileFormat = format,
			sizeBytes = size,
			downloadedAt = downloadedAt,
			chapterCount = chapterCount,
			readChapterCount = readCount,
			isSelected = isSelected,
		)
	}

	/** Chapters before the one last read, in that chapter's branch: the ones "Clean read chapters" would remove. */
	private suspend fun findReadChapterIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long> {
		val history = runCatching { db.getHistoryDao().find(mangaId) }.getOrNull() ?: return emptySet()
		val current = chapters.firstOrNull { it.id == history.chapterId } ?: return emptySet()
		val branchChapters = chapters.filter { it.branch == current.branch }
		val idx = branchChapters.indexOfFirst { it.id == current.id }
		if (idx <= 0) return emptySet()
		return branchChapters.take(idx).mapTo(HashSet()) { it.id }
	}

	fun setSortMode(mode: SortMode) {
		_uiState.update { it.copy(sortMode = mode) }
	}

	fun setContentFilter(filter: ContentFilter) {
		_uiState.update { it.copy(contentFilter = filter) }
	}

	fun setSearchQuery(query: String) {
		_uiState.update { it.copy(searchQuery = query) }
	}

	fun clearStatusMessage() {
		_uiState.update { it.copy(statusMessage = null) }
	}

	fun toggleSelect(itemKey: String) {
		_uiState.update { state ->
			state.copy(
				items = state.items.map { item ->
					if (item.key == itemKey) item.copy(isSelected = !item.isSelected) else item
				},
			)
		}
	}

	fun selectAllVisible(selected: Boolean) {
		_uiState.update { state ->
			val visibleKeys = state.visibleItems.mapTo(HashSet()) { it.key }
			state.copy(
				items = state.items.map { item ->
					if (item.key in visibleKeys) item.copy(isSelected = selected) else item
				},
			)
		}
	}

	fun clearSelection() {
		_uiState.update { state ->
			state.copy(items = state.items.map { if (it.isSelected) it.copy(isSelected = false) else it })
		}
	}

	fun deleteItems(keys: Set<String>) {
		if (keys.isEmpty() || _uiState.value.isWorking) return
		val targets = _uiState.value.items.filter { it.key in keys }
		if (targets.isEmpty()) return

		actionJob?.cancel()
		actionJob = viewModelScope.launch(Dispatchers.IO) {
			_uiState.update { it.copy(isWorking = true, statusMessage = null) }
			val deleted = ArrayList<DownloadedItemUi>(targets.size)
			for (item in targets) {
				val ok = runCatchingCancellable {
					localMangaRepository.delete(item.localManga.manga)
				}.onFailure {
					it.printStackTraceDebug()
				}.getOrDefault(false)
				if (ok) {
					deleted.add(item)
				}
			}
			val deletedKeys = deleted.mapTo(HashSet()) { it.key }
			val freed = deleted.sumOf { it.sizeBytes }
			val message = when {
				deleted.isEmpty() -> StatusMessage.ItemsDeleteFailed
				deleted.size == 1 && targets.size == 1 -> StatusMessage.ItemDeleted(deleted.single().title, freed)
				else -> StatusMessage.ItemsDeleted(
					deletedCount = deleted.size,
					failedCount = targets.size - deleted.size,
					freedBytes = freed,
					kind = groupKindOf(deleted),
				)
			}
			_uiState.update {
				it.copy(
					isWorking = false,
					items = it.items.filterNot { item -> item.key in deletedKeys },
					partsSheet = it.partsSheet?.takeUnless { s -> s.itemKey in deletedKeys },
					statusMessage = message,
				)
			}
		}
	}

	fun cleanReadChapters() {
		if (_uiState.value.isWorking) return
		val includesParts = _uiState.value.cleanIncludesParts
		actionJob?.cancel()
		actionJob = viewModelScope.launch(Dispatchers.IO) {
			_uiState.update { it.copy(isWorking = true, statusMessage = null) }
			val result = runCatchingCancellable {
				deleteReadChaptersUseCase()
			}.onFailure {
				it.printStackTraceDebug()
			}
			val removed = result.getOrDefault(0)
			_uiState.update {
				it.copy(
					isWorking = false,
					statusMessage = when {
						result.isFailure -> StatusMessage.CleanFailed
						removed > 0 -> StatusMessage.ReadChaptersCleaned(removed, includesParts)
						else -> StatusMessage.NothingToClean
					},
				)
			}
			if (removed > 0) {
				refresh()
			}
		}
	}

	/** Opens the item's sheet: its chapters or parts to pick from, or, for a single-file book, the whole file. */
	fun openItemParts(itemKey: String) {
		val item = _uiState.value.items.firstOrNull { it.key == itemKey } ?: return

		sheetJob?.cancel()
		_uiState.update {
			it.copy(
				partsSheet = PartsSheetState(
					itemKey = item.key,
					title = item.title,
					coverUrl = item.coverUrl,
					kind = item.kind,
					fileFormat = item.fileFormat,
					sizeBytes = item.sizeBytes,
					downloadedAt = item.downloadedAt,
					isLoading = !item.isSingleFileBook,
				),
			)
		}
		if (item.isSingleFileBook) return

		sheetJob = viewModelScope.launch(Dispatchers.IO) {
			val details = runCatchingCancellable {
				localMangaRepository.getDetails(item.localManga.manga)
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrNull()
			val chapters = details?.chapters.orEmpty()
			val readIds = if (chapters.isNotEmpty()) {
				findReadChapterIds(item.id, chapters)
			} else {
				emptySet()
			}
			val rows = chapters.mapIndexed { idx, ch ->
				ChapterRowUi(
					id = ch.id,
					title = ch.title?.takeIf { it.isNotBlank() },
					index = idx,
					number = ch.number,
					branch = ch.branch,
					isRead = ch.id in readIds,
				)
			}
			_uiState.update { state ->
				val sheet = state.partsSheet ?: return@update state
				if (sheet.itemKey != itemKey) return@update state
				state.copy(
					partsSheet = sheet.copy(
						isLoading = false,
						chapters = rows,
						selectedIds = readIds,
					),
				)
			}
		}
	}

	fun dismissPartsSheet() {
		sheetJob?.cancel()
		_uiState.update { it.copy(partsSheet = null) }
	}

	fun toggleChapterSelected(chapterId: Long) {
		_uiState.update { state ->
			val sheet = state.partsSheet ?: return@update state
			val next = if (chapterId in sheet.selectedIds) sheet.selectedIds - chapterId else sheet.selectedIds + chapterId
			state.copy(partsSheet = sheet.copy(selectedIds = next))
		}
	}

	fun selectReadChaptersInSheet() {
		_uiState.update { state ->
			val sheet = state.partsSheet ?: return@update state
			val readIds = sheet.chapters.filter { it.isRead }.mapTo(HashSet()) { it.id }
			state.copy(partsSheet = sheet.copy(selectedIds = readIds))
		}
	}

	fun selectOldestHalfInSheet() {
		_uiState.update { state ->
			val sheet = state.partsSheet ?: return@update state
			val count = (sheet.chapters.size / 2).coerceAtLeast(1)
			val ids = sheet.chapters.take(count).mapTo(HashSet()) { it.id }
			state.copy(partsSheet = sheet.copy(selectedIds = ids))
		}
	}

	fun selectAllInSheet(selected: Boolean) {
		_uiState.update { state ->
			val sheet = state.partsSheet ?: return@update state
			val ids = if (selected) sheet.chapters.mapTo(HashSet()) { it.id } else emptySet()
			state.copy(partsSheet = sheet.copy(selectedIds = ids))
		}
	}

	/** Deletes the item shown in the sheet as a whole (a single-file book, or every part at once). */
	fun deleteSheetItem() {
		val sheet = _uiState.value.partsSheet ?: return
		if (sheet.isDeleting) return
		val item = _uiState.value.items.firstOrNull { it.key == sheet.itemKey } ?: return
		deleteWholeItem(item)
	}

	fun deleteSelectedPartsInSheet() {
		val sheet = _uiState.value.partsSheet ?: return
		if (sheet.selectedIds.isEmpty() || sheet.isDeleting || _uiState.value.isWorking) return
		val item = _uiState.value.items.firstOrNull { it.key == sheet.itemKey } ?: return
		if (sheet.isAllSelected) {
			deleteWholeItem(item)
			return
		}
		val selected = sheet.selectedIds

		actionJob?.cancel()
		actionJob = viewModelScope.launch(Dispatchers.IO) {
			_uiState.update { s ->
				s.copy(
					isWorking = true,
					statusMessage = null,
					partsSheet = s.partsSheet?.copy(isDeleting = true),
				)
			}
			val ok = runCatchingCancellable {
				localMangaRepository.deleteChapters(item.localManga.manga, selected)
				true
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrDefault(false)

			if (ok) {
				val updatedItem = buildItemUi(item.localManga, key = item.key, isSelected = item.isSelected)
				val remainingChapters = sheet.chapters.filterNot { it.id in selected }
				_uiState.update { s ->
					s.copy(
						isWorking = false,
						items = s.items.map { if (it.key == item.key) updatedItem else it },
						partsSheet = if (remainingChapters.isEmpty()) {
							null
						} else {
							s.partsSheet?.copy(
								isDeleting = false,
								sizeBytes = updatedItem.sizeBytes,
								chapters = remainingChapters,
								selectedIds = emptySet(),
							)
						},
						statusMessage = StatusMessage.PartsDeleted(
							count = selected.size,
							isBook = item.isBook,
							freedBytes = (item.sizeBytes - updatedItem.sizeBytes).coerceAtLeast(0L),
						),
					)
				}
			} else {
				_uiState.update { s ->
					s.copy(
						isWorking = false,
						partsSheet = s.partsSheet?.copy(isDeleting = false),
						statusMessage = StatusMessage.PartsDeleteFailed(item.isBook),
					)
				}
			}
		}
	}

	private fun deleteWholeItem(item: DownloadedItemUi) {
		if (_uiState.value.isWorking) return
		actionJob?.cancel()
		actionJob = viewModelScope.launch(Dispatchers.IO) {
			_uiState.update { s ->
				s.copy(
					isWorking = true,
					statusMessage = null,
					partsSheet = s.partsSheet?.copy(isDeleting = true),
				)
			}
			val ok = runCatchingCancellable {
				localMangaRepository.delete(item.localManga.manga)
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrDefault(false)
			_uiState.update { s ->
				s.copy(
					isWorking = false,
					items = if (ok) s.items.filterNot { it.key == item.key } else s.items,
					partsSheet = if (ok) null else s.partsSheet?.copy(isDeleting = false),
					statusMessage = if (ok) {
						StatusMessage.ItemDeleted(item.title, item.sizeBytes)
					} else {
						StatusMessage.ItemDeleteFailed(item.title)
					},
				)
			}
		}
	}

	companion object {

		internal fun fileKeyOf(local: LocalManga): String =
			runCatching { local.file.canonicalPath }.getOrDefault(local.file.absolutePath)

		internal fun deduplicateByFile(raw: List<LocalManga>): List<Pair<String, LocalManga>> {
			val seen = HashSet<String>(raw.size)
			return buildList(raw.size) {
				for (local in raw) {
					val key = fileKeyOf(local)
					if (seen.add(key)) {
						add(key to local)
					}
				}
			}
		}

		fun groupKindOf(items: Collection<DownloadedItemUi>): GroupKind = when {
			items.all { it.isBook } -> GroupKind.BOOKS
			items.none { it.isBook } -> GroupKind.MANGA
			else -> GroupKind.MIXED
		}
	}
}
