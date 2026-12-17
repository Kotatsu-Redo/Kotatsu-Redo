package org.koitharu.kotatsu.reader.ui

import android.os.SystemClock
import android.util.Log
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.reader.domain.pace.AutoscrollPace
import org.koitharu.kotatsu.reader.domain.pace.PaceEstimator
import org.koitharu.kotatsu.reader.domain.pace.PaceReading
import org.koitharu.kotatsu.reader.domain.pace.PaceStore

/** Implemented by the reader screen so that its fragments can reach the tracker. */
interface ReadingPaceHost {

	val paceTracker: ReadingPaceTracker
}

/**
 * Feeds a [PaceEstimator] from the reader, and keeps its clock stopped whenever what the reader does is
 * not them reading at their own pace. Silent: nothing here shows in the interface.
 */
class ReadingPaceTracker(
	private val store: PaceStore,
	private val isReaderResumed: () -> Boolean,
	private val now: () -> Long = SystemClock::elapsedRealtime,
) {

	private val estimator = PaceEstimator(
		webtoonWindows = store.loadWebtoon(),
		pagedStays = store.loadPaged(),
		log = if (BuildConfig.DEBUG) ({ Log.d(TAG, it) }) else null,
	)
	private var saved = estimator.revision
	// Incognito too, until the reader's first state says otherwise: nothing read in it may be learned
	private var stopped = Reason.LOADING.bit or Reason.UI_VISIBLE.bit or Reason.NOT_RESUMED.bit or Reason.INCOGNITO.bit

	private enum class Reason(val bit: Int) {
		NOT_RESUMED(1), UI_VISIBLE(2), TIMER_PANEL(4), LOADING(8), SCALING(16),
		AUTOSCROLL(32), INCOGNITO(64), PAGE_PENDING(128)
	}

	fun setUiVisible(value: Boolean) = set(Reason.UI_VISIBLE, value)

	fun setTimerPanelVisible(value: Boolean) = set(Reason.TIMER_PANEL, value)

	fun setLoading(value: Boolean) = set(Reason.LOADING, value)

	fun setScaling(value: Boolean) = set(Reason.SCALING, value)

	fun setAutoscrolling(value: Boolean) = set(Reason.AUTOSCROLL, value)

	fun setIncognito(value: Boolean) = set(Reason.INCOGNITO, value)

	/** A page on screen has no decoded image yet. */
	fun setPagePending(value: Boolean) = set(Reason.PAGE_PENDING, value)

	/** Re-reads whether the reader is on screen; the activity calls it when that may have changed. */
	fun refresh() = set(Reason.NOT_RESUMED, !isReaderResumed())

	fun onChapterChanged(chapterId: Long) = estimator.onChapterChanged(chapterId)

	/** True when no non-transient reason (incognito, autoscroll, UI visible, loading, scaling) blocks tracking. */
	val isAcceptingWebtoonScroll: Boolean
		get() = (stopped and (Reason.NOT_RESUMED.bit or Reason.PAGE_PENDING.bit).inv()) == 0

	/** [dy] pixels, forward positive, in a list [width] by [height] pixels. */
	fun onWebtoonScroll(dy: Int, width: Int, height: Int) {
		if (width <= 0 || (stopped and Reason.NOT_RESUMED.bit.inv()) != 0) {
			return
		}
		refresh()
		if (stopped != 0) {
			return
		}
		estimator.onScroll(now(), dy.toDouble() / width, height.toDouble() / width)
	}

	fun onPageShown(chapterId: Long, page: Int) {
		refresh()
		estimator.onPageShown(now(), chapterId, page)
	}

	/** Image widths per second once learned well enough to follow, otherwise how far along the learning is. */
	fun webtoonPace(): PaceReading = AutoscrollPace.reading(
		value = estimator.webtoonRate,
		isReady = estimator.isWebtoonReady,
		count = estimator.webtoonData.size,
		need = PaceEstimator.READY_WINDOWS,
	)

	/** Seconds per page once learned well enough to follow, otherwise how far along the learning is. */
	fun pagedPace(): PaceReading = AutoscrollPace.reading(
		value = estimator.pagedSeconds,
		isReady = estimator.isPagedReady,
		count = estimator.pagedData.size,
		need = PaceEstimator.READY_STAYS,
	)

	/** Writes what was learned since the last time, if anything. */
	fun persist() {
		if (estimator.revision != saved) {
			saved = estimator.revision
			store.save(estimator)
		}
	}

	private fun set(reason: Reason, value: Boolean) {
		val updated = if (value) stopped or reason.bit else stopped and reason.bit.inv()
		if (updated != stopped) {
			stopped = updated
			estimator.setClockRunning(stopped == 0, now())
		}
	}

	private companion object {

		const val TAG = "ReadingPace"
	}
}
