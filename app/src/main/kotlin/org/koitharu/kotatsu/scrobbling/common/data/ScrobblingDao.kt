package org.koitharu.kotatsu.scrobbling.common.data

import androidx.room.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

@Dao
abstract class ScrobblingDao {

	@Query("SELECT * FROM scrobblings WHERE scrobbler = :scrobbler AND manga_id = :mangaId")
	abstract suspend fun find(scrobbler: Int, mangaId: Long): ScrobblingEntity?

	@Query("SELECT * FROM scrobblings WHERE scrobbler = :scrobbler AND manga_id = :mangaId")
	abstract fun observe(scrobbler: Int, mangaId: Long): Flow<ScrobblingEntity?>

	@Query("SELECT * FROM scrobblings WHERE scrobbler = :scrobbler")
	abstract fun observe(scrobbler: Int): Flow<List<ScrobblingEntity>>

	@Query(
		"""
		SELECT scrobblings.scrobbler AS scrobbler,
			scrobblings.manga_id AS manga_id,
			scrobblings.target_id AS target_id,
			scrobblings.status AS status,
			scrobblings.chapter AS chapter,
			scrobblings.rating AS rating,
			manga.title AS title,
			manga.cover_url AS cover_url,
			manga.source AS source
		FROM scrobblings
		INNER JOIN manga ON manga.manga_id = scrobblings.manga_id
		""",
	)
	abstract fun observeAllWithManga(): Flow<List<ScrobblingWithManga>>

	@Upsert
	abstract suspend fun upsert(entity: ScrobblingEntity)

	@Query("DELETE FROM scrobblings WHERE scrobbler = :scrobbler AND manga_id = :mangaId")
	abstract suspend fun delete(scrobbler: Int, mangaId: Long)

	@Query("DELETE FROM scrobblings WHERE scrobbler = :scrobbler")
	abstract suspend fun deleteAllForScrobbler(scrobbler: Int)

	@Query("DELETE FROM scrobblings WHERE id < 0 OR scrobbler = 99")
	abstract suspend fun deleteTestModeRates()

	@Query("SELECT manga_id FROM scrobblings WHERE scrobbler = :scrobbler")
	abstract suspend fun findLinkedMangaIds(scrobbler: Int): List<Long>

	@Query("SELECT target_id FROM scrobblings WHERE scrobbler = :scrobbler")
	abstract suspend fun findLinkedTargetIds(scrobbler: Int): List<Long>

	@Query("SELECT * FROM scrobblings WHERE id >= 0 AND scrobbler != 99 ORDER BY scrobbler LIMIT :limit OFFSET :offset")
	protected abstract suspend fun findAll(offset: Int, limit: Int): List<ScrobblingEntity>

	fun dumpEnabled(): Flow<ScrobblingEntity> = flow {
		val window = 10
		var offset = 0
		while (currentCoroutineContext().isActive) {
			val list = findAll(offset, window)
			if (list.isEmpty()) {
				break
			}
			offset += window
			list.forEach { emit(it) }
		}
	}
}
