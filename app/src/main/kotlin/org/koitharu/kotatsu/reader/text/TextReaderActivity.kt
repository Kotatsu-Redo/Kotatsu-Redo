package org.koitharu.kotatsu.reader.text

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.Fade
import androidx.transition.Slide
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.model.getLocale
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.ui.BaseFullscreenActivity
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.isNetworkError
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.ActivityTextReaderBinding
import org.koitharu.kotatsu.databinding.ItemTextSearchResultBinding
import org.koitharu.kotatsu.databinding.ItemTextVoiceBinding
import org.koitharu.kotatsu.databinding.SheetTextVoiceBinding
import org.koitharu.kotatsu.local.data.input.epub.EpubPackage
import org.koitharu.kotatsu.local.data.input.epub.ZipFileEntries
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.reader.domain.pace.AutoscrollPace
import org.koitharu.kotatsu.reader.domain.pace.PaceEstimator
import org.koitharu.kotatsu.reader.domain.pace.PaceReading
import org.koitharu.kotatsu.reader.text.highlight.HighlightPalette
import org.koitharu.kotatsu.reader.text.highlight.TextHighlight
import org.koitharu.kotatsu.reader.text.highlight.TextHighlightDraft
import org.koitharu.kotatsu.reader.ui.pager.ReaderUiState
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Native book & novel reader backed by [RecyclerView] (Scroll mode) and [ViewPager2] (Paged mode)
 * with zero WebView usage. Supports Ruby furigana spans, typography controls, Kindle-style footer,
 * chapter scrubber, left-edge brightness gesture, page-turn animations, seamless chapter pull,
 * instant Define/Translate, highlights/notes, footnotes, autoscroll, and background MediaSession TTS.
 */
@AndroidEntryPoint
class TextReaderActivity : BaseFullscreenActivity<ActivityTextReaderBinding>(), NativeTextView.Callbacks {

	private val viewModel: TextReaderViewModel by viewModels()

	@Inject
	lateinit var imageFetcher: RemoteImageFetcher

	@Inject
	@BaseHttpClient
	lateinit var httpClient: OkHttpClient

	@Inject
	lateinit var settings: org.koitharu.kotatsu.core.prefs.AppSettings

	private lateinit var imageLoader: NativeImageLoader
	private lateinit var scrollAdapter: NativeScrollAdapter
	private lateinit var pageAdapter: NativePageAdapter
	private lateinit var scrollLayoutManager: LinearLayoutManager

	private var archive: ZipFile? = null
	private var archivePath: String? = null

	private var loadJob: Job? = null
	private var paginateJob: Job? = null
	private var reportJob: Job? = null
	private var markClearJob: Job? = null

	@Volatile
	private var shown: ChapterRequest? = null

	@Volatile
	private var shownLocation: ChapterLocation? = null

	@Volatile
	private var shownChapter: NativeChapter? = null

	@Volatile
	private var shownInfo: TextBookInfo? = null
	private val infoCache = ConcurrentHashMap<String, TextBookInfo>()

	private var isPageReady = false
	private var isUiVisible = false
	private var insetTopPx = 0
	private var insetBottomPx = 0
	private var currentStyle: NativeRenderStyle? = null
	private var cachedCustomFontVersion: Long? = null
	private var cachedCustomTypeface: Typeface? = null

	private var currentPages: List<NativePage> = emptyList()
	private var activeMark: TextMark? = null
	private var speakingBlock: Int = -1
	private var speakingRange: IntRange? = null
	private var isScrubbing = false

	// Seamless overscroll pull state (Scroll mode)
	private var pullStartY = 0f
	private var pullEdge = 0 // -1 top (prev), +1 bottom (next)
	private var pullAccumPx = 0f

	// Left-edge brightness swipe state
	private var brightnessActive = false
	private var brightnessStartX = 0f
	private var brightnessStartY = 0f
	private var brightnessStartVal = 0.5f
	private var touchSlopPx = 16

	/** What the bar at the bottom is for; autoscroll and reading aloud never run together. */
	private enum class Tool { NONE, AUTOSCROLL, SPEECH }

	private var tool = Tool.NONE

	/** The language the player's voice chip was last filled in for; see [updateVoiceChip]. */
	private var voiceChipTag: String? = null
	private var isToolsCollapsed = false
	private var speechStandby = false
	private var pausedViewportBlock = -1
	private var continueSpeech = false
	private var sleepState: SleepTimerState? = null
	private var sleepJob: Job? = null
	private var defaultTtsBgTint: ColorStateList? = null
	private var defaultTtsIconTint: ColorStateList? = null

	// Inline top search bar state
	private var isSearchOpen = false
	private var searchJob: Job? = null
	private var searchToken = 0
	private var searchHits: List<BookSearchHit> = emptyList()
	private var searchHitIndex = -1
	private var searchAdapter: RecyclerView.Adapter<*>? = null
	private var imeBottomPx = 0
	private val searchBackCallback = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() {
			closeInlineSearch()
		}
	}

	// Smooth Choreographer-driven autoscroll + dedicated book reading pace (separate from webtoon pace)
	private lateinit var bookPaceEstimator: PaceEstimator
	private var bookPaceSavedRevision = 0
	private var autoscrollActive = false
	private var autoscrollTouching = false
	private var autoscrollResumeAtMs = 0L
	private var autoscrollLastFrameNs = 0L
	private var autoscrollPixelAccum = 0f

	private val autoscrollFrameCallback = object : Choreographer.FrameCallback {
		override fun doFrame(frameTimeNanos: Long) {
			if (!autoscrollActive || !hasViewBinding()) return
			val nowMs = SystemClock.elapsedRealtime()
			if (autoscrollLastFrameNs == 0L) {
				autoscrollLastFrameNs = frameTimeNanos
			}
			val dtSec = ((frameTimeNanos - autoscrollLastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
			autoscrollLastFrameNs = frameTimeNanos
			if (!autoscrollTouching && nowMs >= autoscrollResumeAtMs) {
				val pxPerSec = currentBookAutoscrollPxPerSec()
				autoscrollPixelAccum += pxPerSec * dtSec
				val dy = autoscrollPixelAccum.toInt()
				if (dy > 0) {
					autoscrollPixelAccum -= dy
					if (!viewBinding.recyclerView.canScrollVertically(1)) {
						onAutoscrollEnded()
						return
					}
					viewBinding.recyclerView.scrollBy(0, dy)
				}
			}
			Choreographer.getInstance().postFrameCallback(this)
		}
	}

	private val speechCallback = object : TextSpeechService.Callback {
		override fun onChapterSpoken() = runOnUiThread {
			if (!isFinishing && hasViewBinding()) {
				handleChapterSpoken()
			}
		}

		override fun onSpeechError(unavailable: Boolean) = runOnUiThread {
			if (!isFinishing && hasViewBinding()) {
				stopTools()
				val msg = if (unavailable) R.string.text_reader_tts_unavailable else R.string.text_reader_tts_no_voice
				Snackbar.make(viewBinding.root, msg, Snackbar.LENGTH_LONG).show()
			}
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityTextReaderBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		// Always let hardware volume buttons adjust media volume in the book reader (never turn pages).
		volumeControlStream = AudioManager.STREAM_MUSIC
		touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop
		bookPaceEstimator = PaceEstimator(webtoonWindows = viewModel.loadBookPace(), pagedStays = emptyList())
		bookPaceSavedRevision = bookPaceEstimator.revision
		viewBinding.infoBar.drawBackground = false
		viewBinding.infoBar.isTimeVisible = true
		setUiVisible(false)

		imageLoader = NativeImageLoader(imageFetcher, ::openArchive)
		setUpReaderViews()
		setUpTools()
		setUpTtsButton()
		setUpInlineSearch()
		setUpScrubber()
		onBackPressedDispatcher.addCallback(this, searchBackCallback)

		TextSpeechService.callback = speechCallback
		TextSpeechService.state.observe(this) { state -> onSpeechServiceState(state) }

		viewModel.chapterRequest.observe(this) { request ->
			if (request != null) {
				showChapter(request)
			}
		}
		viewModel.manga.observe(this) { supportActionBar?.title = it?.title }
		viewModel.textSettings.observe(this) { applyStyle() }
		viewModel.customFontVersion.observe(this) { applyStyle() }
		viewModel.isBookmarked.observe(this) { invalidateOptionsMenu() }
		viewModel.timeLeft.observe(this) {
			showTimeLeft()
			updateInfoBar()
		}
		viewModel.highlights.observe(this) { refreshHighlights() }
		viewModel.onShowToast.observeEvent(this) { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
		viewModel.isLoading.observe(this) { viewBinding.progressBar.isVisible = it && shown == null }
		viewModel.onError.observeEvent(this) { showError(it) }
		if (viewModel.isKeepScreenOn) {
			window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		}
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menuInflater.inflate(R.menu.opt_text_reader, menu)
		return true
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		menu.findItem(R.id.action_bookmark)?.apply {
			val added = viewModel.isBookmarked.value
			setIcon(if (added) R.drawable.ic_bookmark_added else R.drawable.ic_bookmark)
			setTitle(if (added) R.string.bookmark_remove else R.string.bookmark_add)
		}
		menu.findItem(R.id.action_autoscroll)?.apply {
			isVisible = viewModel.textSettings.value.flow == TextFlow.SCROLL
			isCheckable = true
			isChecked = tool == Tool.AUTOSCROLL
		}
		val ttsSupported = SupertonicModelManager.isSupportedOnDevice()
		menu.findItem(R.id.action_read_aloud)?.apply {
			isVisible = ttsSupported
			isCheckable = true
			isChecked = tool == Tool.SPEECH
		}
		menu.findItem(R.id.action_tts_button)?.apply {
			isVisible = ttsSupported
			setTitle(
				if (viewModel.textSettings.value.showTtsButton) {
					R.string.text_reader_tts_button_hide
				} else {
					R.string.text_reader_tts_button_show
				},
			)
		}
		return super.onPrepareOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
		R.id.action_autoscroll -> {
			if (tool == Tool.AUTOSCROLL) stopTools() else startAutoscroll()
			true
		}

		R.id.action_read_aloud -> {
			if (tool == Tool.SPEECH) stopTools() else startSpeech()
			true
		}

		R.id.action_tts_button -> {
			viewModel.updateSettings { it.copy(showTtsButton = !it.showTtsButton) }
			updateTtsButton()
			true
		}

		R.id.action_contents -> {
			showContents()
			true
		}

		R.id.action_search -> {
			openInlineSearch()
			true
		}

		R.id.action_highlights -> {
			showHighlights()
			true
		}

		R.id.action_bookmark -> {
			viewModel.toggleBookmark()
			true
		}

		R.id.action_bookmarks -> {
			showBookmarks()
			true
		}

		R.id.action_text_settings -> {
			TextReaderSettingsSheet().show(supportFragmentManager, "text_settings")
			true
		}

		else -> super.onOptionsItemSelected(item)
	}

	override fun onStart() {
		super.onStart()
		viewModel.setOnScreen(true)
		if (TextSpeechService.state.value.isRunning && tool != Tool.SPEECH) {
			showTools(Tool.SPEECH)
		}
	}

	override fun onResume() {
		super.onResume()
		syncBookPaceClock()
	}

	override fun onPause() {
		super.onPause()
		syncBookPaceClock(forceStop = true)
		persistBookPace()
		viewModel.flush()
		if (isFinishing) {
			stopTools()
		}
	}

	override fun onStop() {
		viewModel.setOnScreen(false)
		syncBookPaceClock(forceStop = true)
		persistBookPace()
		// Only stop autoscroll when backgrounded; Read Aloud keeps playing in TextSpeechService with screen off!
		if (tool == Tool.AUTOSCROLL) {
			stopAutoscrollOnly()
		}
		super.onStop()
	}

	override fun onDestroy() {
		if (isFinishing) {
			stopTools()
		} else {
			stopAutoscrollOnly()
		}
		if (TextSpeechService.callback === speechCallback) {
			TextSpeechService.callback = null
		}
		if (isFinishing) {
			clearSleepTimer()
		}
		loadJob?.cancel()
		paginateJob?.cancel()
		reportJob?.cancel()
		markClearJob?.cancel()
		searchJob?.cancel()
		if (::imageLoader.isInitialized) {
			imageLoader.clear()
		}
		runCatching { archive?.close() }
		archive = null
		super.onDestroy()
	}

	override fun dispatchNavigateUp() = finishAfterTransition()

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
		val visibleBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbarTop.updatePadding(top = bars.top, left = bars.left, right = bars.right)
		viewBinding.infoBar.updatePadding(top = visibleBars.top)
		val density = resources.displayMetrics.density
		val bottomCardMargin = bars.bottom + (16 * density).toInt()
		val sideMargin = (12 * density).toInt()
		// Side navigation bars (landscape) must not cover the player; on wide screens it stays a card, not a strip
		val maxCardWidth = (PLAYER_MAX_WIDTH_DP * density).toInt()
		val roomForCard = resources.displayMetrics.widthPixels - bars.left - bars.right - sideMargin * 2
		viewBinding.cardTools.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			width = if (roomForCard > maxCardWidth) maxCardWidth else ViewGroup.LayoutParams.MATCH_PARENT
			bottomMargin = bottomCardMargin
			leftMargin = bars.left + sideMargin
			rightMargin = bars.right + sideMargin
		}
		val isRtl = v.layoutDirection == View.LAYOUT_DIRECTION_RTL
		viewBinding.buttonTts.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			bottomMargin = bottomCardMargin
			marginEnd = (if (isRtl) bars.left else bars.right) + (16 * density).toInt()
		}
		val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
		if (ime != imeBottomPx) {
			imeBottomPx = ime
			resetSearchListHeight()
		}
		viewBinding.scrubberBar.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			bottomMargin = bars.bottom
			leftMargin = bars.left
			rightMargin = bars.right
		}
		if (bars.top != insetTopPx || bars.bottom != insetBottomPx) {
			insetTopPx = bars.top
			insetBottomPx = bars.bottom
			applyStyle()
		}
		return insets
	}

	override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
		if (handleBrightnessGesture(ev)) {
			return true
		}
		return super.dispatchTouchEvent(ev)
	}

	private fun handleBrightnessGesture(ev: MotionEvent): Boolean {
		if (isUiVisible || isScrubbing) {
			brightnessActive = false
			return false
		}
		val edgeWidth = resources.displayMetrics.widthPixels * 0.12f
		when (ev.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				brightnessActive = false
				brightnessStartX = ev.x
				brightnessStartY = ev.y
				if (ev.x <= edgeWidth) {
					val cur = window.attributes.screenBrightness
					brightnessStartVal = if (cur >= 0f) cur else currentSystemBrightness()
				}
			}

			MotionEvent.ACTION_MOVE -> {
				if (brightnessStartX <= edgeWidth && ev.pointerCount == 1) {
					val dx = abs(ev.x - brightnessStartX)
					val dy = brightnessStartY - ev.y
					if (!brightnessActive && abs(dy) > touchSlopPx * 1.5f && abs(dy) > dx * 1.6f) {
						brightnessActive = true
					}
					if (brightnessActive) {
						val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1).toFloat()
						val delta = dy / (screenH * 0.55f)
						val next = (brightnessStartVal + delta).coerceIn(0.05f, 1f)
						window.attributes = window.attributes.apply { screenBrightness = next }
						showBrightnessBadge((next * 100f).roundToInt())
						return true
					}
				}
			}

			MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
				if (brightnessActive) {
					brightnessActive = false
					return true
				}
			}
		}
		return false
	}

	private fun currentSystemBrightness(): Float = runCatching {
		Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
	}.getOrDefault(0.5f).coerceIn(0.05f, 1f)

	private fun showBrightnessBadge(percent: Int) {
		if (!hasViewBinding()) return
		viewBinding.toastView.showTemporary(getString(R.string.text_reader_brightness, percent), 900L)
	}

	// ---- dedicated book reading pace (separate from webtoon pace) ----------------------------------------------------

	private fun bookPaceReading(): PaceReading = AutoscrollPace.reading(
		value = bookPaceEstimator.webtoonRate,
		isReady = bookPaceEstimator.isWebtoonReady,
		count = bookPaceEstimator.webtoonData.size,
		need = PaceEstimator.READY_WINDOWS,
	)

	private fun currentBookAutoscrollPxPerSec(): Float {
		val density = resources.displayMetrics.density
		val manualPxPerSec = TextAutoscroll.dpPerSecond(viewModel.textSettings.value.autoscrollSpeed) * density
		if (!viewModel.isAutoscrollPaced.value) {
			return manualPxPerSec
		}
		val rate = bookPaceReading().value ?: return manualPxPerSec
		val minPxPerSec = TextAutoscroll.MIN_DP_PER_SECOND * density
		val maxPxPerSec = TextAutoscroll.MAX_DP_PER_SECOND * density
		return AutoscrollPace.webtoonVelocity(rate, viewBinding.recyclerView.width, minPxPerSec, maxPxPerSec)
			?: manualPxPerSec
	}

	private fun syncBookPaceClock(forceStop: Boolean = false) {
		if (!::bookPaceEstimator.isInitialized) return
		val running = !forceStop &&
			isPageReady &&
			!isUiVisible &&
			!isSearchOpen &&
			!autoscrollActive &&
			viewModel.textSettings.value.flow == TextFlow.SCROLL &&
			viewModel.isIncognito.value != true &&
			lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
		bookPaceEstimator.setClockRunning(running, SystemClock.elapsedRealtime())
	}

	private fun persistBookPace() {
		if (!::bookPaceEstimator.isInitialized) return
		if (bookPaceEstimator.revision != bookPaceSavedRevision) {
			bookPaceSavedRevision = bookPaceEstimator.revision
			viewModel.saveBookPace(bookPaceEstimator.webtoonData)
		}
	}

	private fun updateAutoscrollPaceUi() {
		if (!hasViewBinding()) return
		val isAutoscroll = tool == Tool.AUTOSCROLL
		viewBinding.layoutAutoscrollPace.isVisible = isAutoscroll
		if (!isAutoscroll) return
		val paced = viewModel.isAutoscrollPaced.value
		if (viewBinding.switchAutoscrollPace.isChecked != paced) {
			viewBinding.switchAutoscrollPace.isChecked = paced
		}
		val reading = bookPaceReading()
		viewBinding.sliderSpeed.isEnabled = !(paced && reading.isReady)
		if (paced) {
			viewBinding.labelAutoscrollPace.isVisible = true
			viewBinding.labelAutoscrollPace.text = if (reading.isReady) {
				getString(R.string.text_reader_autoscroll_pace_following)
			} else {
				getString(R.string.text_reader_autoscroll_pace_learning, reading.have, reading.need)
			}
		} else {
			viewBinding.labelAutoscrollPace.isVisible = false
		}
		showToolLabel()
	}

	// ---- native RecyclerView + ViewPager2 setup ----------------------------------------------------------------------

	private fun setUpReaderViews() {
		scrollLayoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)
		scrollAdapter = NativeScrollAdapter(
			scope = lifecycleScope,
			imageLoader = imageLoader,
			textCallbacks = this,
			onLinkClick = ::onNativeLinkClicked,
			onHighlightClick = ::onHighlightTapped,
			onPrevChapter = { viewModel.openPrevious() },
			onNextChapter = { viewModel.openNext() },
		)
		viewBinding.recyclerView.apply {
			layoutManager = scrollLayoutManager
			adapter = scrollAdapter
			itemAnimator = null
			setHasFixedSize(false)
			addOnScrollListener(object : RecyclerView.OnScrollListener() {
				override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
					if (isPageReady && viewModel.textSettings.value.flow == TextFlow.SCROLL) {
						if (dy != 0 && !autoscrollActive && recyclerView.width > 0) {
							syncBookPaceClock()
							bookPaceEstimator.onScroll(
								nowMs = SystemClock.elapsedRealtime(),
								deltaWidths = dy.toDouble() / recyclerView.width,
								viewportWidths = recyclerView.height.toDouble() / recyclerView.width,
							)
						}
						scheduleReport()
						updateInfoBar()
						updateScrubberUI()
					}
				}
			})
			addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
				override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
					when (e.actionMasked) {
						MotionEvent.ACTION_DOWN -> {
							autoscrollTouching = true
							pullStartY = e.y
							pullAccumPx = 0f
							pullEdge = when {
								!rv.canScrollVertically(1) -> 1
								!rv.canScrollVertically(-1) -> -1
								else -> 0
							}
						}

						MotionEvent.ACTION_MOVE -> {
							if (pullEdge != 0 && viewModel.textSettings.value.seamlessChapters) {
								val dy = e.y - pullStartY
								if (pullEdge == 1 && dy < 0f && !rv.canScrollVertically(1)) {
									pullAccumPx = -dy
								} else if (pullEdge == -1 && dy > 0f && !rv.canScrollVertically(-1)) {
									pullAccumPx = dy
								} else {
									pullEdge = 0
									pullAccumPx = 0f
								}
							}
						}

						MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
							if (autoscrollTouching) {
								autoscrollTouching = false
								autoscrollResumeAtMs = SystemClock.elapsedRealtime() + 2000L
							}
							val thresholdPx = 64f * resources.displayMetrics.density
							if (e.actionMasked == MotionEvent.ACTION_UP &&
								viewModel.textSettings.value.seamlessChapters &&
								pullAccumPx >= thresholdPx
							) {
								val req = shown
								if (pullEdge == 1 && req != null && req.index < req.chaptersCount - 1) {
									viewModel.openNext()
								} else if (pullEdge == -1 && req != null && req.index > 0) {
									viewModel.openPrevious(atEnd = true)
								}
							}
							pullEdge = 0
							pullAccumPx = 0f
						}
					}
					return false
				}
			})
		}

		pageAdapter = NativePageAdapter(
			scope = lifecycleScope,
			imageLoader = imageLoader,
			textCallbacks = this,
			onLinkClick = ::onNativeLinkClicked,
			onHighlightClick = ::onHighlightTapped,
		)
		viewBinding.pagerView.apply {
			adapter = pageAdapter
			offscreenPageLimit = 1
			registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
				override fun onPageSelected(position: Int) {
					if (isPageReady && viewModel.textSettings.value.flow == TextFlow.PAGES) {
						reportCurrentPosition()
						updateInfoBar()
						updateScrubberUI()
					}
				}
			})
			addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
				if (viewModel.textSettings.value.flow == TextFlow.PAGES &&
					(r - l != oldR - oldL || b - t != oldB - oldT) &&
					shownChapter != null
				) {
					repaginateKeepingPosition()
				}
			}
		}
	}

	private fun setUpScrubber() {
		viewBinding.buttonPrevChapter.setOnClickListener { viewModel.openPrevious() }
		viewBinding.buttonNextChapter.setOnClickListener { viewModel.openNext() }
		viewBinding.buttonOptions.setOnClickListener {
			TextReaderSettingsSheet().show(supportFragmentManager, "text_settings")
		}
		viewBinding.sliderScrubber.setLabelFormatter { value ->
			if (viewModel.textSettings.value.flow == TextFlow.PAGES) {
				val count = currentPages.size.coerceAtLeast(1)
				"${value.roundToInt() + 1} / $count"
			} else {
				"${value.roundToInt()}%"
			}
		}
		viewBinding.sliderScrubber.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
			override fun onStartTrackingTouch(slider: Slider) {
				isScrubbing = true
			}

			override fun onStopTrackingTouch(slider: Slider) {
				isScrubbing = false
				applyScrubValue(slider.value)
			}
		})
		viewBinding.sliderScrubber.addOnChangeListener { _, value, fromUser ->
			if (!fromUser) return@addOnChangeListener
			applyScrubValue(value)
		}
	}

	private fun applyScrubValue(sliderValue: Float) {
		val chapter = shownChapter ?: return
		if (viewModel.textSettings.value.flow == TextFlow.PAGES) {
			val last = (currentPages.lastIndex).coerceAtLeast(0)
			val targetPage = sliderValue.roundToInt().coerceIn(0, last)
			viewBinding.pagerView.setCurrentItem(targetPage, false)
		} else {
			val ratio = (sliderValue / 100f).coerceIn(0f, 1f)
			val last = (chapter.blocks.lastIndex).coerceAtLeast(0)
			val targetBlock = (ratio * last).roundToInt().coerceIn(0, last)
			val adapterPos = scrollAdapter.blockIndexToAdapterPosition(targetBlock)
			scrollLayoutManager.scrollToPositionWithOffset(adapterPos, 0)
		}
		updateInfoBar()
		updateScrubberUI()
		scheduleReport()
	}

	private fun updateScrubberUI() {
		if (!hasViewBinding() || !isPageReady) return
		val req = shown ?: return
		val chapter = shownChapter ?: return
		viewBinding.buttonPrevChapter.isEnabled = req.index > 0
		viewBinding.buttonNextChapter.isEnabled = req.index < req.chaptersCount - 1
		if (isScrubbing) return
		val slider = viewBinding.sliderScrubber
		if (viewModel.textSettings.value.flow == TextFlow.PAGES) {
			val count = currentPages.size.coerceAtLeast(1)
			val cur = viewBinding.pagerView.currentItem.coerceIn(0, count - 1)
			if (count <= 1) {
				slider.isEnabled = false
				slider.value = 0f
				slider.valueFrom = 0f
				slider.valueTo = 1f
			} else {
				slider.isEnabled = true
				val newTo = (count - 1).toFloat()
				if (slider.value > newTo) slider.value = newTo
				slider.valueFrom = 0f
				slider.valueTo = newTo
				slider.value = cur.toFloat().coerceIn(0f, newTo)
			}
		} else {
			val total = chapter.blocks.size.coerceAtLeast(1)
			val curBlock = currentReadingPosition().first.coerceIn(0, total - 1)
			val pct = if (total <= 1) 100 else ((curBlock * 100f) / (total - 1)).roundToInt()
			slider.isEnabled = total > 1
			if (slider.value > 100f) slider.value = 100f
			slider.valueFrom = 0f
			slider.valueTo = 100f
			slider.value = pct.toFloat().coerceIn(0f, 100f)
		}
	}

	private fun currentPageNumbers(flow: TextFlow, chapter: NativeChapter): Pair<Int, Int> {
		if (flow == TextFlow.PAGES) {
			val total = currentPages.size.coerceAtLeast(1)
			val cur = viewBinding.pagerView.currentItem.coerceIn(0, total - 1)
			return cur to total
		}
		val rv = viewBinding.recyclerView
		val extent = rv.computeVerticalScrollExtent()
		val range = rv.computeVerticalScrollRange()
		if (extent > 0 && range > 0) {
			val total = ((range + extent - 1) / extent).coerceAtLeast(1)
			val maxOffset = (range - extent).coerceAtLeast(0)
			val cur = if (maxOffset == 0) {
				0
			} else {
				val offset = rv.computeVerticalScrollOffset().coerceIn(0, maxOffset)
				((offset.toFloat() / maxOffset) * (total - 1)).roundToInt().coerceIn(0, total - 1)
			}
			return cur to total
		}
		val totalBlocks = chapter.blocks.size.coerceAtLeast(1)
		val curBlock = currentReadingPosition().first.coerceIn(0, totalBlocks - 1)
		return curBlock to totalBlocks
	}

	private fun updateInfoBar() {
		if (!hasViewBinding()) return
		val settings = viewModel.textSettings.value
		val show = settings.showFooter && isPageReady && !isUiVisible
		viewBinding.infoBar.isVisible = show
		if (!show) return
		val req = shown ?: return
		val chapter = shownChapter ?: return
		val (currentPage, totalPages) = currentPageNumbers(settings.flow, chapter)
		val pagePercent = (currentPage + 1) / totalPages.toFloat()
		val ppc = 1f / req.chaptersCount.coerceAtLeast(1)
		val bookPercent = (ppc * req.index + ppc * pagePercent).coerceIn(0f, 1f)
		viewBinding.infoBar.update(
			ReaderUiState(
				mangaName = viewModel.manga.value?.title,
				chapter = req.chapter,
				chapterIndex = req.index,
				chaptersTotal = req.chaptersCount,
				currentPage = currentPage,
				totalPages = totalPages,
				percent = bookPercent,
				incognito = viewModel.isIncognito.value == true,
			),
		)
	}

	// ---- NativeTextView.Callbacks ------------------------------------------------------------------------------------

	override fun onHighlightSelection(blockIndex: Int, start: Int, end: Int, quote: String) {
		val chapterId = shown?.chapter?.id ?: return
		TextReaderDialogs.showHighlightEditor(
			context = this,
			quote = quote,
			initialColor = HighlightPalette.DEFAULT,
			initialNote = null,
			startWithNote = false,
			canDelete = false,
			onSave = { color, note ->
				viewModel.addHighlight(
					TextHighlightDraft(
						chapterId = chapterId,
						startBlock = blockIndex,
						startOffset = start,
						endBlock = blockIndex,
						endOffset = end,
						quote = quote,
						color = color,
						note = note,
					),
				)
			},
		)
	}

	override fun onNoteSelection(blockIndex: Int, start: Int, end: Int, quote: String) {
		val chapterId = shown?.chapter?.id ?: return
		TextReaderDialogs.showHighlightEditor(
			context = this,
			quote = quote,
			initialColor = HighlightPalette.DEFAULT,
			initialNote = null,
			startWithNote = true,
			canDelete = false,
			onSave = { color, note ->
				viewModel.addHighlight(
					TextHighlightDraft(
						chapterId = chapterId,
						startBlock = blockIndex,
						startOffset = start,
						endBlock = blockIndex,
						endOffset = end,
						quote = quote,
						color = color,
						note = note,
					),
				)
			},
		)
	}

	override fun onDefineSelection(text: String) {
		TextLookupHelper.show(
			activity = this,
			httpClient = httpClient,
			mode = TextLookupHelper.Mode.DEFINE,
			rawText = text,
			targetLanguage = settings.lookupTargetLanguage,
			onTargetLanguageChanged = { settings.lookupTargetLanguage = it },
		)
	}

	override fun onTranslateSelection(text: String) {
		TextLookupHelper.show(
			activity = this,
			httpClient = httpClient,
			mode = TextLookupHelper.Mode.TRANSLATE,
			rawText = text,
			targetLanguage = settings.lookupTargetLanguage,
			onTargetLanguageChanged = { settings.lookupTargetLanguage = it },
		)
	}

	override fun onTap(fractionX: Float, blockIndex: Int, charOffset: Int) {
		if (isSearchOpen) {
			if (viewBinding.searchResults.isVisible) {
				viewBinding.searchResults.isVisible = false
				hideSoftKeyboard(viewBinding.editSearch)
			}
			return
		}
		if (tool == Tool.SPEECH && blockIndex >= 0 && isPageReady) {
			pausedViewportBlock = -1
			beginChapterSpeech(blockIndex, charOffset)
			return
		}
		val settings = viewModel.textSettings.value
		if (settings.flow == TextFlow.PAGES) {
			val rtl = isRtlBook()
			when {
				fractionX < 1f / 3f -> stepPage(if (rtl) 1 else -1)
				fractionX > 2f / 3f -> stepPage(if (rtl) -1 else 1)
				else -> setUiVisible(!isUiVisible)
			}
		} else {
			if (fractionX in 1f / 3f..2f / 3f) {
				setUiVisible(!isUiVisible)
			}
		}
	}

	private fun isRtlBook(): Boolean {
		return when (viewModel.textSettings.value.direction) {
			TextDirection.VERTICAL -> true
			TextDirection.HORIZONTAL -> false
			TextDirection.AUTO -> TextDirections.bookAsksVertical(shownInfo)
		}
	}

	private fun setUiVisible(visible: Boolean) {
		if (isSearchOpen) {
			return
		}
		val changed = viewBinding.appbarTop.isVisible != visible
		isUiVisible = visible
		if (changed && isAnimationsEnabled) {
			val transition = TransitionSet()
				.setOrdering(TransitionSet.ORDERING_TOGETHER)
				.addTransition(Slide(Gravity.TOP).addTarget(viewBinding.appbarTop))
				.addTransition(Fade().addTarget(viewBinding.infoBar))
				.addTransition(Slide(Gravity.BOTTOM).addTarget(viewBinding.toolbarDocked))
			TransitionManager.beginDelayedTransition(viewBinding.root, transition)
		}
		viewBinding.appbarTop.isVisible = visible
		viewBinding.toolbarDocked.isVisible = visible && isDockedBarFree()
		viewBinding.infoBar.isGone = visible || !viewModel.textSettings.value.showFooter || !isPageReady
		systemUiController.setSystemUiVisible(visible)
		viewBinding.root.requestApplyInsets()
		showTimeLeft()
		updateScrubberUI()
		updateInfoBar()
		updateTtsButton()
		syncBookPaceClock()
	}

	private fun showTimeLeft() {
		if (!hasViewBinding()) return
		val left = viewModel.timeLeft.value
		val text = if (left == null) "" else {
			val chapter = formatDuration(left.chapterMinutes)
			val book = left.bookMinutes
			if (book == null) {
				getString(R.string.text_reader_time_left_chapter, chapter)
			} else {
				val total = (if (left.approximate) "~" else "") + formatDuration(book)
				getString(R.string.text_reader_time_left, chapter, total)
			}
		}
		viewBinding.labelTime.text = text
		viewBinding.labelTime.isVisible = isUiVisible && text.isNotEmpty()
	}

	private fun formatDuration(minutes: Float): String {
		val (hours, mins) = ReadingTime.parts(minutes)
		return if (hours > 0) {
			getString(R.string.text_reader_time_hours, hours, mins)
		} else {
			getString(R.string.text_reader_time_minutes, mins)
		}
	}

	// ---- chapter loading & rendering ---------------------------------------------------------------------------------

	private fun showChapter(request: ChapterRequest) {
		loadJob?.cancel()
		paginateJob?.cancel()
		reportJob?.cancel()
		markClearJob?.cancel()
		searchJob?.cancel()
		isPageReady = false
		shown = null
		shownLocation = null
		shownChapter = null
		activeMark = null
		speakingBlock = -1
		speakingRange = null
		if (tool == Tool.AUTOSCROLL || (tool == Tool.SPEECH && !continueSpeech && !speechStandby)) {
			stopTools()
		}
		loadJob = lifecycleScope.launch {
			var location: ChapterLocation? = null
			val chapter = try {
				val resolved = viewModel.resolveLocation(request.chapter)
				location = resolved
				bookInfoFor(resolved).let {
					shownInfo = it
					viewModel.setBookInfo(it)
				}
				when (resolved) {
					ChapterLocation.Remote -> {
						viewBinding.progressBar.isVisible = true
						viewModel.loadNativeRemoteChapter(request.chapter)
					}

					is ChapterLocation.Entry -> withContext(Dispatchers.IO) {
						readNativeChapter(resolved.source)
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				showError(e, isRemote = location?.let { it is ChapterLocation.Remote } ?: viewModel.isRemote) {
					showChapter(request)
				}
				return@launch
			}

			supportActionBar?.subtitle = chapterTitle(request.index, request.chapter)
			viewModel.onChapterLoaded(request, chapter.blockCount, chapter.blockLengths)
			shownLocation = location
			shownChapter = chapter
			shown = request
			viewBinding.progressBar.isVisible = false

			val style = buildRenderStyle()
			currentStyle = style
			applyChromeStyle(style)

			val start = viewModel.startPosition(request)
			val toEnd = viewModel.startsAtEnd(request)
			val mark = viewModel.markFor(request)
			val targetBlock = when {
				request.anchor != null -> chapter.anchorToBlock[Footnotes.decodeFragment(request.anchor)] ?: 0
				toEnd -> (chapter.blocks.lastIndex).coerceAtLeast(0)
				else -> start.page.coerceIn(0, chapter.blocks.lastIndex.coerceAtLeast(0))
			}
			val targetOffset = if (request.anchor != null || toEnd) 0 else start.scroll.coerceAtLeast(0)

			bindChapterToViews(
				request = request,
				chapter = chapter,
				style = style,
				targetBlock = targetBlock,
				targetOffset = targetOffset,
				toEnd = toEnd,
				mark = mark,
			)
		}
	}

	private fun bindChapterToViews(
		request: ChapterRequest,
		chapter: NativeChapter,
		style: NativeRenderStyle,
		targetBlock: Int,
		targetOffset: Int,
		toEnd: Boolean,
		mark: TextMark?,
	) {
		val chapterHighlights = chapterHighlightsFor(request.chapter.id)
		activeMark = mark
		val isPaged = style.settings.flow == TextFlow.PAGES
		viewBinding.recyclerView.isVisible = !isPaged
		viewBinding.pagerView.isVisible = isPaged
		applyPageTransformer(style.settings.pageAnimation)

		if (!isPaged) {
			scrollAdapter.submitChapter(
				blocks = chapter.blocks,
				hasPrev = request.index > 0,
				hasNext = request.index < request.chaptersCount - 1,
				prevLabel = getString(R.string.prev_chapter),
				nextLabel = getString(R.string.next_chapter),
				style = style,
				location = shownLocation,
				source = viewModel.manga.value?.source,
				highlights = chapterHighlights,
				activeMark = mark,
				speakingBlock = speakingBlock,
				speakingRange = speakingRange,
			)
			val adapterPos = if (toEnd) {
				(scrollAdapter.itemCount - 1).coerceAtLeast(0)
			} else {
				scrollAdapter.blockIndexToAdapterPosition(targetBlock)
			}
			scrollLayoutManager.scrollToPositionWithOffset(adapterPos, 0)
			finishChapterReady(request, mark)
		} else {
			paginateAndShow(
				request = request,
				chapter = chapter,
				style = style,
				targetBlock = targetBlock,
				targetOffset = targetOffset,
				toEnd = toEnd,
				mark = mark,
			)
		}
	}

	private fun applyPageTransformer(anim: TextPageAnimation) {
		when (anim) {
			TextPageAnimation.FADE -> viewBinding.pagerView.setPageTransformer { page, position ->
				page.translationX = -position * page.width
				page.alpha = (1f - abs(position)).coerceIn(0f, 1f)
			}

			TextPageAnimation.SLIDE, TextPageAnimation.INSTANT -> {
				viewBinding.pagerView.setPageTransformer(null)
			}
		}
	}

	private fun paginateAndShow(
		request: ChapterRequest,
		chapter: NativeChapter,
		style: NativeRenderStyle,
		targetBlock: Int,
		targetOffset: Int,
		toEnd: Boolean,
		mark: TextMark?,
	) {
		paginateJob?.cancel()
		val view = viewBinding.pagerView
		val density = resources.displayMetrics.density
		val scaledDensity = resources.displayMetrics.scaledDensity
		val topReserve = maxOf(
			style.insetTopPx,
			if (style.settings.showFooter) (24 * density).roundToInt() else 0,
		)
		val width = (view.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - style.marginPx * 2
		val height = (view.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) -
			topReserve - style.insetBottomPx - (24 * density).roundToInt()

		paginateJob = lifecycleScope.launch {
			val pages = withContext(Dispatchers.Default) {
				NativeTextPaginator.paginate(
					blocks = chapter.blocks,
					contentWidthPx = width.coerceAtLeast(100),
					contentHeightPx = height.coerceAtLeast(100),
					style = style,
					density = density,
					scaledDensity = scaledDensity,
				)
			}
			currentPages = pages
			val rtl = isRtlBook()
			viewBinding.pagerView.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
			pageAdapter.submitPages(
				pages = pages,
				style = style,
				location = shownLocation,
				source = viewModel.manga.value?.source,
				highlights = chapterHighlightsFor(request.chapter.id),
				activeMark = mark,
				speakingBlock = speakingBlock,
				speakingRange = speakingRange,
			)
			val pageIdx = if (toEnd) {
				(pages.lastIndex).coerceAtLeast(0)
			} else {
				NativeTextPaginator.findPageIndex(pages, targetBlock, targetOffset)
			}
			viewBinding.pagerView.setCurrentItem(pageIdx, false)
			finishChapterReady(request, mark)
		}
	}

	private fun finishChapterReady(request: ChapterRequest, mark: TextMark?) {
		isPageReady = true
		if (::bookPaceEstimator.isInitialized) {
			bookPaceEstimator.onChapterChanged(request.chapter.id)
		}
		syncBookPaceClock()
		if (mark != null) {
			scheduleClearMark()
		}
		reportCurrentPosition()
		updateInfoBar()
		updateScrubberUI()
		updateTtsButton()
		if (viewModel.isRemote) {
			viewModel.prefetchAfter(request.index)
		}
		if (continueSpeech) {
			continueSpeech = false
			beginChapterSpeech(0)
		}
	}

	private fun repaginateKeepingPosition() {
		val req = shown ?: return
		val ch = shownChapter ?: return
		val style = currentStyle ?: buildRenderStyle()
		val (block, offset) = currentReadingPosition()
		paginateAndShow(req, ch, style, block, offset, toEnd = false, mark = activeMark)
	}

	private fun readNativeChapter(source: ChapterSource): NativeChapter {
		val zip = openArchive(source.filePath)
		val entry = requireNotNull(zip.getEntry(source.entryPath)) { "Missing entry" }
		val raw = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8).removePrefix("\uFEFF")
		return NativeChapterParser.parse(raw, entryPath = source.entryPath)
	}

	private suspend fun bookInfoFor(location: ChapterLocation): TextBookInfo = withContext(Dispatchers.IO) {
		val sourceLanguage = viewModel.manga.value?.source?.getLocale()?.toLanguageTag()?.takeUnless { it == "und" }
		when (location) {
			ChapterLocation.Remote -> TextBookInfo(sourceLanguage)
			is ChapterLocation.Entry -> {
				val path = location.source.filePath
				infoCache[path] ?: run {
					val pack = try {
						ZipFileEntries(File(path)).use { EpubPackage.parse(it) }
					} catch (e: Exception) {
						null
					}
					TextBookInfo(
						language = pack?.language?.takeIf { it.isNotBlank() } ?: sourceLanguage,
						pageProgressionRtl = pack?.pageProgressionRtl == true,
					).also { infoCache[path] = it }
				}
			}
		}
	}

	@Synchronized
	private fun openArchive(path: String): ZipFile {
		archive?.takeIf { archivePath == path }?.let { return it }
		runCatching { archive?.close() }
		archive = null
		archivePath = null
		return ZipFile(File(path)).also {
			archive = it
			archivePath = path
		}
	}

	// ---- styling & settings ------------------------------------------------------------------------------------------

	private fun isAppNight() =
		resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

	private fun buildRenderStyle(): NativeRenderStyle {
		val settings = viewModel.textSettings.value.coerced()
		val palette = TextReaderStyle.palette(settings.theme, isAppNight())
		val fontVersion = viewModel.customFontVersion.value
		val typeface = if (settings.font == TextFont.CUSTOM && fontVersion != null) {
			if (cachedCustomFontVersion == fontVersion && cachedCustomTypeface != null) {
				cachedCustomTypeface!!
			} else {
				NativeRenderStyle.resolveTypeface(settings, viewModel.fontFile(), hasCustomFont = true).also {
					cachedCustomFontVersion = fontVersion
					cachedCustomTypeface = it
				}
			}
		} else {
			NativeRenderStyle.resolveTypeface(settings, null, hasCustomFont = false)
		}
		val dm = resources.displayMetrics
		val density = dm.density
		val userMarginPx = (settings.marginDp * density).roundToInt()
		// Keep a comfortable centered reading column (~680dp) on tablets, foldables, and landscape
		val maxColPx = (TextReaderSettings.MAX_COLUMN_WIDTH_DP * density).roundToInt()
		val centeredPadPx = ((dm.widthPixels - maxColPx) / 2).coerceAtLeast(0)
		val effectiveMarginPx = maxOf(userMarginPx, centeredPadPx)
		return NativeRenderStyle(
			settings = settings,
			palette = palette,
			typeface = typeface,
			marginPx = effectiveMarginPx,
			paragraphSpacingPx = (settings.paragraphSpacingDp * density).roundToInt(),
			firstLineIndentPx = if (settings.firstLineIndent) (28 * density).roundToInt() else 0,
			insetTopPx = insetTopPx,
			insetBottomPx = insetBottomPx,
		)
	}

	private fun applyChromeStyle(style: NativeRenderStyle) {
		val density = resources.displayMetrics.density
		val topBase = maxOf(
			style.insetTopPx,
			if (style.settings.showFooter) (24 * density).roundToInt() else 0,
		)
		val padTop = topBase + (8 * density).roundToInt()
		val card = viewBinding.cardTools
		val toolsReserve = if (card.isVisible && card.height > 0) {
			card.height + (card.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
		} else {
			0
		}
		val padBottom = maxOf(style.insetBottomPx, toolsReserve) + (8 * density).roundToInt()
		viewBinding.root.setBackgroundColor(style.backgroundColor)
		viewBinding.recyclerView.setBackgroundColor(style.backgroundColor)
		viewBinding.pagerView.setBackgroundColor(style.backgroundColor)
		viewBinding.recyclerView.setPadding(style.marginPx, padTop, style.marginPx, padBottom)
		val isLightBg = ColorUtils.calculateLuminance(style.backgroundColor) > 0.5
		viewBinding.infoBar.applyColorScheme(isBlackOnWhite = isLightBg)
	}

	private fun applyStyle() {
		if (!hasViewBinding()) return
		val newStyle = buildRenderStyle()
		val oldStyle = currentStyle
		currentStyle = newStyle
		applyChromeStyle(newStyle)
		applyPageTransformer(newStyle.settings.pageAnimation)
		if (newStyle.settings.flow == TextFlow.PAGES && tool == Tool.AUTOSCROLL) {
			stopTools()
		}
		invalidateOptionsMenu()
		updateInfoBar()
		updateTtsButton()

		val req = shown ?: return
		val ch = shownChapter ?: return
		if (!isPageReady) return

		val flowChanged = oldStyle?.settings?.flow != newStyle.settings.flow
		val lookChanged = oldStyle == null ||
			oldStyle.palette != newStyle.palette ||
			oldStyle.typeface != newStyle.typeface ||
			oldStyle.marginPx != newStyle.marginPx ||
			oldStyle.paragraphSpacingPx != newStyle.paragraphSpacingPx ||
			oldStyle.firstLineIndentPx != newStyle.firstLineIndentPx ||
			oldStyle.insetTopPx != newStyle.insetTopPx ||
			oldStyle.insetBottomPx != newStyle.insetBottomPx ||
			oldStyle.settings.fontSizePercent != newStyle.settings.fontSizePercent ||
			oldStyle.settings.lineHeight != newStyle.settings.lineHeight ||
			oldStyle.settings.justify != newStyle.settings.justify ||
			oldStyle.settings.showFooter != newStyle.settings.showFooter ||
			oldStyle.settings.direction != newStyle.settings.direction

		if (!flowChanged && !lookChanged) return

		val (block, offset) = currentReadingPosition()
		if (flowChanged || newStyle.settings.flow == TextFlow.PAGES) {
			bindChapterToViews(req, ch, newStyle, block, offset, toEnd = false, mark = activeMark)
		} else {
			scrollAdapter.updateStyle(newStyle)
		}
	}

	// ---- position tracking & navigation ------------------------------------------------------------------------------

	private fun currentReadingPosition(): Pair<Int, Int> {
		val chapter = shownChapter ?: return 0 to 0
		if (chapter.blocks.isEmpty()) return 0 to 0
		if (viewModel.textSettings.value.flow == TextFlow.PAGES) {
			val page = pageAdapter.getPage(viewBinding.pagerView.currentItem)
			return (page?.firstBlockIndex ?: 0) to (page?.firstCharOffset ?: 0)
		}
		val firstVisible = scrollLayoutManager.findFirstVisibleItemPosition()
		if (firstVisible == RecyclerView.NO_POSITION) return 0 to 0
		val blockIndex = scrollAdapter.adapterPositionToBlockIndex(firstVisible)
		val blockLen = chapter.blocks[blockIndex].text.length
		val child = scrollLayoutManager.findViewByPosition(firstVisible)
		val offset = if (child != null && child.height > 0 && child.top < viewBinding.recyclerView.paddingTop) {
			val scrolledFraction = ((viewBinding.recyclerView.paddingTop - child.top).toFloat() / child.height)
				.coerceIn(0f, 1f)
			(scrolledFraction * blockLen).roundToInt()
		} else {
			0
		}
		return blockIndex to offset
	}

	private fun isAtChapterEnd(): Boolean {
		return if (viewModel.textSettings.value.flow == TextFlow.PAGES) {
			viewBinding.pagerView.currentItem >= (currentPages.size - 1).coerceAtLeast(0)
		} else {
			!viewBinding.recyclerView.canScrollVertically(1)
		}
	}

	private fun scheduleReport() {
		if (reportJob?.isActive == true) return
		reportJob = lifecycleScope.launch {
			delay(300)
			reportCurrentPosition()
		}
	}

	private fun reportCurrentPosition() {
		if (!isPageReady) return
		if (speakingBlock >= 0) {
			viewModel.onPosition(speakingBlock, 0, atEnd = false, learnSpeed = false)
			return
		}
		val (block, offset) = currentReadingPosition()
		viewModel.onPosition(block, offset, atEnd = isAtChapterEnd(), learnSpeed = tool != Tool.SPEECH)
	}

	private fun stepPage(direction: Int) {
		if (!isPageReady) return
		val settings = viewModel.textSettings.value
		if (settings.flow == TextFlow.PAGES) {
			val req = shown ?: return
			val nextIndex = viewBinding.pagerView.currentItem + direction
			val smooth = settings.pageAnimation != TextPageAnimation.INSTANT
			when {
				nextIndex < 0 -> if (req.index > 0) viewModel.openPrevious(atEnd = true)
				nextIndex >= currentPages.size -> if (req.index < req.chaptersCount - 1) viewModel.openNext()
				else -> viewBinding.pagerView.setCurrentItem(nextIndex, smooth)
			}
		} else {
			val step = (viewBinding.recyclerView.height * 0.85f).roundToInt().coerceAtLeast(100)
			viewBinding.recyclerView.smoothScrollBy(0, step * direction)
		}
	}

	private fun jumpToBlock(blockIndex: Int, offset: Int = 0, centered: Boolean = false) {
		val chapter = shownChapter ?: return
		val clamped = blockIndex.coerceIn(0, (chapter.blocks.lastIndex).coerceAtLeast(0))
		if (viewModel.textSettings.value.flow == TextFlow.PAGES) {
			val pageIdx = NativeTextPaginator.findPageIndex(currentPages, clamped, offset)
			viewBinding.pagerView.setCurrentItem(pageIdx, false)
		} else {
			val adapterPos = scrollAdapter.blockIndexToAdapterPosition(clamped)
			val yOffset = if (centered) (viewBinding.recyclerView.height * 0.3f).roundToInt() else 0
			scrollLayoutManager.scrollToPositionWithOffset(adapterPos, yOffset)
		}
		reportCurrentPosition()
		updateInfoBar()
		updateScrubberUI()
		updateTtsButton()
	}

	private fun jumpToAnchor(fragment: String) {
		val chapter = shownChapter ?: return
		val decoded = Footnotes.decodeFragment(fragment)
		val blockIndex = chapter.anchorToBlock[decoded] ?: chapter.anchorToBlock[fragment] ?: return
		jumpToBlock(blockIndex, 0, centered = false)
	}

	// ---- contents, bookmarks, error ----------------------------------------------------------------------------------

	private fun showContents() {
		val list = viewModel.chapters
		if (list.isEmpty()) return
		TextReaderDialogs.showContents(
			context = this,
			chapters = list,
			currentIndex = viewModel.chapterRequest.value?.index ?: -1,
			chapterTitle = ::chapterTitle,
			onPick = { which ->
				if (which != viewModel.chapterRequest.value?.index) {
					viewModel.openChapter(which)
				}
			},
		)
	}

	private fun showBookmarks() {
		lifecycleScope.launch {
			val bookmarks = try {
				viewModel.loadBookmarks()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				showError(e, isRemote = false)
				return@launch
			}
			val chapters = viewModel.chapters
			TextReaderDialogs.showBookmarks(
				context = this@TextReaderActivity,
				bookmarks = bookmarks,
				chapterTitle = { bookmark ->
					val index = chapters.indexOfFirst { it.id == bookmark.chapterId }
					if (index >= 0) chapterTitle(index, chapters[index]) else getString(R.string.chapters)
				},
				onPick = ::openBookmark,
				onDelete = { viewModel.removeBookmark(it) },
			)
		}
	}

	private fun openBookmark(bookmark: Bookmark) {
		stopTools()
		viewModel.openBookmark(bookmark)
	}

	private fun chapterTitle(index: Int, chapter: MangaChapter): String =
		chapter.title?.takeIf { it.isNotBlank() } ?: getString(R.string.chapter_number, (index + 1).toString())

	private fun showError(
		error: Throwable? = null,
		isRemote: Boolean = shownLocation?.let { it is ChapterLocation.Remote } ?: viewModel.isRemote,
		retry: (() -> Unit)? = null,
	) {
		if (continueSpeech) {
			stopTools()
		}
		viewBinding.progressBar.isVisible = false
		if (error == null || !isRemote) {
			Snackbar.make(viewBinding.root, R.string.text_reader_chapter_error, Snackbar.LENGTH_LONG).show()
			return
		}
		if (error.isNetworkError() && !NetworkState.isOnline(this) && shownLocation != null) {
			return
		}
		val snackbar = Snackbar.make(
			viewBinding.root,
			error.getDisplayMessage(resources),
			Snackbar.LENGTH_INDEFINITE,
		)
		if (ExceptionResolver.canResolve(error)) {
			snackbar.setAction(ExceptionResolver.getResolveStringId(error)) {
				lifecycleScope.launch {
					if (exceptionResolver.resolve(error, tryAutoResolve = false)) {
						retry?.invoke()
					}
				}
			}
		} else if (retry != null) {
			snackbar.setAction(R.string.retry) { retry() }
		}
		snackbar.show()
	}

	// ---- floating TTS button & bottom tool bar (autoscroll & background read aloud) ----------------------------------

	private fun setUpTtsButton() {
		val fab = viewBinding.buttonTts
		defaultTtsBgTint = fab.backgroundTintList
		defaultTtsIconTint = fab.imageTintList
		// Idle: starts reading aloud. With the player folded away: unfolds it (a long press pauses or resumes speech)
		fab.setOnClickListener {
			when {
				tool == Tool.NONE -> startSpeech()
				isToolsCollapsed -> {
					isToolsCollapsed = false
					showTools(tool)
				}
			}
		}
		fab.setOnLongClickListener {
			when {
				tool == Tool.SPEECH -> {
					toggleSpeechPlayback()
					true
				}
				// Idle: pick the voice and the tone before starting, once the voices are there
				tool == Tool.NONE && SupertonicModelManager.isSupportedOnDevice() &&
					SupertonicModelManager.isInstalled(applicationContext) -> {
					showVoiceDialog()
					true
				}
				else -> false
			}
		}
		updateTtsButton()
	}

	private fun updateTtsButton() {
		if (!hasViewBinding()) return
		val fab = viewBinding.buttonTts
		val show = isPageReady && !isUiVisible && !isSearchOpen && (
			(tool != Tool.NONE && isToolsCollapsed) ||
				(tool == Tool.NONE && SupertonicModelManager.isSupportedOnDevice() && viewModel.textSettings.value.showTtsButton)
			)
		fab.isVisible = show
		if (!show) return
		// The icon says what a tap does: a tap on a folded player unfolds it, so it never shows pause or play.
		// Speech that is playing tints the button; paused/standby speech and the idle button keep the surface colours.
		val st = TextSpeechService.state.value
		val speaking = tool == Tool.SPEECH && st.isRunning && !st.isPaused
		fab.setImageResource(if (tool == Tool.AUTOSCROLL) R.drawable.ic_text_up else R.drawable.ic_text_tts)
		fab.contentDescription = getString(
			if (tool == Tool.NONE) R.string.text_reader_read_aloud else R.string.text_reader_player_expand,
		)
		if (speaking) {
			val activeBg = MaterialColors.getColor(fab, com.google.android.material.R.attr.colorPrimaryContainer)
			val activeFg = MaterialColors.getColor(fab, com.google.android.material.R.attr.colorOnPrimaryContainer)
			fab.backgroundTintList = ColorStateList.valueOf(activeBg)
			fab.imageTintList = ColorStateList.valueOf(activeFg)
		} else {
			fab.backgroundTintList = defaultTtsBgTint
			fab.imageTintList = defaultTtsIconTint
		}
	}

	/** The bottom bar shares its place with the player card, so it is there only while that card is not. */
	private fun isDockedBarFree(): Boolean =
		isPageReady && !isSearchOpen && (tool == Tool.NONE || isToolsCollapsed)

	/** Scroll mode: room under the last lines for the player card, so the end of a chapter is never hidden by it. */
	private fun reserveRoomForTools() {
		if (!hasViewBinding()) return
		val card = viewBinding.cardTools
		if (card.isVisible) {
			card.doOnLayout { currentStyle?.let(::applyChromeStyle) }
		} else {
			currentStyle?.let(::applyChromeStyle)
		}
	}

	private fun setUpTools() {
		val settings = viewModel.textSettings.value
		viewBinding.sliderSpeed.value = (settings.autoscrollSpeed * 100f).roundToInt().toFloat()
		viewBinding.sliderRate.value = (settings.speechRate * 10f).roundToInt().toFloat()
		viewBinding.sliderSpeed.addOnChangeListener { _, value, fromUser ->
			if (!fromUser) return@addOnChangeListener
			viewModel.updateSettings { it.copy(autoscrollSpeed = value / 100f) }
			showToolLabel()
		}
		viewBinding.sliderRate.addOnChangeListener { _, value, fromUser ->
			if (!fromUser) return@addOnChangeListener
			val rate = value / 10f
			viewModel.updateSettings { it.copy(speechRate = rate) }
			TextSpeechService.instance?.setSpeechRate(rate, restartCurrent = false)
			showToolLabel()
		}
		viewBinding.sliderRate.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
			override fun onStartTrackingTouch(slider: Slider) = Unit
			override fun onStopTrackingTouch(slider: Slider) {
				if (tool == Tool.SPEECH) {
					TextSpeechService.instance?.setSpeechRate(viewModel.textSettings.value.speechRate, restartCurrent = true)
				}
			}
		})
		viewBinding.buttonToolStop.setOnClickListener { stopTools() }
		viewBinding.buttonToolSleep.setOnClickListener { showSleepDialog() }
		viewBinding.chipToolVoice.setOnClickListener { showVoiceDialog() }
		viewBinding.chipToolVoice.setOnCloseIconClickListener { showVoiceDialog() }
		viewBinding.buttonToolCollapse.setOnClickListener {
			if (tool != Tool.NONE) {
				isToolsCollapsed = true
				showTools(tool)
			}
		}
		viewBinding.switchAutoscrollPace.setOnCheckedChangeListener { _, isChecked ->
			viewModel.setAutoscrollPaced(isChecked)
			updateAutoscrollPaceUi()
			reserveRoomForTools()
		}
		viewBinding.buttonToolToggle.setOnClickListener {
			if (tool == Tool.SPEECH) {
				toggleSpeechPlayback()
			}
		}
	}

	private fun showTools(mode: Tool) {
		tool = mode
		if (mode == Tool.NONE) {
			isToolsCollapsed = false
		}
		viewBinding.cardTools.isVisible = mode != Tool.NONE && !isToolsCollapsed
		viewBinding.toolbarDocked.isVisible = isUiVisible && isDockedBarFree()
		viewBinding.sliderSpeed.isVisible = mode == Tool.AUTOSCROLL
		viewBinding.sliderRate.isVisible = mode == Tool.SPEECH
		viewBinding.buttonToolToggle.isVisible = mode == Tool.SPEECH
		viewBinding.chipToolVoice.isVisible = mode == Tool.SPEECH
		if (mode == Tool.SPEECH) {
			updateVoiceChip()
		}
		viewBinding.buttonToolSleep.isVisible = mode != Tool.NONE
		viewBinding.labelToolTitle.setText(
			if (mode == Tool.SPEECH) R.string.text_reader_read_aloud else R.string.text_reader_autoscroll,
		)
		showSleepLabel()
		updateAutoscrollPaceUi()
		showToolLabel()
		showToggleIcon()
		updateInfoBar()
		updateTtsButton()
		syncBookPaceClock()
		reserveRoomForTools()
		invalidateOptionsMenu()
	}

	private fun showToolLabel() {
		viewBinding.labelTool.text = when (tool) {
			Tool.AUTOSCROLL -> if (viewModel.isAutoscrollPaced.value && bookPaceReading().isReady) {
				getString(R.string.text_reader_direction_auto)
			} else {
				"${(viewModel.textSettings.value.autoscrollSpeed * 100f).roundToInt()}%"
			}
			Tool.SPEECH -> "${String.format(Locale.getDefault(), "%.1f", viewModel.textSettings.value.speechRate)}×"
			Tool.NONE -> ""
		}
	}

	private fun showToggleIcon() {
		val st = TextSpeechService.state.value
		val isLoading = tool == Tool.SPEECH && st.isRunning && !st.isPaused && st.isLoading
		val showPlay = !st.isRunning || st.isPaused
		viewBinding.progressToolToggle.isVisible = isLoading
		if (isLoading) {
			viewBinding.buttonToolToggle.icon = null
		} else {
			viewBinding.buttonToolToggle.setIconResource(if (showPlay) R.drawable.ic_play else R.drawable.ic_text_pause)
		}
		updateTtsButton()
	}

	private fun stopAutoscrollOnly() {
		if (autoscrollActive) {
			autoscrollActive = false
			Choreographer.getInstance().removeFrameCallback(autoscrollFrameCallback)
		}
		if (tool == Tool.AUTOSCROLL) {
			clearSleepTimer()
			if (hasViewBinding()) showTools(Tool.NONE) else tool = Tool.NONE
		}
	}

	private fun stopTools() {
		val was = tool
		if (autoscrollActive) {
			autoscrollActive = false
			Choreographer.getInstance().removeFrameCallback(autoscrollFrameCallback)
		}
		if (was == Tool.SPEECH || TextSpeechService.state.value.isRunning || continueSpeech) {
			TextSpeechService.stop(this)
			setSpeakingHighlight(-1, null)
		}
		continueSpeech = false
		speechStandby = false
		pausedViewportBlock = -1
		clearSleepTimer()
		if (was != Tool.NONE && hasViewBinding()) {
			showTools(Tool.NONE)
		} else {
			tool = Tool.NONE
		}
	}

	// ---- autoscroll --------------------------------------------------------------------------------------------------

	private fun startAutoscroll() {
		if (!isPageReady || viewModel.textSettings.value.flow != TextFlow.SCROLL) return
		stopTools()
		isToolsCollapsed = false
		autoscrollActive = true
		syncBookPaceClock(forceStop = true)
		showTools(Tool.AUTOSCROLL)
		setUiVisible(false)
		autoscrollTouching = false
		autoscrollResumeAtMs = 0L
		autoscrollLastFrameNs = 0L
		autoscrollPixelAccum = 0f
		Choreographer.getInstance().postFrameCallback(autoscrollFrameCallback)
	}

	private fun onAutoscrollEnded() {
		if (tool != Tool.AUTOSCROLL) return
		stopTools()
		val snackbar = Snackbar.make(viewBinding.root, R.string.text_reader_book_end, Snackbar.LENGTH_LONG)
		val request = viewModel.chapterRequest.value
		if (request != null && request.index < request.chaptersCount - 1) {
			snackbar.setAction(R.string.next_chapter) { viewModel.openNext() }
		}
		snackbar.show()
	}

	// ---- background read aloud (TextSpeechService) -------------------------------------------------------------------

	private fun startSpeech() {
		if (!isPageReady) return
		if (!SupertonicModelManager.is64BitProcess()) {
			Toast.makeText(this, R.string.text_reader_supertonic_unsupported_32bit, Toast.LENGTH_LONG).show()
			return
		}
		if (!SupertonicModelManager.isSupportedOnDevice()) {
			Toast.makeText(this, R.string.text_reader_supertonic_unsupported, Toast.LENGTH_LONG).show()
			return
		}
		if (!SupertonicModelManager.isInstalled(applicationContext)) {
			showSupertonicVoiceSheet(startSpeechAfterInstall = true)
			return
		}
		stopTools()
		isToolsCollapsed = false
		speechStandby = true
		pausedViewportBlock = -1
		SupertonicSpeechEngine.prewarm(applicationContext)
		setUiVisible(false)
		showTools(Tool.SPEECH)
	}

	private fun toggleSpeechPlayback() {
		if (!isPageReady) return
		val st = TextSpeechService.state.value
		val svc = TextSpeechService.instance
		if (!st.isRunning || svc == null || speechStandby) {
			speechStandby = false
			pausedViewportBlock = -1
			beginChapterSpeech(currentReadingPosition().first)
			return
		}
		if (st.isPaused) {
			val currentBlock = currentReadingPosition().first
			val movedSincePause = pausedViewportBlock >= 0 &&
				currentBlock != pausedViewportBlock &&
				currentBlock != speakingBlock
			pausedViewportBlock = -1
			if (movedSincePause) {
				beginChapterSpeech(currentBlock)
			} else {
				svc.resume()
			}
		} else {
			pausedViewportBlock = currentReadingPosition().first
			svc.pause()
		}
	}

	private fun beginChapterSpeech(startBlock: Int, startOffset: Int = 0) {
		if (!isPageReady) return
		val chapter = shownChapter ?: return
		val req = shown ?: return
		speechStandby = false
		val bookTitle = viewModel.manga.value?.title.orEmpty()
		val chapTitle = chapterTitle(req.index, req.chapter)
		TextSpeechService.startAndPlay(
			context = this,
			bookTitle = bookTitle,
			chapterTitle = chapTitle,
			texts = chapter.blocks.map { it.text },
			startBlock = startBlock,
			startOffset = startOffset,
			language = resolveBookSpeechLanguage(chapter),
			speechRate = viewModel.textSettings.value.speechRate,
			savedVoice = viewModel::savedVoice,
		)
	}

	private fun onSpeechServiceState(state: SpeechServiceState) {
		if (!hasViewBinding()) return
		if (!state.isRunning) {
			if (tool == Tool.SPEECH && !continueSpeech && !speechStandby) {
				setSpeakingHighlight(-1, null)
				clearSleepTimer()
				showTools(Tool.NONE)
			} else {
				showToggleIcon()
			}
			return
		}
		speechStandby = false
		if (tool != Tool.SPEECH) {
			showTools(Tool.SPEECH)
		} else if (state.languageTag != voiceChipTag) {
			// A chapter in another language may have another voice
			updateVoiceChip()
		}
		showToggleIcon()
		if (state.block >= 0) {
			setSpeakingHighlight(state.block, state.speakingRange)
		}
	}

	private fun setSpeakingHighlight(block: Int, range: IntRange?) {
		val blockChanged = speakingBlock != block
		val rangeChanged = speakingRange != range
		speakingBlock = block
		speakingRange = range
		if (hasViewBinding() && (blockChanged || rangeChanged)) {
			scrollAdapter.updateSpeakingBlock(block, range)
			pageAdapter.updateSpeakingBlock(block, range)
			if (block >= 0 && blockChanged) {
				jumpToBlock(block, range?.first ?: 0, centered = true)
			}
		}
	}

	private fun handleChapterSpoken() {
		setSpeakingHighlight(-1, null)
		if (sleepState?.option == SleepOption.END_OF_CHAPTER) {
			stopTools()
			Toast.makeText(this, R.string.text_reader_sleep_done, Toast.LENGTH_SHORT).show()
			return
		}
		val request = viewModel.chapterRequest.value
		if (request != null && request.index < request.chaptersCount - 1) {
			continueSpeech = true
			viewModel.openNext()
		} else {
			stopTools()
		}
	}

	private fun showVoiceDialog() {
		if (!SupertonicModelManager.is64BitProcess()) {
			Toast.makeText(this, R.string.text_reader_supertonic_unsupported_32bit, Toast.LENGTH_LONG).show()
			return
		}
		if (!SupertonicModelManager.isSupportedOnDevice()) {
			Toast.makeText(this, R.string.text_reader_supertonic_unsupported, Toast.LENGTH_LONG).show()
			return
		}
		showSupertonicVoiceSheet(startSpeechAfterInstall = false)
	}

	/** Resolves the book's own language from chapter text, book/chapter metadata, or source locale — never the app UI locale. */
	private fun resolveBookSpeechLanguage(chapter: NativeChapter? = shownChapter): String {
		val sample = chapter?.let { ch ->
			buildString {
				for (block in ch.blocks) {
					val t = block.text.trim()
					if (t.isNotEmpty()) {
						if (isNotEmpty()) append(' ')
						append(t)
						if (length >= 2400) break
					}
				}
			}
		}
		val sourceLang = viewModel.manga.value?.source?.getLocale()?.language
		return TextLanguages.resolveForSpeech(
			bookLanguage = shownInfo?.language,
			chapterLanguage = chapter?.language,
			sourceLanguage = sourceLang,
			chapterTextSample = sample,
		)
	}

	/** The language reading aloud speaks, or would speak if it started now; the voices are saved per book language. */
	private fun speechLanguageTag(): String = TextSpeechService.state.value.languageTag
		?.takeIf { it.isNotBlank() }
		?: resolveBookSpeechLanguage()

	/** The player's chip: the voice and the tone that are used now, such as "Daniel · Auto". */
	private fun updateVoiceChip() {
		if (!hasViewBinding()) return
		voiceChipTag = TextSpeechService.state.value.languageTag
		val key = SpeechVoices.languageKey(speechLanguageTag())
		val sid = SupertonicVoices.parseSpeakerId(viewModel.savedVoice(key)) ?: SupertonicVoices.DEFAULT_SID
		val voice = SupertonicVoices.ALL.getOrNull(sid) ?: SupertonicVoices.ALL[SupertonicVoices.DEFAULT_SID]
		val name = voice.displayName.substringBefore(" (")
		val tone = getString(
			when (TextSpeechService.preferredMood) {
				null -> R.string.text_reader_speech_mood_short_auto
				SpeechMood.NEUTRAL -> R.string.text_reader_speech_mood_short_neutral
				SpeechMood.SAD -> R.string.text_reader_speech_mood_short_sad
				SpeechMood.HAPPY -> R.string.text_reader_speech_mood_short_happy
				SpeechMood.WHISPER -> R.string.text_reader_speech_mood_short_whisper
				else -> R.string.text_reader_speech_mood_short_auto
			},
		)
		val chip = viewBinding.chipToolVoice
		chip.text = getString(R.string.text_reader_voice_tone_chip, name, tone)
		chip.contentDescription = getString(R.string.text_reader_voice_tone_description, name, tone)
	}

	private fun showSupertonicVoiceSheet(startSpeechAfterInstall: Boolean) {
		val tag = speechLanguageTag()
		val key = SpeechVoices.languageKey(tag)
		val binding = SheetTextVoiceBinding.inflate(LayoutInflater.from(this))
		val dialog = BottomSheetDialog(this)
		dialog.setContentView(binding.root)

		val displayLang = if (tag.equals("na", ignoreCase = true)) {
			getString(R.string.text_reader_speech_mood_short_auto)
		} else {
			Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault()).ifBlank { tag }
		}
		binding.cardSupertonic.isVisible = SupertonicModelManager.isSupportedOnDevice()

		val selectedBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSecondaryContainer)
		var downloadJob: Job? = null
		var observeJob: Job? = null

		fun syncHeader(installed: Boolean) {
			if (startSpeechAfterInstall && !installed) {
				binding.textTitle.setText(R.string.text_reader_read_aloud)
				binding.textLanguage.setText(R.string.text_reader_supertonic_required)
				binding.textLanguage.isSingleLine = false
			} else {
				binding.textTitle.setText(R.string.text_reader_voice)
				binding.textLanguage.text = displayLang
				binding.textLanguage.isSingleLine = true
			}
		}

		fun syncSupertonicCard(dlState: SupertonicDownloadState) {
			if (!SupertonicModelManager.isSupportedOnDevice()) return
			val installed = SupertonicModelManager.isInstalled(applicationContext)
			syncHeader(installed)
			when (dlState) {
				is SupertonicDownloadState.Downloading -> {
					val readMb = (dlState.bytesRead / (1024L * 1024L)).toInt()
					val totalMb = (dlState.totalBytes / (1024L * 1024L)).toInt().coerceAtLeast(1)
					val pct = ((dlState.bytesRead * 100L) / dlState.totalBytes.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
					binding.textSupertonicDetail.setText(R.string.text_reader_supertonic_pitch)
					binding.progressDownload.isVisible = true
					binding.progressDownload.isIndeterminate = false
					binding.progressDownload.progress = pct
					binding.textDownloadStatus.isVisible = true
					binding.textDownloadStatus.text = getString(R.string.text_reader_supertonic_downloading, readMb, totalMb)
					binding.buttonSupertonicDownload.isVisible = false
					binding.buttonSupertonicRemove.isVisible = false
					binding.buttonSupertonicCancel.isVisible = true
				}

				is SupertonicDownloadState.Extracting -> {
					binding.textSupertonicDetail.setText(R.string.text_reader_supertonic_pitch)
					binding.progressDownload.isVisible = true
					binding.progressDownload.isIndeterminate = true
					binding.textDownloadStatus.isVisible = true
					binding.textDownloadStatus.text = getString(R.string.text_reader_supertonic_extracting, dlState.currentFile)
					binding.buttonSupertonicDownload.isVisible = false
					binding.buttonSupertonicRemove.isVisible = false
					binding.buttonSupertonicCancel.isVisible = true
				}

				else -> {
					binding.progressDownload.isVisible = false
					binding.buttonSupertonicCancel.isVisible = false
					if (installed) {
						val mb = (SupertonicModelManager.installedSizeBytes(applicationContext) / (1024L * 1024L))
							.toInt()
							.coerceAtLeast(1)
						binding.textSupertonicDetail.text =
							"${getString(R.string.text_reader_supertonic_pitch)} · $mb MB"
						binding.textDownloadStatus.isVisible = false
						binding.buttonSupertonicDownload.isVisible = false
						binding.buttonSupertonicRemove.isVisible = true
					} else {
						binding.textSupertonicDetail.setText(R.string.text_reader_supertonic_pitch)
						val err = (dlState as? SupertonicDownloadState.Failed)?.message
						binding.textDownloadStatus.isVisible = !err.isNullOrBlank()
						if (!err.isNullOrBlank()) {
							binding.textDownloadStatus.text = getString(R.string.text_reader_supertonic_failed, err)
						}
						binding.buttonSupertonicDownload.isVisible = true
						binding.buttonSupertonicRemove.isVisible = false
					}
				}
			}
		}

		// The tone can be picked before speech starts too: the service takes it up when it does
		fun rebuildMoodChips(supertonicInstalled: Boolean) {
			binding.layoutMood.isVisible = supertonicInstalled
			if (!supertonicInstalled) return
			binding.chipsMood.removeAllViews()
			val inflater = LayoutInflater.from(this)
			val moodOptions: List<Pair<Int, SpeechMood?>> = listOf(
				R.string.text_reader_speech_mood_auto to null,
				R.string.text_reader_speech_mood_neutral to SpeechMood.NEUTRAL,
				R.string.text_reader_speech_mood_sad to SpeechMood.SAD,
				R.string.text_reader_speech_mood_happy to SpeechMood.HAPPY,
				R.string.text_reader_speech_mood_whisper to SpeechMood.WHISPER,
			)
			val currentMood = TextSpeechService.preferredMood
			for ((labelRes, mood) in moodOptions) {
				val chip = inflater.inflate(R.layout.item_text_chip, binding.chipsMood, false) as Chip
				chip.id = View.generateViewId()
				chip.setText(labelRes)
				chip.isChecked = mood == currentMood
				chip.setOnClickListener {
					TextSpeechService.setMood(mood)
					updateVoiceChip()
				}
				binding.chipsMood.addView(chip)
			}
		}

		fun rebuildVoiceRows() {
			val supertonicInstalled = SupertonicModelManager.isInstalled(applicationContext)
			rebuildMoodChips(supertonicInstalled)
			binding.listVoices.removeAllViews()
			if (!supertonicInstalled) {
				binding.labelVoices.isVisible = false
				return
			}
			val savedRaw = viewModel.savedVoice(key)
			val savedSid = SupertonicVoices.parseSpeakerId(savedRaw)
			val isDefaultSupertonic = savedRaw.isNullOrEmpty()
			val inflater = LayoutInflater.from(this)

			binding.labelVoices.isVisible = true
			val itemBindings = ArrayList<ItemTextVoiceBinding>(SupertonicVoices.ALL.size)
			SupertonicVoices.ALL.forEachIndexed { idx, sv ->
				val namePart = sv.displayName.substringBefore(" (")
				val traitPart = sv.displayName.substringAfter(" · ", "").takeIf { it.isNotEmpty() }
				val isChecked = savedSid == sv.sid || (isDefaultSupertonic && sv.sid == SupertonicVoices.DEFAULT_SID)
				val item = ItemTextVoiceBinding.inflate(inflater, binding.listVoices, false)
				item.textName.text = namePart
				item.textDetail.text = traitPart
				item.textDetail.isVisible = !traitPart.isNullOrBlank()
				item.badge.text = sv.code
				item.badge.isVisible = true
				item.radio.isChecked = isChecked
				item.root.setCardBackgroundColor(if (isChecked) selectedBg else Color.TRANSPARENT)
				item.root.setOnClickListener {
					viewModel.saveVoice(key, sv.savedId)
					TextSpeechService.instance?.setSupertonicVoice(sv.sid, tag)
					updateVoiceChip()
					itemBindings.forEachIndexed { otherIdx, other ->
						val active = otherIdx == idx
						other.radio.isChecked = active
						other.root.setCardBackgroundColor(if (active) selectedBg else Color.TRANSPARENT)
					}
				}
				itemBindings += item
				binding.listVoices.addView(item.root)
			}
		}

		binding.buttonSupertonicDownload.setOnClickListener {
			if (downloadJob?.isActive == true) return@setOnClickListener
			downloadJob = lifecycleScope.launch {
				val ok = SupertonicModelManager.downloadAndInstall(applicationContext, httpClient)
				if (isFinishing || !hasViewBinding()) return@launch
				if (ok) {
					viewModel.saveVoice(key, SupertonicVoices.voiceId(SupertonicVoices.DEFAULT_SID))
					Snackbar.make(viewBinding.root, R.string.text_reader_supertonic_installed, Snackbar.LENGTH_LONG).show()
					if (startSpeechAfterInstall) {
						if (dialog.isShowing) {
							dialog.dismiss()
						}
						startSpeech()
					} else {
						TextSpeechService.instance?.setSupertonicVoice(SupertonicVoices.DEFAULT_SID, tag)
						if (dialog.isShowing) {
							syncSupertonicCard(SupertonicModelManager.state.value)
							rebuildVoiceRows()
						}
					}
				} else if (dialog.isShowing) {
					syncSupertonicCard(SupertonicModelManager.state.value)
				}
			}
		}

		binding.buttonSupertonicCancel.setOnClickListener {
			downloadJob?.cancel()
			downloadJob = null
			syncSupertonicCard(SupertonicDownloadState.Idle)
		}

		binding.buttonSupertonicRemove.setOnClickListener {
			val activeSvc = TextSpeechService.instance
			confirmDeleteSupertonic(activeSvc) {
				if (dialog.isShowing) {
					dialog.dismiss()
				}
			}
		}

		observeJob = lifecycleScope.launch {
			SupertonicModelManager.state.collect { st ->
				if (dialog.isShowing) {
					syncSupertonicCard(st)
				}
			}
		}
		dialog.setOnDismissListener {
			observeJob?.cancel()
			updateVoiceChip()
		}

		syncSupertonicCard(SupertonicModelManager.state.value)
		rebuildVoiceRows()
		dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
		dialog.show()
	}

	private fun confirmDeleteSupertonic(svc: TextSpeechService?, onDeleted: (() -> Unit)? = null) {
		val mb = (SupertonicModelManager.installedSizeBytes(applicationContext) / (1024L * 1024L))
			.toInt()
			.coerceAtLeast(1)
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.text_reader_supertonic_delete)
			.setMessage(getString(R.string.text_reader_supertonic_delete_confirm, mb))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.remove) { _, _ ->
				SupertonicModelManager.deleteModel(applicationContext)
				svc?.onSupertonicDeleted() ?: SupertonicSpeechEngine.releaseSharedModel()
				stopTools()
				Snackbar.make(viewBinding.root, R.string.text_reader_supertonic_deleted, Snackbar.LENGTH_SHORT).show()
				onDeleted?.invoke()
			}
			.show()
	}

	// ---- sleep timer -------------------------------------------------------------------------------------------------

	private fun showSleepDialog() {
		TextReaderDialogs.showSleepTimer(
			context = this,
			current = sleepState?.option ?: SleepOption.OFF,
			subtitle = viewBinding.labelSleep.text?.toString()?.takeIf { it.isNotBlank() },
			onPick = ::startSleepTimer,
		)
	}

	private fun startSleepTimer(option: SleepOption) {
		if (tool == Tool.NONE) return
		sleepJob?.cancel()
		sleepJob = null
		val state = SleepTimer.start(option, SystemClock.elapsedRealtime())
		sleepState = state
		showSleepLabel()
		if (state == null || state.option == SleepOption.END_OF_CHAPTER) return
		sleepJob = lifecycleScope.launch {
			while (true) {
				val now = SystemClock.elapsedRealtime()
				if (SleepTimer.hasEnded(state, now)) {
					stopTools()
					Toast.makeText(this@TextReaderActivity, R.string.text_reader_sleep_done, Toast.LENGTH_SHORT).show()
					return@launch
				}
				showSleepLabel()
				delay(1000)
			}
		}
	}

	private fun clearSleepTimer() {
		sleepJob?.cancel()
		sleepJob = null
		sleepState = null
		if (hasViewBinding()) {
			showSleepLabel()
		}
	}

	private fun showSleepLabel() {
		val state = sleepState
		val text = when {
			state == null -> ""
			state.option == SleepOption.END_OF_CHAPTER -> getString(R.string.text_reader_sleep_at_chapter_end)
			else -> getString(
				R.string.text_reader_sleep_remaining,
				SleepTimer.format(SleepTimer.remainingMs(state, SystemClock.elapsedRealtime()) ?: 0L),
			)
		}
		viewBinding.labelSleep.text = text
		viewBinding.labelSleep.isVisible = text.isNotEmpty()
	}

	// ---- search, highlights, notes, and footnotes --------------------------------------------------------------------

	private fun chapterHighlightsFor(chapterId: Long?): List<TextHighlight> {
		if (chapterId == null) return emptyList()
		return viewModel.highlights.value.filter { it.chapterId == chapterId }
	}

	private fun refreshHighlights() {
		if (!isPageReady || !hasViewBinding()) return
		val list = chapterHighlightsFor(shown?.chapter?.id)
		scrollAdapter.updateHighlights(list)
		pageAdapter.updateHighlights(list)
	}

	private fun showMarkTemporarily(mark: TextMark) {
		activeMark = mark
		scrollAdapter.updateActiveMark(mark)
		pageAdapter.updateActiveMark(mark)
		jumpToBlock(mark.startBlock, mark.startOffset, centered = true)
		scheduleClearMark()
	}

	private fun scheduleClearMark() {
		markClearJob?.cancel()
		markClearJob = lifecycleScope.launch {
			delay(3000)
			activeMark = null
			if (hasViewBinding()) {
				scrollAdapter.updateActiveMark(null)
				pageAdapter.updateActiveMark(null)
			}
		}
	}

	// ---- inline top search bar ---------------------------------------------------------------------------------------

	private fun setUpInlineSearch() {
		val accent = MaterialColors.getColor(viewBinding.root, androidx.appcompat.R.attr.colorPrimary)
		val selectedBg = MaterialColors.getColor(viewBinding.root, com.google.android.material.R.attr.colorSecondaryContainer)

		class HitVH(val item: ItemTextSearchResultBinding) : RecyclerView.ViewHolder(item.root)

		val adapter = object : RecyclerView.Adapter<HitVH>() {
			override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
				HitVH(ItemTextSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false))

			override fun getItemCount() = searchHits.size

			override fun onBindViewHolder(holder: HitVH, position: Int) {
				val hit = searchHits[position]
				val isCurrent = position == searchHitIndex
				holder.item.textChapter.text = chapterTitle(hit.chapterIndex, hit.chapter)
				holder.item.textSnippet.text = TextReaderDialogs.snippetText(hit.match.snippet, accent)
				holder.item.root.setCardBackgroundColor(if (isCurrent) selectedBg else Color.TRANSPARENT)
				holder.item.root.setOnClickListener {
					selectSearchHit(position, collapseResults = true)
				}
			}
		}
		searchAdapter = adapter

		viewBinding.listSearchResults.apply {
			layoutManager = LinearLayoutManager(this@TextReaderActivity)
			this.adapter = adapter
			// Grows with the results up to a cap; resetSearchListHeight lets it shrink again for fewer of them
			addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
				val maxH = searchListMaxHeight(v)
				if (v.height > maxH && v.layoutParams.height != maxH) {
					v.post { v.layoutParams = v.layoutParams.apply { height = maxH } }
				}
			}
		}

		viewBinding.buttonSearchClose.setOnClickListener { closeInlineSearch() }
		viewBinding.buttonSearchClear.setOnClickListener {
			viewBinding.editSearch.text?.clear()
			viewBinding.editSearch.requestFocus()
			showSoftKeyboard(viewBinding.editSearch)
		}
		viewBinding.buttonSearchPrev.setOnClickListener {
			if (searchHits.isNotEmpty()) {
				val next = if (searchHitIndex <= 0) searchHits.lastIndex else searchHitIndex - 1
				selectSearchHit(next, collapseResults = true)
			}
		}
		viewBinding.buttonSearchNext.setOnClickListener {
			if (searchHits.isNotEmpty()) {
				val next = (searchHitIndex + 1) % searchHits.size
				selectSearchHit(next, collapseResults = true)
			}
		}
		viewBinding.editSearch.setOnClickListener {
			if (searchHits.isNotEmpty()) {
				viewBinding.searchResults.isVisible = true
				if (searchHitIndex >= 0) {
					viewBinding.listSearchResults.scrollToPosition(searchHitIndex)
				}
			}
		}
		viewBinding.editSearch.setOnEditorActionListener { _, actionId, _ ->
			if (actionId == EditorInfo.IME_ACTION_SEARCH) {
				runInlineSearch(viewBinding.editSearch.text?.toString().orEmpty(), immediate = true)
				hideSoftKeyboard(viewBinding.editSearch)
				true
			} else {
				false
			}
		}
		viewBinding.editSearch.doAfterTextChanged { editable ->
			if (!isSearchOpen) return@doAfterTextChanged
			val q = editable?.toString().orEmpty()
			viewBinding.buttonSearchClear.isVisible = q.isNotEmpty()
			runInlineSearch(q, immediate = false)
		}
	}

	/** At most 45% of the screen, and never under the keyboard while it is up. */
	private fun searchListMaxHeight(list: View): Int {
		val density = resources.displayMetrics.density
		val screenH = viewBinding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
		var maxH = (screenH * 0.45f).roundToInt()
		if (imeBottomPx > 0) {
			val loc = IntArray(2)
			list.getLocationInWindow(loc)
			val room = screenH - imeBottomPx - loc[1] - (8 * density).roundToInt()
			maxH = minOf(maxH, room.coerceAtLeast((120 * density).roundToInt()))
		}
		return maxH
	}

	private fun resetSearchListHeight() {
		if (!hasViewBinding()) return
		val list = viewBinding.listSearchResults
		if (list.layoutParams.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
			list.layoutParams = list.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
		}
	}

	private fun openInlineSearch() {
		if (viewModel.chapters.isEmpty()) return
		isSearchOpen = true
		searchBackCallback.isEnabled = true
		isUiVisible = false
		viewBinding.toolbar.isVisible = false
		viewBinding.labelTime.isVisible = false
		viewBinding.toolbarDocked.isVisible = false
		viewBinding.infoBar.isVisible = false
		viewBinding.appbarTop.isVisible = true
		viewBinding.searchBar.isVisible = true
		viewBinding.searchResults.isVisible = searchHits.isNotEmpty()
		systemUiController.setSystemUiVisible(true)
		viewBinding.root.requestApplyInsets()
		updateTtsButton()
		viewBinding.editSearch.requestFocus()
		showSoftKeyboard(viewBinding.editSearch)
	}

	private fun closeInlineSearch() {
		if (!isSearchOpen) return
		searchJob?.cancel()
		searchJob = null
		searchToken++
		isSearchOpen = false
		searchBackCallback.isEnabled = false
		searchHits = emptyList()
		searchHitIndex = -1
		searchAdapter?.notifyDataSetChanged()
		viewBinding.editSearch.text?.clear()
		viewBinding.progressSearch.isVisible = false
		viewBinding.labelSearchCount.isVisible = false
		viewBinding.buttonSearchClear.isVisible = false
		viewBinding.buttonSearchPrev.isEnabled = false
		viewBinding.buttonSearchNext.isEnabled = false
		viewBinding.searchResults.isVisible = false
		viewBinding.searchBar.isVisible = false
		viewBinding.toolbar.isVisible = true
		hideSoftKeyboard(viewBinding.editSearch)
		setUiVisible(false)
	}

	private fun runInlineSearch(rawQuery: String, immediate: Boolean) {
		val query = rawQuery.trim()
		searchJob?.cancel()
		val token = ++searchToken
		if (query.length < BookSearch.MIN_QUERY_LENGTH) {
			searchHits = emptyList()
			searchHitIndex = -1
			searchAdapter?.notifyDataSetChanged()
			viewBinding.progressSearch.isVisible = false
			viewBinding.labelSearchCount.isVisible = false
			viewBinding.buttonSearchPrev.isEnabled = false
			viewBinding.buttonSearchNext.isEnabled = false
			viewBinding.searchResults.isVisible = false
			return
		}
		searchJob = lifecycleScope.launch {
			if (!immediate) {
				delay(250)
			}
			viewBinding.progressSearch.isVisible = true
			viewBinding.labelSearchCount.isVisible = false
			val outcome = try {
				viewModel.search(query)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				BookSearchOutcome(emptyList(), searched = 0, skipped = 0, truncated = false)
			}
			if (token != searchToken || !isSearchOpen || !hasViewBinding()) return@launch
			viewBinding.progressSearch.isVisible = false
			searchHits = outcome.hits
			searchHitIndex = -1
			resetSearchListHeight()
			searchAdapter?.notifyDataSetChanged()
			viewBinding.listSearchResults.scrollToPosition(0)
			viewBinding.labelSearchHeader.text = TextReaderDialogs.searchHeader(this@TextReaderActivity, outcome)
			viewBinding.searchResults.isVisible = true
			val hasHits = searchHits.isNotEmpty()
			viewBinding.buttonSearchPrev.isEnabled = hasHits
			viewBinding.buttonSearchNext.isEnabled = hasHits
			viewBinding.labelSearchCount.isVisible = hasHits
			if (hasHits) {
				viewBinding.labelSearchCount.text = "0 / ${searchHits.size}"
			}
		}
	}

	private fun selectSearchHit(index: Int, collapseResults: Boolean) {
		val hit = searchHits.getOrNull(index) ?: return
		searchHitIndex = index
		searchAdapter?.notifyDataSetChanged()
		viewBinding.labelSearchCount.isVisible = true
		viewBinding.labelSearchCount.text = "${index + 1} / ${searchHits.size}"
		if (collapseResults) {
			viewBinding.searchResults.isVisible = false
			hideSoftKeyboard(viewBinding.editSearch)
		}
		openSearchHit(hit)
	}

	private fun showSoftKeyboard(view: View) {
		val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
		view.post { imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT) }
	}

	private fun hideSoftKeyboard(view: View) {
		val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
		imm.hideSoftInputFromWindow(view.windowToken, 0)
	}

	private fun openSearchHit(hit: BookSearchHit) {
		stopTools()
		val match = hit.match
		val mark = TextMark(match.block, match.start, match.block, match.end)
		if (shown?.index == hit.chapterIndex && isPageReady) {
			showMarkTemporarily(mark)
		} else {
			viewModel.openMatch(hit.chapterIndex, mark)
		}
	}

	private fun showHighlights() {
		val chapters = viewModel.chapters
		TextReaderDialogs.showHighlights(
			context = this,
			highlights = viewModel.highlights.value,
			chapterTitle = { highlight ->
				val index = chapters.indexOfFirst { it.id == highlight.chapterId }
				if (index >= 0) chapterTitle(index, chapters[index]) else getString(R.string.chapters)
			},
			onPick = { highlight ->
				stopTools()
				if (shown?.chapter?.id == highlight.chapterId && isPageReady) {
					showMarkTemporarily(
						TextMark(highlight.startBlock, highlight.startOffset, highlight.endBlock, highlight.endOffset),
					)
				} else {
					viewModel.openHighlight(highlight)
				}
			},
			onDelete = { highlight ->
				viewModel.deleteHighlight(highlight.id)
			},
		)
	}

	private fun onHighlightTapped(highlightId: Long) {
		val highlight = viewModel.highlights.value.firstOrNull { it.id == highlightId } ?: return
		TextReaderDialogs.showHighlightEditor(
			context = this,
			quote = highlight.quote,
			initialColor = highlight.color,
			initialNote = highlight.note,
			startWithNote = false,
			canDelete = true,
			onSave = { color, note ->
				if (color != highlight.color) {
					viewModel.setHighlightColor(highlight.id, color)
				}
				if (note != highlight.note) {
					viewModel.setHighlightNote(highlight.id, note)
				}
			},
			onDelete = { viewModel.deleteHighlight(highlight.id) },
		)
	}

	private fun onNativeLinkClicked(url: String, linkType: String?, linkRole: String?) {
		if (url.isEmpty()) return
		val fragment = BookPaths.fragmentOf(url)
		if (fragment != null && isSamePage(url)) {
			val decoded = Footnotes.decodeFragment(fragment)
			val note = shownChapter?.footnotesById?.get(decoded)
			if (note != null && Footnotes.isFootnoteLink(linkType, linkRole, note.target)) {
				TextReaderDialogs.showFootnote(this, note.text) {
					jumpToAnchor(fragment)
				}
				return
			}
			jumpToAnchor(fragment)
			return
		}
		followLink(url, linkType, linkRole)
	}

	private fun isSamePage(url: String): Boolean = when (val location = shownLocation) {
		ChapterLocation.Remote -> url.substringBefore('#') == RemoteText.PAGE_URL
		is ChapterLocation.Entry -> BookPaths.entryOf(url) == location.source.entryPath
		null -> false
	}

	private fun followLink(url: String, linkType: String? = null, linkRole: String? = null) {
		if (BookPaths.isFontUrl(url)) return
		val location = shownLocation
		if (location == ChapterLocation.Remote) {
			if (url.substringBefore('#') == RemoteText.PAGE_URL) {
				BookPaths.fragmentOf(url)?.let(::jumpToAnchor)
				return
			}
			openChapterOrWeb(url)
			return
		}
		val entry = BookPaths.entryOf(url)
		if (entry == null) {
			openChapterOrWeb(url)
			return
		}
		val fragment = BookPaths.fragmentOf(url)
		val source = (location as? ChapterLocation.Entry)?.source
		if (entry == source?.entryPath) {
			fragment?.let(::jumpToAnchor)
			return
		}
		val index = viewModel.findChapterByEntry(entry)
		if (fragment == null || source == null) {
			if (index >= 0) {
				viewModel.openChapter(index, fragment)
			}
			return
		}
		lifecycleScope.launch {
			val note = withContext(Dispatchers.IO) { readNote(source.filePath, entry, fragment) }
			if (note != null && Footnotes.isFootnoteLink(linkType, linkRole, note.target)) {
				TextReaderDialogs.showFootnote(this@TextReaderActivity, note.text, index.takeIf { it >= 0 }?.let {
					{ viewModel.openChapter(it, fragment) }
				})
			} else if (index >= 0) {
				viewModel.openChapter(index, fragment)
			}
		}
	}

	private fun readNote(filePath: String, entry: String, fragment: String): Footnotes.Found? = try {
		val zip = openArchive(filePath)
		val zipEntry = zip.getEntry(entry)
		if (zipEntry == null) {
			null
		} else {
			val html = zip.getInputStream(zipEntry).use { it.readBytes() }.toString(Charsets.UTF_8)
			Footnotes.find(html, Footnotes.decodeFragment(fragment))
		}
	} catch (e: Exception) {
		null
	}

	private fun openChapterOrWeb(url: String) {
		lifecycleScope.launch {
			val match = viewModel.findChapterLink(url)
			if (match == null) {
				openIfWeb(url)
				return@launch
			}
			if (match.chapterId == shown?.chapter?.id) {
				match.fragment?.let(::jumpToAnchor)
				return@launch
			}
			val index = viewModel.indexOfChapter(match.chapterId)
			if (index >= 0) {
				viewModel.openChapter(index, match.fragment)
			} else {
				openIfWeb(url)
			}
		}
	}

	private fun openIfWeb(url: String) {
		val scheme = Uri.parse(url).scheme
		if ((scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)) &&
			BookPaths.entryOf(url) == null
		) {
			openExternal(url)
		}
	}

	private fun openExternal(url: String) {
		try {
			startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
		} catch (_: Exception) {
		}
	}

	private companion object {

		/** The player card is no wider than this, centred, on tablets and in landscape */
		const val PLAYER_MAX_WIDTH_DP = 560
	}
}
