package org.koitharu.kotatsu.reader.domain.pace

import kotlin.math.roundToLong

/**
 * What the learned reading pace says about one kind of reader: the pace itself once there is enough to go on,
 * and otherwise how far along the learning is. [have] never reaches [need] until the pace is ready, so a
 * "9 of 15" shown to the reader is never "15 of 15" while it still waits for something else.
 */
data class PaceReading(val value: Double?, val have: Int, val need: Int) {

	val isReady: Boolean
		get() = value != null
}

/**
 * The arithmetic of autoscroll that follows the reader's own pace, free of Android so it can be tested.
 */
object AutoscrollPace {

	const val MIN_PAGED_DELAY_MS = 1_000L
	const val MAX_PAGED_DELAY_MS = 60_000L

	/** @param value the learned pace, used only when [isReady]; [count] is how much has been gathered of [need] */
	fun reading(value: Double?, isReady: Boolean, count: Int, need: Int): PaceReading {
		if (isReady && value != null && value > 0.0 && value.isFinite()) {
			return PaceReading(value, need, need)
		}
		return PaceReading(null, count.coerceIn(0, (need - 1).coerceAtLeast(0)), need)
	}

	/**
	 * @param widthsPerSecond the learned rate, in image widths per second
	 * @param widthPx the width of the reader now, read when this is computed so that a rotation is followed
	 * @param minVelocity the slowest the slider can make it, in pixels per second
	 * @param maxVelocity the fastest the slider can make it
	 * @return pixels per second, kept within what the slider could have asked for, or null when there is no width yet
	 */
	fun webtoonVelocity(widthsPerSecond: Double, widthPx: Int, minVelocity: Float, maxVelocity: Float): Float? {
		if (widthPx <= 0 || widthsPerSecond <= 0.0 || !widthsPerSecond.isFinite()) {
			return null
		}
		return (widthsPerSecond * widthPx).toFloat().coerceIn(minVelocity, maxVelocity)
	}

	/** Milliseconds a page stays, from the learned seconds per page, between one and sixty seconds. */
	fun pagedDelayMs(secondsPerPage: Double): Long {
		if (secondsPerPage <= 0.0 || !secondsPerPage.isFinite()) {
			return MIN_PAGED_DELAY_MS
		}
		return (secondsPerPage * 1000.0).roundToLong().coerceIn(MIN_PAGED_DELAY_MS, MAX_PAGED_DELAY_MS)
	}
}
