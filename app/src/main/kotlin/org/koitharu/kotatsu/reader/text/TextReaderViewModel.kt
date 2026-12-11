package org.koitharu.kotatsu.reader.text

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import android.os.SystemClock
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isTextContent
import org.koitharu.kotatsu.core.nav.MangaIntent
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.domain.DetailsInteractor
import org.koitharu.kotatsu.details.domain.DetailsLoadUseCase
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.history.domain.HistoryUpdateUseCase
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.domain.pace.PaceCodec
import org.koitharu.kotatsu.reader.domain.pace.WebtoonWindow
import org.koitharu.kotatsu.reader.text.highlight.TextHighlight
import org.koitharu.kotatsu.reader.text.highlight.TextHighlightDraft
import org.koitharu.kotatsu.reader.text.highlight.TextHighlightsRepository
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.stats.domain.StatsCollector
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * A chapter to show and where to put the reader in it. [serial] tells one opening from the next, so that the screen
 * can tell a new chapter from the same one shown again after a rotation.
 */
data class ChapterRequest(
	val serial: Int,
	val index: Int,
	val chapter: MangaChapter,
	val chaptersCount: Int,
	val page: Int,
	val scroll: Int,
	val anchor: String?,
	/** Open at the last page, as when turning back from the start of the next chapter. */
	val fromEnd: Boolean = false,
	/** A place to mark for a moment once the chapter is shown: a search result or a highlight that was picked. */
	val mark: TextMark? = null,
)

/** What is left to read, as the toolbar shows it; [bookMinutes] is null when nothing of the book's length is known. */
data class TimeLeft(val chapterMinutes: Float, val bookMinutes: Float?, val approximate: Boolean)

/** A stretch of a chapter from a character of one block to a character of another, the end excluded. */
data class TextMark(val startBlock: Int, val startOffset: Int, val endBlock: Int, val endOffset: Int)

private const val SAVE_INTERVAL_MS = 3000L
private const val BOOKMARK_DEBOUNCE_MS = 120L
private const val MAX_FONT_NAME_LENGTH = 120

@HiltViewModel
class TextReaderViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	private val detailsLoadUseCase: DetailsLoadUseCase,
	private val historyRepository: HistoryRepository,
	private val historyUpdateUseCase: HistoryUpdateUseCase,
	private val interactor: DetailsInteractor,
	private val settings: AppSettings,
	private val remoteChapterLoader: RemoteChapterLoader,
	private val repositoryFactory: MangaRepository.Factory,
	private val localMangaRepository: LocalMangaRepository,
	private val bookmarksRepository: BookmarksRepository,
	private val highlightsRepository: TextHighlightsRepository,
	private val bookSettingsRepository: TextBookSettingsRepository,
	private val statsCollector: StatsCollector,
	@ApplicationContext private val context: Context,
) : BaseViewModel() {

	private val intent = MangaIntent(savedStateHandle)

	// The chapters of an online title that are on the device, by id; null until first asked for
	@Volatile
	private var downloaded: Map<Long, MangaChapter>? = null

	private val details = MutableStateFlow<MangaDetails?>(null)
	private val mangaState = MutableStateFlow<Manga?>(null)
	val manga: StateFlow<Manga?> = mangaState.asStateFlow()

	private val request = MutableStateFlow<ChapterRequest?>(null)
	val chapterRequest: StateFlow<ChapterRequest?> = request.asStateFlow()

	// What the reader has set for every book, and what this book has of its own (null: it follows the global ones). What
	// the screen sees is the two put together; only the speeds are always the global ones
	private val globalSettings = MutableStateFlow(settings.textReaderSettings)
	private val bookOverride = MutableStateFlow<TextReaderSettings?>(null)
	private val settingsLock = Any()
	private val readerSettings = MutableStateFlow(settings.textReaderSettings)
	val textSettings: StateFlow<TextReaderSettings> = readerSettings.asStateFlow()

	private val bookSpecific = MutableStateFlow(false)

	/** Whether the settings are this book's own ("Only for this book"). */
	val isBookSpecific: StateFlow<Boolean> = bookSpecific.asStateFlow()

	private var bookSettingsLoaded = false

	/** One write at a time, and a newer one replaces one that has not started: the last word is the one that is kept. */
	private class BookSave(val settings: TextReaderSettings?)

	private val bookSaves = MutableStateFlow<BookSave?>(null)

	// ---- the time left ----

	// The characters of the chapters whose text has been counted, by chapter id
	private val chapterLengths = ConcurrentHashMap<Long, Int>()
	private val paceTracker = ReadingPaceTracker()
	private val timeLeftState = MutableStateFlow<TimeLeft?>(null)

	/** What is left of the chapter and of the book; null until the chapter on screen is known. */
	val timeLeft: StateFlow<TimeLeft?> = timeLeftState.asStateFlow()

	@Volatile
	private var blockLengths = IntArray(0)

	@Volatile
	private var blockStarts = IntArray(0)

	@Volatile
	private var chapterLength = 0

	@Volatile
	private var charsRead = 0

	@Volatile
	private var onScreen = false

	@Volatile
	private var bookInfo: TextBookInfo? = null
	private var measureJob: Job? = null
	private var measureIndex = -1

	// Built once; a title that has no online chapters to match (a book on the device) is not asked about again
	@Volatile
	private var linkMatcher: ChapterLinkMatcher? = null

	@Volatile
	private var linkMatcherBuilt = false

	/** Messages for a toast: a bookmark added or removed, a font refused. */
	val onShowToast = MutableEventFlow<Int>()

	/** The place at the top of the screen as chapter and block, which is what a bookmark is found by. */
	private val bookmarkPlace = MutableStateFlow<Pair<Long, Int>?>(null)

	/** Whether the block at the top of the screen, in the chapter shown, has a bookmark. It follows the scrolling. */
	@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
	val isBookmarked: StateFlow<Boolean> = combine(
		mangaState.filterNotNull(),
		bookmarkPlace.filterNotNull().distinctUntilChanged().debounce(BOOKMARK_DEBOUNCE_MS),
	) { manga, place -> manga to place }
		.flatMapLatest { (manga, place) ->
			bookmarksRepository.observeBookmark(manga, place.first, place.second).map { it != null }
		}
		.stateIn(viewModelScope, SharingStarted.Eagerly, false)

	/** The highlights and notes of this title, oldest first; empty until the title is known. */
	@OptIn(ExperimentalCoroutinesApi::class)
	val highlights: StateFlow<List<TextHighlight>> = mangaState.filterNotNull()
		.flatMapLatest { highlightsRepository.observe(it.id) }
		.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

	private val searcher = BookSearcher(
		resolve = { resolveLocation(it) },
		cachedRemote = { chapter -> mangaState.value?.let { remoteChapterLoader.cachedHtml(it, chapter) } },
		isRemoteCached = {
			val manga = mangaState.value
			if (manga == null || manga.isLocal) {
				{ true }
			} else {
				val keys = remoteChapterLoader.cachedKeys()
				val sourceName = manga.source.name
				{ chapter -> RemoteText.cacheKey(sourceName, chapter.url) in keys }
			}
		},
	)

	private val fontVersion = MutableStateFlow(CustomFont.version(fontFile()))

	/** The version of the custom font file, null when there is none; it goes into the style sheet. */
	val customFontVersion: StateFlow<Long?> = fontVersion.asStateFlow()

	/** Null until it is known; true when nothing is to be written to the history. */
	val isIncognito = MutableStateFlow(savedStateHandle.get<Boolean>(ReaderIntent.EXTRA_INCOGNITO))

	/**
	 * Whether the title comes from a novel or book source rather than from a file of the device. A title can mix both
	 * kinds of chapter, so what to read a chapter from is [resolveLocation]'s answer, not this.
	 */
	val isRemote: Boolean
		get() = mangaState.value?.let { it.isTextContent() && !it.isLocal } == true

	val isKeepScreenOn: Boolean get() = settings.isReaderKeepScreenOn

	private val autoscrollPaced = MutableStateFlow(settings.isTextAutoscrollPaced)

	/** Whether book autoscroll matches the reader's learned book pace (separate from webtoons). */
	val isAutoscrollPaced: StateFlow<Boolean> = autoscrollPaced.asStateFlow()

	fun setAutoscrollPaced(on: Boolean) {
		if (autoscrollPaced.value != on) {
			autoscrollPaced.value = on
			settings.isTextAutoscrollPaced = on
		}
	}

	fun loadBookPace(): List<WebtoonWindow> = PaceCodec.decodeWebtoon(settings.paceBook)

	fun saveBookPace(windows: List<WebtoonWindow>) {
		settings.paceBook = PaceCodec.encodeWebtoon(windows)
	}

	val chapters: List<MangaChapter>
		get() = details.value?.allChapters.orEmpty()

	private var serial = 0
	private var blockCount = 1
	private var latestSerial = -1
	private var latest: ReaderState? = null
	private var pending: Pending? = null
	private var saveJob: Job? = null
	private var prefetchJob: Job? = null

	private class Pending(val state: ReaderState, val percent: Float)

	init {
		initIncognitoMode()
		load()
		viewModelScope.launch(Dispatchers.Default) {
			bookSaves.filterNotNull().collectLatest { save -> writeBookSettings(save) }
		}
	}

	fun updateSettings(transform: (TextReaderSettings) -> TextReaderSettings) {
		synchronized(settingsLock) {
			val current = readerSettings.value
			val updated = transform(current).coerced()
			if (updated == current) {
				return
			}
			val book = bookOverride.value
			if (book == null) {
				globalSettings.value = updated
				settings.textReaderSettings = updated
			} else {
				// The speeds are the reader's for every book; all the rest of what changed belongs to this one
				val global = globalSettings.value.copy(
					autoscrollSpeed = updated.autoscrollSpeed,
					speechRate = updated.speechRate,
				)
				if (global != globalSettings.value) {
					globalSettings.value = global
					settings.textReaderSettings = global
				}
				if (book.withLookOf(updated) != book) {
					bookOverride.value = updated
					bookSaves.value = BookSave(updated)
				}
			}
			publishSettings()
		}
	}

	/**
	 * Turns "Only for this book" on, which keeps the settings as they are now for this title alone, or off, which drops
	 * them so that the settings of every book apply again.
	 */
	fun setBookSpecific(on: Boolean) {
		synchronized(settingsLock) {
			if (mangaState.value == null || on == (bookOverride.value != null)) {
				return
			}
			if (on) {
				val current = readerSettings.value
				bookOverride.value = current
				bookSaves.value = BookSave(current)
			} else {
				bookOverride.value = null
				bookSaves.value = BookSave(null)
			}
			publishSettings()
		}
	}

	private fun publishSettings() {
		val book = bookOverride.value
		val global = globalSettings.value
		readerSettings.value = if (book != null) global.withLookOf(book) else global
		bookSpecific.value = book != null
	}

	/** Reads the book's own settings, if it has any, before the first chapter is shown, so that it opens as it was left. */
	private suspend fun loadBookSettings(mangaId: Long) {
		if (bookSettingsLoaded) {
			return
		}
		bookSettingsLoaded = true
		try {
			val stored = bookSettingsRepository.get(mangaId, globalSettings.value)
			if (stored != null) {
				synchronized(settingsLock) {
					bookOverride.value = stored
					publishSettings()
				}
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
		}
	}

	private suspend fun writeBookSettings(save: BookSave) {
		val manga = mangaState.value ?: return
		try {
			if (save.settings == null) {
				bookSettingsRepository.delete(manga.id)
			} else {
				bookSettingsRepository.save(manga, save.settings, Instant.now().toEpochMilli())
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
		}
	}

	/**
	 * Where the reader is to be put when [request] is shown. After a rotation the screen asks again for a chapter it
	 * already showed, and the reader goes back to where it was, not to where the chapter was first opened.
	 */
	fun startPosition(request: ChapterRequest): ReaderState {
		val seen = latest
		return if (seen != null && latestSerial == request.serial && seen.chapterId == request.chapter.id) {
			seen
		} else {
			ReaderState(request.chapter.id, request.page, request.scroll)
		}
	}

	/** Whether the chapter is to be shown at its end: asked for so, and not already read to some place in it. */
	fun startsAtEnd(request: ChapterRequest): Boolean = request.fromEnd && latestSerial != request.serial

	/** The place to mark when [request] is shown, not again after a rotation once the reader has been in the chapter. */
	fun markFor(request: ChapterRequest): TextMark? = request.mark.takeIf { latestSerial != request.serial }

	fun onChapterLoaded(request: ChapterRequest, blockCount: Int, blockLengths: IntArray = IntArray(0)) {
		if (request.serial == serial) {
			this.blockCount = blockCount.coerceAtLeast(1)
			val starts = IntArray(blockLengths.size)
			var sum = 0
			for (i in blockLengths.indices) {
				starts[i] = sum
				sum += blockLengths[i]
			}
			this.blockLengths = blockLengths
			blockStarts = starts
			chapterLength = sum
			charsRead = 0
			if (sum > 0) {
				chapterLengths[request.chapter.id] = sum
			}
			paceTracker.reset()
			refreshTimeLeft()
			measureChapters(request.index)
		}
	}

	/** The name of the voice the reader chose for a language (see [SpeechVoices.languageKey]), or null for none. */
	fun savedVoice(languageKey: String): String? = settings.getTextVoice(languageKey)

	fun saveVoice(languageKey: String, voiceName: String?) = settings.setTextVoice(languageKey, voiceName)

	/** What is known of the book that is shown: its language, and whether it is turned from the right. */
	fun setBookInfo(info: TextBookInfo?) {
		bookInfo = info
		refreshTimeLeft()
	}

	/** Whether the reader is looking at the page; the speed of reading is only learned then. */
	fun setOnScreen(visible: Boolean) {
		onScreen = visible
		if (!visible) {
			paceTracker.reset()
			mangaState.value?.id?.let { statsCollector.onPause(it) }
		} else {
			recordBookStats()
		}
	}

	private fun isCjkBook() = TextLanguages.isCjk(bookInfo?.language)

	private fun readingSpeed(): Float {
		val cjk = isCjkBook()
		return settings.getTextReadingSpeed(cjk) ?: ReadingTime.defaultSpeed(cjk)
	}

	private fun refreshTimeLeft() {
		val current = request.value
		if (current == null || chapterLength <= 0) {
			timeLeftState.value = null
			return
		}
		val known = HashMap<Int, Int>()
		for ((i, chapter) in chapters.withIndex()) {
			chapterLengths[chapter.id]?.let { known[i] = it }
		}
		val estimate = ReadingTime.estimate(
			chapterIndex = current.index,
			chaptersCount = current.chaptersCount,
			chapterLength = chapterLength,
			chapterRemaining = chapterLength - charsRead,
			knownLengths = known,
			cpm = readingSpeed(),
		)
		timeLeftState.value = TimeLeft(estimate.chapterMinutes, estimate.bookMinutes, estimate.approximate)
	}

	/**
	 * Counts the characters of the next [MEASURE_AHEAD] chapters after [from] whose text is on the device, once each (the
	 * counts are kept for the session), in the background: the length of the book that is left is worked out from them.
	 * The rest is guessed from the average of those. A downloaded novel can have a thousand chapters, and parsing them
	 * all every time the reader opens would be a heavy load for little gain.
	 */
	private fun measureChapters(from: Int) {
		if (measureJob?.isActive == true) {
			if (measureIndex == from) {
				return
			}
			// The reader has moved: the window is somewhere else now
			measureJob?.cancel()
		}
		val list = chapters
		val last = minOf(list.lastIndex, from + MEASURE_AHEAD)
		val targets = if (from < 0) emptyList() else (from + 1..last).map { list[it] }
			.filter { !chapterLengths.containsKey(it.id) }
		if (targets.isEmpty()) {
			return
		}
		measureIndex = from
		measureJob = viewModelScope.launch(Dispatchers.Default) {
			// Let the WebView parse and render the opened chapter before spending CPU measuring upcoming chapters
			delay(MEASURE_DELAY_MS)
			try {
				val reader = ChapterTextReader(
					resolve = { resolveLocation(it) },
					cachedRemote = { chapter -> mangaState.value?.let { remoteChapterLoader.cachedHtml(it, chapter) } },
				)
				reader.use {
					var counted = 0
					for (chapter in targets) {
						if (chapterLengths.containsKey(chapter.id)) {
							continue
						}
						val html = reader.read(chapter) ?: continue
						chapterLengths[chapter.id] = ChapterHtml.blockTexts(html).sumOf { text -> text.length }
						if (++counted % 10 == 0) {
							refreshTimeLeft()
						}
						yield()
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
			}
			refreshTimeLeft()
		}
	}

	/** The chapter of this title that a link of the page leads to, if it leads to one; see [ChapterLinkMatcher]. */
	suspend fun findChapterLink(url: String): ChapterLinkMatcher.Match? {
		if (!linkMatcherBuilt) {
			linkMatcher = buildLinkMatcher()
			linkMatcherBuilt = true
		}
		return linkMatcher?.find(url)
	}

	/** The place in the list of a chapter, by its id, or -1. */
	fun indexOfChapter(chapterId: Long): Int = chapters.indexOfFirst { it.id == chapterId }

	/**
	 * Every chapter by its public address. An online title has them in its own list; a downloaded one that is opened from
	 * the device has the online title it was made from, with the addresses its chapters had.
	 */
	private suspend fun buildLinkMatcher(): ChapterLinkMatcher? = withContext(Dispatchers.IO) {
		try {
			val manga = mangaState.value
			val remote: Manga?
			val list: List<MangaChapter>
			if (manga == null) {
				remote = null
				list = emptyList()
			} else if (!manga.isLocal) {
				remote = manga
				list = details.value?.remoteChapters ?: manga.chapters.orEmpty()
			} else {
				remote = localMangaRepository.getRemoteManga(manga)
				list = remote?.chapters.orEmpty()
			}
			if (remote == null || list.isEmpty()) {
				null
			} else {
				val repository = repositoryFactory.create(remote.source)
				ChapterLinkMatcher(list.map { it.id to ChapterAddress.publicUrl(remote, repository, it) })
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
			null
		}
	}

	fun openChapter(
		index: Int,
		anchor: String? = null,
		fromEnd: Boolean = false,
		page: Int = 0,
		scroll: Int = 0,
		mark: TextMark? = null,
	) {
		val list = chapters
		val chapter = list.getOrNull(index) ?: return
		// What was read of the chapter being left is written first, before the position of the new one replaces it
		flush()
		latest = null
		pending = null
		request.value = ChapterRequest(++serial, index, chapter, list.size, page, scroll, anchor, fromEnd, mark)
		bookmarkPlace.value = chapter.id to page
		savedStateHandle[ReaderIntent.EXTRA_STATE] = ReaderState(chapter.id, page, scroll)
	}

	/** Opens the chapter a bookmark is in at the block and the character it holds. */
	fun openBookmark(bookmark: Bookmark) {
		val index = chapters.indexOfFirst { it.id == bookmark.chapterId }
		if (index >= 0) {
			openChapter(index, page = bookmark.page, scroll = bookmark.scroll)
		}
	}

	/** Opens a chapter at a place found by a search, and marks it. */
	fun openMatch(chapterIndex: Int, mark: TextMark) {
		openChapter(chapterIndex, page = mark.startBlock, scroll = mark.startOffset, mark = mark)
	}

	/** Opens the chapter a highlight is in, at the highlight, which is marked for a moment. */
	fun openHighlight(highlight: TextHighlight) {
		val index = chapters.indexOfFirst { it.id == highlight.chapterId }
		if (index >= 0) {
			val mark = TextMark(highlight.startBlock, highlight.startOffset, highlight.endBlock, highlight.endOffset)
			openChapter(index, page = highlight.startBlock, scroll = highlight.startOffset, mark = mark)
		}
	}

	/**
	 * Looks for [query] in every chapter whose text is on the device; chapters of an online title that were never opened
	 * are left out, as a search never fetches anything.
	 */
	suspend fun search(query: String): BookSearchOutcome = searcher.search(chapters, query)

	/** Keeps a highlight of the selection the page reported; the same for a note, which is a highlight with words. */
	fun addHighlight(draft: TextHighlightDraft) {
		val manga = mangaState.value ?: return
		viewModelScope.launch(Dispatchers.Default) {
			try {
				highlightsRepository.add(manga, draft, Instant.now().toEpochMilli())
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
				errorEvent.call(e)
			}
		}
	}

	fun setHighlightColor(id: Long, color: Int) = changeHighlight { highlightsRepository.setColor(id, color) }

	fun setHighlightNote(id: Long, note: String?) = changeHighlight { highlightsRepository.setNote(id, note) }

	fun deleteHighlight(id: Long) = changeHighlight { highlightsRepository.delete(id) }

	private fun changeHighlight(change: suspend () -> Unit) {
		viewModelScope.launch(Dispatchers.Default) {
			try {
				change()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
				errorEvent.call(e)
			}
		}
	}

	/** The bookmarks of this title, newest first. */
	suspend fun loadBookmarks(): List<Bookmark> {
		val manga = mangaState.value ?: return emptyList()
		val all = bookmarksRepository.observeBookmarks(manga).first()
		return TextBookmarks.newestFirst(all) { it.createdAt }
	}

	fun removeBookmark(bookmark: Bookmark) {
		viewModelScope.launch(Dispatchers.Default) {
			try {
				bookmarksRepository.removeBookmark(bookmark.manga.id, bookmark.chapterId, bookmark.page)
				onShowToast.call(R.string.bookmark_removed)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
				errorEvent.call(e)
			}
		}
	}

	/**
	 * Adds a bookmark at the top of the screen, or takes it away if the block there already has one. Like the image
	 * reader's, it is the reader's own act and is kept in incognito mode too.
	 */
	fun toggleBookmark() {
		val current = request.value ?: return
		val manga = mangaState.value ?: return
		val state = startPosition(current)
		val count = blockCount
		viewModelScope.launch(Dispatchers.Default) {
			try {
				val existing = bookmarksRepository.observeBookmark(manga, state.chapterId, state.page).first()
				if (existing != null) {
					bookmarksRepository.removeBookmark(manga.id, state.chapterId, state.page)
					onShowToast.call(R.string.bookmark_removed)
				} else {
					val cover = manga.largeCoverUrl.ifNullOrEmpty { manga.coverUrl }.orEmpty()
					bookmarksRepository.addBookmark(
						Bookmark(
							manga = manga,
							pageId = TextBookmarks.pageId(state.chapterId, state.page),
							chapterId = state.chapterId,
							page = state.page,
							scroll = state.scroll,
							imageUrl = cover,
							createdAt = Instant.now(),
							percent = TextProgress.percent(current.index, current.chaptersCount, state.page, count),
						),
					)
					onShowToast.call(R.string.bookmark_added)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
				errorEvent.call(e)
			}
		}
	}

	// ---- the reader's own font ----------------------------------------------------------------------------------------

	fun fontFile(): File = CustomFont.file(context.filesDir)

	/**
	 * Takes the file at [uri] as the reader's font, if it is one, and chooses it. On a refusal nothing changes and the
	 * toast says why.
	 */
	fun installFont(uri: Uri) {
		viewModelScope.launch(Dispatchers.IO) {
			val verdict = try {
				context.contentResolver.openInputStream(uri)?.use { CustomFont.install(it, context.filesDir) }
					?: FontCheck.UNREADABLE
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
				FontCheck.UNREADABLE
			}
			when (verdict) {
				FontCheck.OK -> {
					val name = displayName(uri)
					fontVersion.value = CustomFont.version(fontFile())
					updateSettings { it.copy(font = TextFont.CUSTOM, customFontName = name) }
				}

				FontCheck.TOO_BIG -> onShowToast.call(R.string.text_reader_font_too_big)
				FontCheck.NOT_A_FONT -> onShowToast.call(R.string.text_reader_font_invalid)
				FontCheck.UNREADABLE -> onShowToast.call(R.string.text_reader_font_unreadable)
			}
		}
	}

	private fun displayName(uri: Uri): String {
		val fromProvider = try {
			context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
				if (it.moveToFirst()) it.getString(0) else null
			}
		} catch (e: Exception) {
			e.printStackTraceDebug()
			null
		}
		return (fromProvider ?: uri.lastPathSegment)?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_FONT_NAME_LENGTH)
			?: "font"
	}

	/** Where the text of [chapter] comes from: an entry of a file of the device, or the site. Reads files, so not for the main thread. */
	suspend fun resolveLocation(chapter: MangaChapter): ChapterLocation = withContext(Dispatchers.IO) {
		val stored = if (chapter.source == LocalMangaSource) chapter else findDownloaded(chapter.id) ?: chapter
		ChapterLocations.decide(stored.url, stored.source == LocalMangaSource) {
			repositoryFactory.create(LocalMangaSource).getPages(stored).map { it.url }
		}
	}

	/**
	 * The downloaded copy of a chapter of an online title, if there is one. The chapter list cannot be trusted for
	 * this: the first one the details give is the stored list of the site's chapters, before the copy on the device
	 * has been looked for, and the first chapter is opened from it. So the device is asked once, and its answer kept.
	 */
	private suspend fun findDownloaded(chapterId: Long): MangaChapter? {
		chapters.firstOrNull { it.id == chapterId && it.source == LocalMangaSource }?.let { return it }
		val manga = mangaState.value?.takeUnless { it.isLocal } ?: return null
		val known = downloaded ?: runCatchingCancellable {
			localMangaRepository.findSavedManga(manga, withDetails = true)?.manga?.chapters.orEmpty()
				.associateBy { it.id }
		}.onFailure {
			it.printStackTraceDebug()
		}.getOrNull()?.also { downloaded = it } // a failure is not remembered: the next chapter asks again
		return known?.get(chapterId)
	}

	/** The prepared text of a chapter of a remote source, from the disk cache if it was read before. */
	suspend fun loadRemoteChapter(chapter: MangaChapter): PreparedChapter {
		val manga = requireNotNull(mangaState.value) { "No title yet" }
		return remoteChapterLoader.load(manga, chapter)
	}

	/** Loads a remote chapter directly into native blocks (no WebView HTML assembly). */
	suspend fun loadNativeRemoteChapter(chapter: MangaChapter): NativeChapter {
		val manga = requireNotNull(mangaState.value) { "No title yet" }
		return remoteChapterLoader.loadNative(manga, chapter)
	}

	/** Reads the chapter after [index] ahead of time, text only, so that turning to it is quick. Fails silently. */
	fun prefetchAfter(index: Int) {
		val manga = mangaState.value ?: return
		val next = chapters.getOrNull(index + 1) ?: return
		// A downloaded chapter is read from the device; there is nothing to fetch
		if (next.source == LocalMangaSource || downloaded?.containsKey(next.id) == true) {
			return
		}
		prefetchJob?.cancel()
		prefetchJob = viewModelScope.launch(Dispatchers.Default) {
			try {
				remoteChapterLoader.prefetch(manga, next)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				e.printStackTraceDebug()
			}
		}
	}

	fun openNext() {
		openChapter((request.value?.index ?: return) + 1)
	}

	fun openPrevious(atEnd: Boolean = false) {
		openChapter((request.value?.index ?: return) - 1, fromEnd = atEnd)
	}

	/** The chapter a link of the book leads to, if the book has one for that document. */
	fun findChapterByEntry(entryPath: String): Int {
		return chapters.indexOfFirst { BookPaths.parseChapterUrl(it.url)?.entryPath == entryPath }
	}

	/** What the script reports as the place at the top of the screen. Must be called on the main thread. */
	fun onPosition(block: Int, offset: Int, atEnd: Boolean, learnSpeed: Boolean = true) {
		val current = request.value ?: return
		val position = TextProgress.position(block, offset, atEnd, blockCount)
		trackReading(current, position, atEnd, learnSpeed)
		val state = ReaderState(current.chapter.id, position.page, position.scroll)
		latest = state
		latestSerial = current.serial
		bookmarkPlace.value = state.chapterId to state.page
		savedStateHandle[ReaderIntent.EXTRA_STATE] = state
		val percent = TextProgress.percent(current.index, current.chaptersCount, position.page, blockCount)
		pending = Pending(state, percent)
		if (saveJob?.isActive != true) {
			// One write now and then, not one for every scroll event
			saveJob = viewModelScope.launch {
				delay(SAVE_INTERVAL_MS)
				flush()
			}
		}
	}

	/** Works out how much of the chapter is behind the reader, learns from how fast that went, and shows what is left. */
	private fun trackReading(current: ChapterRequest, position: TextPosition, atEnd: Boolean, learnSpeed: Boolean) {
		val lengths = blockLengths
		val chars = when {
			chapterLength <= 0 -> 0
			atEnd -> chapterLength
			position.page in lengths.indices ->
				blockStarts[position.page] + position.scroll.coerceIn(0, lengths[position.page])

			else -> 0
		}
		charsRead = chars
		if (learnSpeed && chapterLength > 0) {
			paceTracker.onPosition(current.chapter.id, chars, SystemClock.elapsedRealtime(), onScreen)?.let { sample ->
				val cjk = isCjkBook()
				val known = settings.getTextReadingSpeed(cjk) ?: ReadingTime.defaultSpeed(cjk)
				settings.setTextReadingSpeed(cjk, ReadingTime.smooth(known, sample))
			}
		} else {
			paceTracker.reset()
		}
		refreshTimeLeft()
	}

	/** Writes the last known place to the history now, unless reading incognito. */
	fun flush() {
		recordBookStats()
		val toSave = pending ?: return
		pending = null
		val manga = mangaState.value ?: return
		// Not known yet counts as incognito: a book must not slip into the history while the choice is still open
		if (isIncognito.value != false) {
			return
		}
		historyUpdateUseCase.invokeAsync(manga, toSave.state, toSave.percent)
	}

	private fun recordBookStats() {
		if (!onScreen || isIncognito.value != false) return
		val mangaId = mangaState.value?.id ?: return
		val current = latest ?: return
		// Map ~1500 characters (~250 words) to 1 virtual book page for consistent Stats/Wrap counts
		val virtualPage = (charsRead / 1500).coerceAtLeast(0)
		statsCollector.onStateChanged(mangaId, current.copy(page = virtualPage))
	}

	private fun load() {
		launchLoadingJob(Dispatchers.Default) {
			try {
				collectDetails()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				// The details refresh from the site failing (offline, say) after a chapter is already open is no
				// reason to interrupt the reading; a chapter that does need the site says so when it is opened
				if (request.value == null) {
					throw e
				}
				e.printStackTraceDebug()
			}
		}
	}

	private suspend fun collectDetails() {
		detailsLoadUseCase(intent, force = false).collect { loaded ->
			// The book's own settings come before the first chapter, so that it is not shown with the others first
			loadBookSettings(loaded.id)
			linkMatcher = null
			linkMatcherBuilt = false
			details.value = loaded
			val manga = loaded.toManga()
			mangaState.value = manga
			if (!manga.isLocal) {
				// DetailsLoadUseCase already resolved localManga; reuse it instead of scanning local storage again
				downloaded = loaded.local?.manga?.chapters.orEmpty().associateBy { it.id }
			}
			if (request.value == null && loaded.allChapters.isNotEmpty()) {
				val start = startState(loaded.toManga(), loaded.allChapters) ?: return@collect
				val index = loaded.allChapters.indexOfFirst { it.id == start.chapterId }
				if (index >= 0) {
					bookmarkPlace.value = loaded.allChapters[index].id to start.page
					request.value = ChapterRequest(
						serial = ++serial,
						index = index,
						chapter = loaded.allChapters[index],
						chaptersCount = loaded.allChapters.size,
						page = start.page,
						scroll = start.scroll,
						anchor = null,
					)
				}
			}
		}
	}

	private suspend fun startState(manga: Manga, list: List<MangaChapter>): ReaderState? {
		val requested: ReaderState? = savedStateHandle[ReaderIntent.EXTRA_STATE]
		if (requested != null && list.any { it.id == requested.chapterId }) {
			return requested
		}
		val history = try {
			historyRepository.getOne(manga)
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
			null
		}
		if (history != null && list.any { it.id == history.chapterId }) {
			return ReaderState(history)
		}
		return ReaderState(list.first().id, 0, 0)
	}

	private fun initIncognitoMode() {
		if (isIncognito.value != null) {
			return
		}
		launchJob(Dispatchers.Default) {
			interactor.observeIncognitoMode(manga).collect {
				// The question of the image reader cannot be asked here; not leaving a trace is the safe answer
				isIncognito.value = when (it) {
					TriStateOption.ENABLED, TriStateOption.ASK -> true
					TriStateOption.DISABLED -> false
				}
			}
		}
	}

	override fun onCleared() {
		flush()
		super.onCleared()
	}

	private companion object {

		/** How many chapters after the one on screen are counted exactly for the time left. */
		const val MEASURE_AHEAD = 40
		const val MEASURE_DELAY_MS = 1500L
	}
}
