package org.koitharu.kotatsu.reader.text

import java.time.Instant
import java.util.Locale

/** Bookmarks of a book: a block of a chapter, and a character in it. The image reader's own are pages of a chapter. */
object TextBookmarks {

	/**
	 * The page id a bookmark is stored under, which with the title is its key in the database. It is made from the
	 * chapter and the block, so that the same place gives the same id again (and so toggles off) and no two places
	 * share one. The chapter's id is a hash, so a clash with another chapter would take a chapter-sized coincidence.
	 */
	fun pageId(chapterId: Long, block: Int): Long = chapterId * ID_FACTOR + block

	/** Newest first, the order a list of bookmarks is read in. */
	fun <T> newestFirst(items: List<T>, createdAt: (T) -> Instant): List<T> = items.sortedByDescending(createdAt)

	/** How far into the book a bookmark is, as a whole percent; empty when that is not known. */
	fun percentLabel(percent: Float): String {
		if (percent < 0f || percent.isNaN()) {
			return ""
		}
		val whole = (percent * 100f).toInt().coerceIn(0, 100)
		return String.format(Locale.ROOT, "%d%%", whole)
	}

	/** The second line of a list entry: the percent and the date, whichever are there. */
	fun detailLine(percent: Float, date: String): String =
		listOf(percentLabel(percent), date).filter { it.isNotEmpty() }.joinToString(" · ")

	// Prime and above any number of blocks a chapter has, so that the blocks of one chapter never reach the next
	private const val ID_FACTOR = 1_000_003L
}
