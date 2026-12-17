package org.koitharu.kotatsu.reader.ui

import android.content.res.Resources
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.util.ext.resolveDp
import org.koitharu.kotatsu.reader.domain.pace.AutoscrollPace
import org.koitharu.kotatsu.reader.domain.pace.PaceReading
import kotlin.math.roundToLong

private const val MAX_DELAY = 32f
private const val MAX_SWITCH_DELAY = 10_000L

// The ends of the speed slider (see view_scroll_timer.xml): what the learned pace is kept between
private const val SLIDER_MIN = 0.000001f
private const val SLIDER_MAX = 0.97f
private const val INTERACTION_SKIP_MS = 2_000L
private const val NOT_RESUMED_RECHECK_MS = 500L
private const val FRAME_INTERVAL_HEADROOM_FACTOR = 0.87f

/**
 * Autoscroll. Continuous readers (webtoon) are moved once per display frame; paged readers are not
 * ticked at all, they just count un-paused time and turn the page when [pageSwitchDelay] has passed.
 */
class ScrollTimer @AssistedInject constructor(
	@Assisted resources: Resources,
	@Assisted private val listener: ReaderControlDelegate.OnInteractionListener,
	@Assisted private val lifecycleOwner: LifecycleOwner,
	@Assisted private val paceTracker: ReadingPaceTracker,
	@Assisted private val readerWidth: () -> Int,
	settings: AppSettings,
) {

	private val coroutineScope = lifecycleOwner.lifecycleScope
	private val choreographer by lazy(LazyThreadSafetyMode.NONE) { Choreographer.getInstance() }
	private val frameMath = AutoscrollFrameMath()
	private val frameCallback = Choreographer.FrameCallback { onFrame(it) }
	private var pagedJob: Job? = null
	private var resumeJob: Job? = null
	private var frameCallbackPosted = false
	private var lastFrameNanos = 0L
	private var pendingElapsedNanos = 0L
	private var lastReportedMoving = false
	private var lastReportedTargetHz = -1f
	private var speed = 0f
	private var sliderVelocity = 0f
	private var isPaced = false
	private var learnedRate: Double? = null
	private var learnedPagedMs: Long? = null
	private var isPaged = false
	private var sliderPageDelay = 0L
	private var resumeAt = 0L
	private var isTouchDown = false
	private val isRunning = MutableStateFlow(false)
	private val pokes = Channel<Unit>(Channel.CONFLATED)
	private val pixelsPerDp = resources.resolveDp(1)
	private val minVelocity = velocityFor(SLIDER_MIN)
	private val maxVelocity = velocityFor(SLIDER_MAX)

	var pageSwitchDelay: Long = 100L
		private set

	/** Notifies the reader refresh-rate controller when smooth pixel autoscroll starts, changes tier, or stops. */
	var onAutoscrollRateChanged: ((moving: Boolean, velocityPxPerSec: Float) -> Unit)? = null

	/** Supplies the display-aligned target Hz (e.g. 24/30/40/60 Hz, or 0 for peak) for the current velocity. */
	var targetHzProvider: ((velocityPxPerSec: Float) -> Float)? = null

	val isActive: StateFlow<Boolean>
		get() = isRunning

	init {
		settings.observeAsFlow(AppSettings.KEY_READER_AUTOSCROLL_SPEED) {
			readerAutoscrollSpeed
		}.flowOn(Dispatchers.Default)
			.onEach {
				onSpeedChanged(it)
			}.launchIn(coroutineScope)
		settings.observeAsFlow(AppSettings.KEY_READER_AUTOSCROLL_PACE) {
			isReaderAutoscrollPaced
		}.flowOn(Dispatchers.Default)
			.onEach {
				isPaced = it
				applySpeed()
			}.launchIn(coroutineScope)
		lifecycleOwner.lifecycle.addObserver(
			LifecycleEventObserver { _, event ->
				when (event) {
					Lifecycle.Event.ON_START,
					Lifecycle.Event.ON_STOP -> restart()

					Lifecycle.Event.ON_RESUME -> {
						pokes.trySend(Unit)
						if (!isPaged && shouldRun() && !frameCallbackPosted && !isTouchDown) {
							scheduleFrameResume()
						}
					}

					Lifecycle.Event.ON_PAUSE -> pokes.trySend(Unit)

					else -> Unit
				}
			},
		)
	}

	/** What has been learned of the reader's pace on a continuous reader, and how far the learning is. */
	fun webtoonPace(): PaceReading = paceTracker.webtoonPace()

	/** What has been learned of the reader's pace on a paged reader, and how far the learning is. */
	fun pagedPace(): PaceReading = paceTracker.pagedPace()

	fun setActive(value: Boolean) {
		if (isRunning.value != value) {
			isRunning.value = value
			restart()
		}
	}

	fun onUserInteraction() {
		resumeAt = SystemClock.elapsedRealtime() + INTERACTION_SKIP_MS
		pokes.trySend(Unit)
		if (!isPaged && shouldRun() && !frameCallbackPosted && !isTouchDown) {
			scheduleFrameResume()
		}
	}

	fun onTouchEvent(event: MotionEvent) {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				isTouchDown = true
				resumeJob?.cancel()
				resumeJob = null
				pokes.trySend(Unit)
			}

			MotionEvent.ACTION_UP,
			MotionEvent.ACTION_CANCEL -> {
				isTouchDown = false
				resumeAt = SystemClock.elapsedRealtime() + INTERACTION_SKIP_MS
				pokes.trySend(Unit)
				if (!isPaged && shouldRun() && !frameCallbackPosted) {
					scheduleFrameResume()
				}
			}
		}
	}

	private fun onSpeedChanged(value: Float) {
		speed = value
		applySpeed()
	}

	/** Takes in the slider speed, whether to follow the learned pace, and what has been learned so far. */
	private fun applySpeed() {
		val wasStopped = !hasSpeed()
		refreshLearned()
		if (speed <= 0f) {
			sliderPageDelay = 0L
			sliderVelocity = 0f
		} else {
			sliderPageDelay = (MAX_SWITCH_DELAY * (1f - speed)).roundToLong()
			sliderVelocity = velocityFor(speed)
		}
		pageSwitchDelay = learnedPagedMs ?: sliderPageDelay
		if (wasStopped != !hasSpeed()) {
			restart()
		} else {
			pokes.trySend(Unit)
		}
	}

	/** One dp every (32 * factor) ms, as it always was */
	private fun velocityFor(value: Float): Float {
		val delayMs = (MAX_DELAY * (1f - value)).coerceAtLeast(1f)
		return 1000f / delayMs * pixelsPerDp
	}

	/**
	 * Learning stops while autoscroll runs, so this only changes between one run and the next: it is looked at
	 * when the speed or the setting changes and when autoscroll starts.
	 */
	private fun refreshLearned() {
		if (isPaced) {
			learnedRate = paceTracker.webtoonPace().value
			learnedPagedMs = paceTracker.pagedPace().value?.let(AutoscrollPace::pagedDelayMs)
		} else {
			learnedRate = null
			learnedPagedMs = null
		}
		pageSwitchDelay = learnedPagedMs ?: sliderPageDelay
	}

	/** The width is read each time, so that turning the phone is followed. */
	private fun currentVelocity(): Float {
		val rate = learnedRate ?: return sliderVelocity
		return AutoscrollPace.webtoonVelocity(rate, readerWidth(), minVelocity, maxVelocity) ?: sliderVelocity
	}

	private fun hasSpeed(): Boolean = speed > 0f || learnedRate != null || learnedPagedMs != null

	private fun shouldRun(): Boolean {
		return isRunning.value && hasSpeed() && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
	}

	private fun restart() {
		refreshLearned()
		choreographer.removeFrameCallback(frameCallback)
		frameCallbackPosted = false
		resumeJob?.cancel()
		resumeJob = null
		pagedJob?.cancel()
		pagedJob = null
		resumeAt = 0L
		frameMath.reset()
		lastFrameNanos = 0L
		pendingElapsedNanos = 0L
		notifyAutoscrollState(moving = false, velocity = 0f)
		if (!shouldRun()) {
			return
		}
		if (isPaged) {
			startPaged()
		} else {
			postFrame()
		}
	}

	private fun postFrame() {
		if (!frameCallbackPosted) {
			resumeJob?.cancel()
			resumeJob = null
			frameCallbackPosted = true
			choreographer.postFrameCallback(frameCallback)
		}
	}

	private fun scheduleFrameResume() {
		resumeJob?.cancel()
		if (!shouldRun() || isPaged || isTouchDown) {
			resumeJob = null
			return
		}
		resumeJob = coroutineScope.launch {
			while (isActive && shouldRun() && !isPaged && !isTouchDown) {
				val remaining = resumeAt - SystemClock.elapsedRealtime()
				if (remaining > 0L) {
					delay(remaining)
				} else if (!listener.isReaderResumed()) {
					delay(NOT_RESUMED_RECHECK_MS)
				} else {
					lastFrameNanos = 0L
					frameMath.reset()
					postFrame()
					return@launch
				}
			}
		}
	}

	private fun onFrame(frameTimeNanos: Long) {
		frameCallbackPosted = false
		if (!shouldRun() || isPaged) {
			return
		}
		val moving = listener.isReaderResumed() && !isPaused()
		if (!moving) {
			// Stop ticking at display refresh rate (e.g. 120 Hz) while paused or obscured so
			// LTPO displays can drop refresh rate and the UI thread stays idle.
			lastFrameNanos = 0L
			pendingElapsedNanos = 0L
			frameMath.reset()
			notifyAutoscrollState(moving = false, velocity = 0f)
			if (!isTouchDown) {
				scheduleFrameResume()
			}
			return
		}
		val rawElapsed = if (lastFrameNanos == 0L) 0L else frameTimeNanos - lastFrameNanos
		lastFrameNanos = frameTimeNanos
		val velocity = currentVelocity()
		val targetHz = targetHzProvider?.invoke(velocity)
			?: ReaderRefreshRateController.selectAutoscrollHz(velocity, 120f)
		notifyAutoscrollState(moving = true, velocity = velocity, targetHz = targetHz)
		val elapsed = if (targetHz > 0f) {
			// Pace autoscroll at the selected integer VSYNC divisor (e.g. 24/30/40/60 Hz) even if
			// the display runs higher, avoiding empty 0-pixel wakes on slow reading crawls.
			val minIntervalNanos = ((1_000_000_000.0 / targetHz) * FRAME_INTERVAL_HEADROOM_FACTOR).toLong()
			val total = pendingElapsedNanos + rawElapsed
			if (total in 1L until minIntervalNanos) {
				pendingElapsedNanos = total
				postFrame()
				return
			}
			pendingElapsedNanos = 0L
			total
		} else {
			pendingElapsedNanos = 0L
			rawElapsed
		}
		frameMath.velocity = velocity
		val pixels = frameMath.step(elapsed, true)
		// With no speed on the slider and only a paged pace learned, nothing is scrolled, so ask if this is a paged reader
		val probe = pixels == 0 && frameMath.velocity == 0f && learnedPagedMs != null
		if ((pixels != 0 || probe) && !listener.scrollBy(pixels, false)) {
			// Nothing scrolls by pixels in this mode: pages are turned instead
			isPaged = true
			notifyAutoscrollState(moving = false, velocity = 0f, targetHz = 0f)
			startPaged()
			return
		}
		postFrame()
	}

	private fun notifyAutoscrollState(moving: Boolean, velocity: Float, targetHz: Float = 0f) {
		if (moving != lastReportedMoving || (moving && targetHz != lastReportedTargetHz)) {
			lastReportedMoving = moving
			lastReportedTargetHz = targetHz
			onAutoscrollRateChanged?.invoke(moving, velocity)
		}
	}

	private fun startPaged() {
		pagedJob?.cancel()
		pagedJob = coroutineScope.launch {
			var counted = 0L
			while (isActive) {
				val resumed = listener.isReaderResumed()
				val now = SystemClock.elapsedRealtime()
				if (!resumed || isTouchDown) {
					// A sheet closing over the reader sends no event here, so look again now and then
					withTimeoutOrNull(NOT_RESUMED_RECHECK_MS) { pokes.receive() }
					continue
				}
				if (resumeAt > now) {
					withTimeoutOrNull(resumeAt - now) { pokes.receive() }
					continue
				}
				if (pageSwitchDelay <= 0L) {
					// No speed for a paged reader (only a webtoon pace learned, the slider at zero): nothing is turned,
					// and a wait of zero would spin this loop on the main thread
					withTimeoutOrNull(NOT_RESUMED_RECHECK_MS) { pokes.receive() }
					continue
				}
				val remaining = (pageSwitchDelay - counted).coerceAtLeast(0L)
				val poked = withTimeoutOrNull(remaining) { pokes.receive() }
				if (poked != null) {
					counted += SystemClock.elapsedRealtime() - now
					continue
				}
				counted = 0L
				if (listener.scrollBy(0, false)) {
					// The reader became a continuous one
					isPaged = false
					postFrame()
					return@launch
				}
				listener.switchPageBy(1)
			}
		}
	}

	private fun isPaused(): Boolean {
		return isTouchDown || resumeAt > SystemClock.elapsedRealtime()
	}

	@AssistedFactory
	interface Factory {

		fun create(
			resources: Resources,
			lifecycleOwner: LifecycleOwner,
			listener: ReaderControlDelegate.OnInteractionListener,
			paceTracker: ReadingPaceTracker,
			readerWidth: () -> Int,
		): ScrollTimer
	}
}
