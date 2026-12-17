package org.koitharu.kotatsu.reader.domain.pace

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** A closed stretch of webtoon reading: speed in image widths per second, and the chapter it ended in. */
data class WebtoonWindow(val rate: Float, val chapterId: Long)

/**
 * Learns how fast the reader reads, from how they move through the pages by hand.
 *
 * Pure: time is passed in (milliseconds on any monotonic clock) and never read. The caller says when the
 * clock runs ([setClockRunning]); nothing that happens while it is stopped counts.
 *
 * Webtoon: scroll distance, in image widths, is gathered into windows of about [WINDOW_ACTIVE_MS] of active
 * time; each window that looks like plain reading gives one rate. Paged: the time spent on a page that the
 * reader then left for the next one.
 */
class PaceEstimator(
	webtoonWindows: List<WebtoonWindow> = emptyList(),
	pagedStays: List<Float> = emptyList(),
	private val log: ((String) -> Unit)? = null,
) {

	private val windows = ArrayDeque<WebtoonWindow>(webtoonWindows.takeLast(MAX_WINDOWS))
	private val stays = ArrayDeque<Float>(pagedStays.takeLast(MAX_STAYS))

	/** Counts up on every change of the stored data, so a caller can tell whether there is anything to save. */
	var revision = 0
		private set

	private var clockRunning = false

	// Webtoon: the window being filled
	private var lastEventMs = -1L
	private val recentGaps = ArrayDeque<Long>()
	private var activeMs = 0L
	private var forward = 0.0
	private var backward = 0.0
	private var skipped = false
	private var spansChapters = false
	private var hasEvents = false
	private val recentMoves = ArrayDeque<Pair<Long, Double>>()
	private var recentMovesSum = 0.0
	private var currentChapter: Long? = null

	// Paged
	private var pagedChapter: Long? = null
	private var pagedPage = -1
	private var pageShownAt = 0L
	private var stayTainted = true
	private val recentStays = ArrayDeque<Long>()

	val webtoonData: List<WebtoonWindow>
		get() = windows.toList()

	val pagedData: List<Float>
		get() = stays.toList()

	val isWebtoonReady: Boolean
		get() = windows.size >= READY_WINDOWS && windows.map { it.chapterId }.distinct().size >= READY_CHAPTERS

	val isPagedReady: Boolean
		get() = stays.size >= READY_STAYS

	/** Image widths per second, or null while there is nothing to go on. */
	val webtoonRate: Double?
		get() = trimmedGeometricMean(windows.map { it.rate.toDouble() })

	/** Seconds per page, or null while there is nothing to go on. */
	val pagedSeconds: Double?
		get() = trimmedGeometricMean(stays.map { it.toDouble() })

	fun setClockRunning(running: Boolean, nowMs: Long) {
		if (clockRunning == running) {
			return
		}
		if (!running && lastEventMs >= 0L) {
			// The time since the last scroll went on reading what that scroll brought into view
			val gap = (nowMs - lastEventMs).coerceAtLeast(0L)
			activeMs += if (gap <= MIN_IDLE_CAP_MS) gap else minOf(gap, idleCap(recentGaps))
		}
		clockRunning = running
		lastEventMs = -1L
		recentMoves.clear()
		recentMovesSum = 0.0
		// Whatever the reader did while it was stopped says nothing about a page's stay
		stayTainted = true
	}

	fun onChapterChanged(chapterId: Long) {
		val previous = currentChapter
		currentChapter = chapterId
		if (previous != null && previous != chapterId && hasEvents) {
			spansChapters = true
		}
	}

	/**
	 * @param deltaWidths scroll, forward positive, in widths of the list the pages are fitted to
	 * @param viewportWidths the height of that list in the same unit
	 */
	fun onScroll(nowMs: Long, deltaWidths: Double, viewportWidths: Double) {
		if (!clockRunning || deltaWidths == 0.0 || !deltaWidths.isFinite() || !viewportWidths.isFinite()) {
			return
		}
		if (lastEventMs >= 0L) {
			val gap = (nowMs - lastEventMs).coerceAtLeast(0L)
			activeMs += if (gap <= MIN_IDLE_CAP_MS) gap else minOf(gap, idleCap(recentGaps))
			recentGaps.addLast(gap)
			while (recentGaps.size > GAP_HISTORY) recentGaps.removeFirst()
		}
		lastEventMs = nowMs
		hasEvents = true
		val absDelta = abs(deltaWidths)
		if (deltaWidths > 0) forward += deltaWidths else backward -= deltaWidths
		recentMoves.addLast(nowMs to absDelta)
		recentMovesSum += absDelta
		while (recentMoves.isNotEmpty() && nowMs - recentMoves.first().first > SKIP_WINDOW_MS) {
			recentMovesSum -= recentMoves.removeFirst().second
		}
		if (recentMoves.isEmpty()) {
			recentMovesSum = 0.0
		}
		if (recentMovesSum > SKIP_VIEWPORTS * viewportWidths) {
			skipped = true
		}
		if (activeMs >= WINDOW_ACTIVE_MS) {
			closeWindow()
		}
	}

	private fun closeWindow() {
		val seconds = activeMs / 1000.0
		val rate = (forward - backward) / seconds
		val reason = when {
			spansChapters -> "spans a chapter change"
			skipped -> "skipping"
			backward > BACKWARD_LIMIT * forward -> "re-reading"
			rate <= 0.0 || !rate.isFinite() -> "no progress"
			else -> null
		}
		log?.invoke(
			"window rate=%.4f widths/s active=%.1fs %s".format(
				rate, seconds, reason?.let { "dropped: $it" } ?: "kept",
			),
		)
		if (reason == null) {
			windows.addLast(WebtoonWindow(rate.toFloat(), currentChapter ?: 0L))
			while (windows.size > MAX_WINDOWS) windows.removeFirst()
			revision++
			logEstimate()
		}
		activeMs = 0L
		forward = 0.0
		backward = 0.0
		skipped = false
		spansChapters = false
		hasEvents = false
		recentMoves.clear()
		recentMovesSum = 0.0
	}

	/** A page of a paged reader came on screen. */
	fun onPageShown(nowMs: Long, chapterId: Long, page: Int) {
		if (pagedChapter == chapterId && pagedPage == page) {
			return
		}
		val isNext = pagedChapter == chapterId && page == pagedPage + 1
		if (isNext && clockRunning && !stayTainted) {
			recordStay(nowMs - pageShownAt)
		}
		pagedChapter = chapterId
		pagedPage = page
		pageShownAt = nowMs
		stayTainted = !clockRunning
	}

	private fun recordStay(stayMs: Long) {
		if (stayMs < MIN_STAY_MS) {
			log?.invoke("page stay %.2fs ignored: too short".format(stayMs / 1000.0))
			return
		}
		if (stayMs > idleCap(recentStays)) {
			log?.invoke("page stay %.1fs discarded: idle".format(stayMs / 1000.0))
			return
		}
		recentStays.addLast(stayMs)
		while (recentStays.size > GAP_HISTORY) recentStays.removeFirst()
		stays.addLast(stayMs / 1000f)
		while (stays.size > MAX_STAYS) stays.removeFirst()
		revision++
		log?.invoke("page stay %.2fs kept".format(stayMs / 1000.0))
		logEstimate()
	}

	private fun logEstimate() {
		log?.invoke(
			"estimate webtoon=%s widths/s (%d windows, ready=%b) paged=%s s/page (%d stays, ready=%b)".format(
				webtoonRate?.let { "%.4f".format(it) } ?: "-", windows.size, isWebtoonReady,
				pagedSeconds?.let { "%.2f".format(it) } ?: "-", stays.size, isPagedReady,
			),
		)
	}

	companion object {

		const val WINDOW_ACTIVE_MS = 20_000L
		const val MAX_WINDOWS = 50
		const val MAX_STAYS = 80
		const val READY_WINDOWS = 15
		const val READY_CHAPTERS = 2
		const val READY_STAYS = 25
		const val MIN_STAY_MS = 800L
		private const val MIN_IDLE_CAP_MS = 30_000L
		private const val MAX_IDLE_CAP_MS = 90_000L
		private const val GAP_HISTORY = 20
		private const val SKIP_WINDOW_MS = 1_500L
		private const val SKIP_VIEWPORTS = 2.0
		private const val BACKWARD_LIMIT = 0.25
		private const val TRIM = 0.2

		/** What one gap, or one stay, may add to the active time: 3x the usual one, between 30 and 90 s. */
		private fun idleCap(recent: Collection<Long>): Long {
			if (recent.isEmpty()) {
				return MIN_IDLE_CAP_MS
			}
			val sorted = recent.sorted()
			val median = sorted[sorted.size / 2]
			return (3 * median).coerceIn(MIN_IDLE_CAP_MS, MAX_IDLE_CAP_MS)
		}

		/** exp of the mean of the logs, the lowest and highest fifth left out. */
		fun trimmedGeometricMean(values: List<Double>): Double? {
			val logs = values.filter { it > 0.0 && it.isFinite() }.map { ln(it) }.sorted()
			if (logs.isEmpty()) {
				return null
			}
			val trim = (logs.size * TRIM).toInt()
			val kept = logs.subList(trim, logs.size - trim)
			return exp(kept.average())
		}
	}
}
