package org.koitharu.kotatsu.reader.text

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The arithmetic of the page-turn layout: the chapter is laid out in columns one screen wide, and a page is the
 * horizontal scroll position that shows one column. The script in the WebView does the same sums on the live
 * document (it cannot call this), so this is where they are written down and tested.
 */
object TextPaging {

	/** Slack, in pixels, for a scroll width that is a pixel or two off because of rounding. */
	private const val SLACK = 2

	/** How many pages a scrollable width of [scrollWidth] holds, never less than one. */
	fun pageCount(scrollWidth: Int, pageWidth: Int): Int {
		if (pageWidth <= 0) {
			return 1
		}
		return ceil((scrollWidth - SLACK).coerceAtLeast(0) / pageWidth.toFloat()).toInt().coerceAtLeast(1)
	}

	/** The page that a scroll position shows; a position between two pages counts as the nearer one. */
	fun pageIndex(scrollX: Int, pageWidth: Int, pageCount: Int): Int {
		if (pageWidth <= 0) {
			return 0
		}
		return (scrollX / pageWidth.toFloat()).roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
	}

	/** The scroll position that shows [index], which is kept inside the chapter. */
	fun pageOffset(index: Int, pageWidth: Int, pageCount: Int): Int =
		clamp(index, pageCount) * pageWidth.coerceAtLeast(0)

	/** The page holding a point of the document that is [documentX] pixels from its left edge. */
	fun pageOfX(documentX: Float, pageWidth: Int, pageCount: Int): Int {
		if (pageWidth <= 0) {
			return 0
		}
		return floor(documentX / pageWidth).toInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
	}

	fun clamp(index: Int, pageCount: Int): Int = index.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

	/** What turning from [index] by [direction] (-1 or 1) leads to. */
	fun turn(index: Int, direction: Int, pageCount: Int): Turn {
		val target = index + direction
		return when {
			target < 0 -> Turn.PreviousChapter
			target >= pageCount -> Turn.NextChapter
			else -> Turn.Page(target)
		}
	}

	sealed interface Turn {
		data class Page(val index: Int) : Turn
		data object PreviousChapter : Turn
		data object NextChapter : Turn
	}
}

/** Autoscroll speed for books. */
object TextAutoscroll {

	const val MIN_DP_PER_SECOND = 5f
	const val MAX_DP_PER_SECOND = 45f

	/**
	 * Speed in dp per second for a setting from 0 to 1. The image reader's own scale starts at about 31 dp/s, over a
	 * line a second and far too fast to read, so books have their own, which is exponential: equal steps feel equal.
	 */
	fun dpPerSecond(speed: Float): Float {
		val s = speed.coerceIn(0f, 1f)
		return MIN_DP_PER_SECOND * (MAX_DP_PER_SECOND / MIN_DP_PER_SECOND).pow(s)
	}
}
