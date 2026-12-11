package org.koitharu.kotatsu.local.domain

import org.koitharu.kotatsu.parsers.model.MangaChapter

/**
 * The chapters of a folder or archive without an `index.json` get ids from their position in the list, so deleting
 * one shifts the ids of every chapter after it, and the history and bookmarks that point at those chapters then point
 * at nothing ("The chapter is missing"). This works out, from the chapter lists before and after, which old id each
 * remaining chapter now has, so that what pointed at it can follow.
 */
object ChapterIdRemap {

	/**
	 * @return old id to new id, for the chapters that are still there and whose id changed. A chapter is the same one
	 * when its address (its file inside the title) is the same. An id that would land on another chapter's old id is
	 * left out, so that applying the result in any order never moves one chapter's history onto another's.
	 */
	fun of(before: List<MangaChapter>, after: List<MangaChapter>): Map<Long, Long> {
		val afterByUrl = after.associateBy { it.url }
		val oldIds = before.mapTo(HashSet()) { it.id }
		val result = LinkedHashMap<Long, Long>()
		for (chapter in before) {
			val now = afterByUrl[chapter.url] ?: continue
			if (now.id != chapter.id && now.id !in oldIds) {
				result[chapter.id] = now.id
			}
		}
		return result
	}
}
