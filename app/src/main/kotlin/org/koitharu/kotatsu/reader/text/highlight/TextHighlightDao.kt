package org.koitharu.kotatsu.reader.text.highlight

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.entity.MangaWithTags

@Dao
abstract class TextHighlightDao {

	@Query("SELECT * FROM text_highlights WHERE manga_id = :mangaId ORDER BY created_at, id")
	abstract fun observe(mangaId: Long): Flow<List<TextHighlightEntity>>

	@Insert
	abstract suspend fun insert(entity: TextHighlightEntity): Long

	@Query("UPDATE text_highlights SET color = :color WHERE id = :id")
	abstract suspend fun setColor(id: Long, color: Int)

	@Query("UPDATE text_highlights SET note = :note WHERE id = :id")
	abstract suspend fun setNote(id: Long, note: String?)

	@Query("DELETE FROM text_highlights WHERE id = :id")
	abstract suspend fun delete(id: Long)

	/** For a chapter whose id changed while it stayed the same chapter: see ChapterIdRemap. */
	@Query("UPDATE text_highlights SET chapter_id = :newId WHERE manga_id = :mangaId AND chapter_id = :oldId")
	abstract suspend fun replaceChapterId(mangaId: Long, oldId: Long, newId: Long): Int

	@Query("SELECT * FROM text_highlights WHERE manga_id = :mangaId AND chapter_id = :chapterId")
	abstract suspend fun findInChapter(mangaId: Long, chapterId: Long): List<TextHighlightEntity>

	/** A page of rows with their titles, for the backup; the order is fixed so that pages never overlap. */
	@Transaction
	@Query(
		"SELECT * FROM manga JOIN text_highlights ON text_highlights.manga_id = manga.manga_id " +
			"ORDER BY text_highlights.id LIMIT :limit OFFSET :offset",
	)
	abstract suspend fun findAll(offset: Int, limit: Int): Map<MangaWithTags, List<TextHighlightEntity>>

	fun dump(): Flow<Pair<MangaWithTags, List<TextHighlightEntity>>> = flow {
		val window = 50
		var offset = 0
		while (currentCoroutineContext().isActive) {
			val list = findAll(offset, window)
			if (list.isEmpty()) {
				break
			}
			offset += window
			list.forEach { emit(it.key to it.value) }
		}
	}
}
