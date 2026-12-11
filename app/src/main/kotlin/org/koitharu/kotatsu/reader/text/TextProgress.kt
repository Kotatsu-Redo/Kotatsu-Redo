package org.koitharu.kotatsu.reader.text

/** Where the reader is in a chapter, in the terms the history stores: a block number and a character offset in it. */
data class TextPosition(val page: Int, val scroll: Int)

/**
 * The reading position of a book chapter. A block is a page, as far as history and progress are concerned, so this
 * is the image reader's arithmetic with blocks for pages.
 */
object TextProgress {

	/** The same value as `ReadingProgress.PROGRESS_NONE`, kept here so that this stays free of the app's classes. */
	const val NONE = -1f

	/**
	 * What the script reports, as a position. At the end of the chapter the last block counts as the page whatever
	 * is at the top of the screen, as a short last block may never reach the top; the offset is then meaningless.
	 */
	fun position(block: Int, offset: Int, atEnd: Boolean, blockCount: Int): TextPosition {
		val last = (blockCount - 1).coerceAtLeast(0)
		return if (atEnd) {
			TextPosition(last, 0)
		} else {
			TextPosition(block.coerceIn(0, last), offset.coerceAtLeast(0))
		}
	}

	/**
	 * @param chapterIndex place of the chapter in the book, from 0
	 * @param page the block at the top, taken as read to its end like the image reader does for a page
	 * @return from 0 to 1, or [NONE] when the book or the chapter is unknown
	 */
	fun percent(chapterIndex: Int, chaptersCount: Int, page: Int, blockCount: Int): Float {
		if (chaptersCount <= 0 || chapterIndex !in 0 until chaptersCount) {
			return NONE
		}
		val blocks = blockCount.coerceAtLeast(1)
		val clamped = page.coerceIn(0, blocks - 1)
		val pagePercent = (clamped + 1) / blocks.toFloat()
		val ppc = 1f / chaptersCount
		return ppc * chapterIndex + ppc * pagePercent
	}
}
