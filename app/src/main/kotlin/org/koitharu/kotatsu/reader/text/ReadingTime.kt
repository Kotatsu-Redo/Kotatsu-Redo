package org.koitharu.kotatsu.reader.text

import kotlin.math.ceil

/**
 * How long a book still takes to read. The speed is in characters a minute, learned from the reader's own progress
 * ([ReadingPaceTracker]) and smoothed; until it has been learned there are defaults for text counted in letters and for
 * text in characters of Chinese, Japanese and Korean, which carry more in each.
 */
object ReadingTime {

	const val DEFAULT_ALPHABETIC_CPM = 1200f
	const val DEFAULT_CJK_CPM = 500f
	const val MIN_CPM = 100f
	const val MAX_CPM = 6000f

	/** How much of the old speed one new sample replaces. Small, so that a pause for a phone call does no harm. */
	private const val SMOOTHING = 0.15f

	fun defaultSpeed(isCjk: Boolean): Float = if (isCjk) DEFAULT_CJK_CPM else DEFAULT_ALPHABETIC_CPM

	/** The speed after one more sample of [sampleCpm] on top of [current] (the default when nothing is learned). */
	fun smooth(current: Float, sampleCpm: Float): Float =
		(current * (1f - SMOOTHING) + sampleCpm * SMOOTHING).coerceIn(MIN_CPM, MAX_CPM)

	/**
	 * What is left of the chapter and of the book.
	 *
	 * @param minutes fractional, for the chapter; [bookMinutes] is null when nothing of the book's length is known
	 * @param approximate whether some chapters were guessed from the others' average
	 */
	data class Estimate(val chapterMinutes: Float, val bookMinutes: Float?, val approximate: Boolean)

	/**
	 * @param chapterIndex the place of the chapter in the book, from 0
	 * @param chapterLength the characters of the chapter on screen, and [chapterRemaining] those after the reader's place
	 * @param knownLengths the characters of the other chapters whose text is on the device, by place in the book
	 * @param cpm characters a minute
	 */
	fun estimate(
		chapterIndex: Int,
		chaptersCount: Int,
		chapterLength: Int,
		chapterRemaining: Int,
		knownLengths: Map<Int, Int>,
		cpm: Float,
	): Estimate {
		val speed = cpm.coerceIn(MIN_CPM, MAX_CPM)
		val remaining = chapterRemaining.coerceIn(0, chapterLength.coerceAtLeast(0))
		val chapterMinutes = remaining / speed
		if (chaptersCount <= 0 || chapterIndex !in 0 until chaptersCount) {
			return Estimate(chapterMinutes, null, false)
		}
		// The chapter on screen is known for sure, whatever the map says about it
		val known = knownLengths.filterKeys { it != chapterIndex && it in 0 until chaptersCount }
		val sample = known.values + chapterLength
		val average = sample.average().takeIf { sample.isNotEmpty() } ?: 0.0
		var later = 0.0
		var guessed = false
		for (i in chapterIndex + 1 until chaptersCount) {
			val length = known[i]
			if (length != null) {
				later += length
			} else {
				later += average
				guessed = true
			}
		}
		return Estimate(chapterMinutes, ((remaining + later) / speed).toFloat(), guessed)
	}

	/** Hours and minutes of [minutes], rounded up to the next whole minute and never shown as less than one. */
	fun parts(minutes: Float): Pair<Int, Int> {
		val total = ceil(minutes.coerceAtLeast(0f).toDouble()).toInt().coerceAtLeast(1)
		return total / 60 to total % 60
	}
}

/**
 * Learns the speed of reading from where the reader is and when. A sample is a stretch of forward movement that took
 * a plausible time; a pause that is too long, a jump of the position, a chapter change or the screen going away end the
 * stretch without a sample. It does the sums and keeps no clock of its own.
 */
class ReadingPaceTracker {

	private var chapterKey = Long.MIN_VALUE
	private var lastChars = 0
	private var lastTime = 0L
	private var hasLast = false

	/**
	 * @param chars the characters of the chapter before the reader's place
	 * @param nowMs a clock that only goes forward
	 * @param onScreen whether the page is in front of the reader; learning only happens then
	 * @return a speed sample in characters a minute, or null when this report gave none
	 */
	fun onPosition(chapter: Long, chars: Int, nowMs: Long, onScreen: Boolean): Float? {
		if (!onScreen) {
			reset()
			return null
		}
		if (!hasLast || chapter != chapterKey) {
			start(chapter, chars, nowMs)
			return null
		}
		val dChars = chars - lastChars
		val dTime = nowMs - lastTime
		if (dChars < 0 || dTime < 0) {
			// Read back, or a clock that was set back: a new start
			start(chapter, chars, nowMs)
			return null
		}
		if (dTime < MIN_WINDOW_MS) {
			// Too short to say anything: the reference stays, and the window grows
			return null
		}
		start(chapter, chars, nowMs)
		if (dTime > MAX_GAP_MS || dChars == 0) {
			return null
		}
		val cpm = dChars * 60_000f / dTime
		// Faster than anybody reads is a jump (a bookmark, the end of the chapter), not reading
		return cpm.takeIf { it in ReadingTime.MIN_CPM..MAX_PLAUSIBLE_CPM }
	}

	fun reset() {
		hasLast = false
	}

	private fun start(chapter: Long, chars: Int, nowMs: Long) {
		chapterKey = chapter
		lastChars = chars
		lastTime = nowMs
		hasLast = true
	}

	companion object {
		const val MIN_WINDOW_MS = 5_000L
		const val MAX_GAP_MS = 120_000L
		const val MAX_PLAUSIBLE_CPM = 4_000f
	}
}
