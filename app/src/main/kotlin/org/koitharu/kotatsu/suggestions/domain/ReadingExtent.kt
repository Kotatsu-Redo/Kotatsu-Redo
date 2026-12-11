package org.koitharu.kotatsu.suggestions.domain

import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

/**
 * How much of a title someone has read, told apart as "glanced at it" or "kept reading".
 *
 * Saved progress is a percent, and for a webtoon, where a chapter is often one tall page, opening chapter i
 * saves exactly (i + 1) / N. A fixed percent then means little: half of a 2-chapter series is one chapter
 * opened, and a tenth of 200 is twenty chapters. So the verdicts here count chapters instead.
 *
 * The count is coarse and only good for those verdicts. It is never a reading position: percent is
 * ambiguous at chapter boundaries, so positions are not derived from it.
 */
object ReadingExtent {

	/** Chapters read for a title to count as read. */
	const val READ_CHAPTERS = 5

	/** Up to this many chapters is only having a look. */
	const val DROPPED_MAX_CHAPTERS = 2

	/** Used when the number of chapters is not known: the rules from before chapters were counted. */
	const val READ_PERCENT = 0.5f

	/** Chapters got through, or -1 when that cannot be told (no progress, or no chapter count). */
	fun chaptersRead(percent: Float, chaptersCount: Int): Int {
		if (percent < 0f || chaptersCount <= 0) return -1
		return (percent.coerceIn(0f, 1f) * chaptersCount).roundToInt().coerceIn(0, chaptersCount)
	}

	fun isCaughtUp(percent: Float, chaptersCount: Int): Boolean =
		chaptersRead(percent, chaptersCount).let { it >= 0 && it >= chaptersCount }

	/** Kept reading, or got to the end of something short. */
	fun isRead(percent: Float, chaptersCount: Int): Boolean {
		val read = chaptersRead(percent, chaptersCount)
		if (read < 0) return percent >= READ_PERCENT
		return read >= READ_CHAPTERS || read >= chaptersCount
	}

	/**
	 * Opened, barely read and left for weeks. Unknown progress is not evidence of anything. A favourite is
	 * never dropped, but that is for the caller to say: it knows what is a favourite.
	 */
	fun isDropped(percent: Float, chaptersCount: Int, updatedAt: Instant, now: Instant): Boolean {
		if (percent < 0f) return false
		if (Duration.between(updatedAt, now) <= SuggestionRanking.DROPPED_AFTER) return false
		val read = chaptersRead(percent, chaptersCount)
		return if (read < 0) {
			percent <= SuggestionRanking.DROPPED_MAX_PERCENT
		} else {
			read <= DROPPED_MAX_CHAPTERS && read < chaptersCount
		}
	}
}
