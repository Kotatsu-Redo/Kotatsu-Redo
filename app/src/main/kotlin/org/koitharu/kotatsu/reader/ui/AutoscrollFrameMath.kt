package org.koitharu.kotatsu.reader.ui

/**
 * The arithmetic of frame-driven autoscroll, kept free of Android so it can be tested.
 *
 * Each display frame the caller says how long it has been and whether scrolling is allowed right now; the
 * result is the whole number of pixels to scroll. The fractional rest is carried to the next frame, so the
 * total always follows velocity x time however the frames fall.
 */
class AutoscrollFrameMath {

	/** Full speed, in pixels per second. */
	var velocity: Float = 0f

	private var accumulator = 0f
	private var easeMs = 0f

	/** Forgets the carried fraction and starts the next movement from a standstill. */
	fun reset() {
		accumulator = 0f
		easeMs = 0f
	}

	/**
	 * @param elapsedNanos time since the previous frame; a stall longer than [MAX_ELAPSED_MS] counts as that
	 * @param moving false while the reader holds the page, or it is not on screen: stands still and, once
	 * moving again, eases in from zero
	 * @return whole pixels to scroll this frame
	 */
	fun step(elapsedNanos: Long, moving: Boolean): Int {
		if (!moving) {
			easeMs = 0f
			return 0
		}
		val elapsedMs = (elapsedNanos / 1_000_000f).coerceIn(0f, MAX_ELAPSED_MS)
		easeMs = (easeMs + elapsedMs).coerceAtMost(EASE_IN_MS)
		accumulator += velocity * easeFactor(easeMs) * elapsedMs / 1000f
		val whole = accumulator.toInt()
		accumulator -= whole
		return whole
	}

	companion object {

		const val MAX_ELAPSED_MS = 50f
		const val EASE_IN_MS = 400f

		/** Smoothstep: 0 at the start, 1 after [EASE_IN_MS], never above or below, never falling. */
		fun easeFactor(easeMs: Float): Float {
			val t = (easeMs / EASE_IN_MS).coerceIn(0f, 1f)
			return t * t * (3f - 2f * t)
		}
	}
}
