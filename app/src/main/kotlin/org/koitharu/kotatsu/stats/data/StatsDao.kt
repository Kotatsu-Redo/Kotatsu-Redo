package org.koitharu.kotatsu.stats.data

import androidx.room.Dao
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import kotlin.collections.forEach

@Dao
abstract class StatsDao {

	@Query("SELECT * FROM stats WHERE manga_id = :mangaId ORDER BY started_at")
	abstract suspend fun findAll(mangaId: Long): List<StatsEntity>

	@Query("SELECT IFNULL(SUM(pages),0) FROM stats WHERE manga_id = :mangaId")
	abstract suspend fun getReadPagesCount(mangaId: Long): Int

	@Query("SELECT IFNULL(SUM(duration)/SUM(pages), 0) FROM stats WHERE manga_id = :mangaId")
	abstract suspend fun getAverageTimePerPage(mangaId: Long): Long

	@Query("SELECT IFNULL(SUM(duration)/SUM(pages), 0) FROM stats")
	abstract suspend fun getAverageTimePerPage(): Long

	/** How much of each manga has actually gone past the reader's eyes, for everything they have read. */
	@Query("SELECT manga_id AS mangaId, SUM(pages) AS pages FROM stats GROUP BY manga_id")
	abstract suspend fun findPagesPerManga(): List<MangaPagesRead>

	/**
	 * Hands everything read of one manga to another: for a manga moved to another source, which is the same
	 * reading under a new id. The other has to be in the history already, as these rows hang on it. A session
	 * the other already has from the very same moment stays as it is.
	 */
	@Query("UPDATE OR IGNORE stats SET manga_id = :toMangaId WHERE manga_id = :fromMangaId")
	abstract suspend fun moveAll(fromMangaId: Long, toMangaId: Long)

	@Query("DELETE FROM stats")
	abstract suspend fun clear()

	@Query("SELECT COUNT(*) FROM stats WHERE manga_id = :mangaId")
	abstract fun observeRowCount(mangaId: Long): Flow<Int>

	@Upsert
	abstract suspend fun upsert(entity: StatsEntity)

	suspend fun getDurationStats(
		fromDate: Long,
		isNsfw: Boolean?,
		favouriteCategories: Set<Long>
	): Map<MangaEntity, Long> {
		val conditions = ArrayList<String>()
		conditions.add("(SELECT deleted_at FROM history WHERE history.manga_id = stats.manga_id) = 0")
		conditions.add("stats.started_at >= $fromDate")
		if (favouriteCategories.isNotEmpty()) {
			val ids = favouriteCategories.joinToString(",")
			conditions.add("stats.manga_id IN (SELECT manga_id FROM favourites WHERE category_id IN ($ids))")
		}
		if (isNsfw != null) {
			val flag = if (isNsfw) 1 else 0
			conditions.add("manga.nsfw = $flag")
		}
		val where = conditions.joinToString(separator = " AND ")
		val query = SimpleSQLiteQuery(
			"SELECT manga.*, SUM(duration) AS d FROM stats LEFT JOIN manga ON manga.manga_id = stats.manga_id WHERE $where GROUP BY manga.manga_id ORDER BY d DESC",
		)
		return getDurationStatsImpl(query)
	}

	@RawQuery
	protected abstract suspend fun getDurationStatsImpl(
		query: SupportSQLiteQuery
	): Map<@MapColumn("manga") MangaEntity, @MapColumn("d") Long>

	suspend fun getSessionRows(
		fromDate: Long,
		toDate: Long?,
		favouriteCategories: Set<Long>,
	): List<StatsSessionRow> {
		val conditions = ArrayList<String>()
		conditions.add("IFNULL(history.deleted_at, 0) = 0")
		conditions.add("stats.started_at >= $fromDate")
		if (toDate != null) {
			conditions.add("stats.started_at < $toDate")
		}
		if (favouriteCategories.isNotEmpty()) {
			val ids = favouriteCategories.joinToString(",")
			conditions.add("stats.manga_id IN (SELECT manga_id FROM favourites WHERE category_id IN ($ids))")
		}
		val where = conditions.joinToString(separator = " AND ")
		val query = SimpleSQLiteQuery(
			"""
			SELECT stats.manga_id AS mangaId,
				stats.started_at AS startedAt,
				stats.duration AS duration,
				stats.pages AS pages,
				IFNULL(NULLIF(preferences.title_override, ''), IFNULL(manga.title, '')) AS title,
				IFNULL(NULLIF(preferences.cover_override, ''), IFNULL(NULLIF(manga.cover_url, ''), IFNULL(manga.large_cover_url, ''))) AS coverUrl,
				IFNULL(NULLIF(manga.large_cover_url, ''), IFNULL(manga.cover_url, '')) AS fallbackCoverUrl,
				IFNULL(manga.source, '') AS source,
				IFNULL(history.chapters, 0) AS chapters,
				IFNULL(history.percent, 0.0) AS historyPercent
			FROM stats
			INNER JOIN manga ON manga.manga_id = stats.manga_id
			LEFT JOIN history ON history.manga_id = stats.manga_id
			LEFT JOIN preferences ON preferences.manga_id = stats.manga_id
			WHERE $where
			ORDER BY stats.started_at DESC
			""".trimIndent(),
		)
		return getSessionRowsImpl(query)
	}

	@RawQuery
	protected abstract suspend fun getSessionRowsImpl(
		query: SupportSQLiteQuery,
	): List<StatsSessionRow>

	@Query("SELECT started_at FROM stats WHERE duration > 0 ORDER BY started_at ASC")
	abstract suspend fun getAllSessionTimestamps(): List<Long>

	@Query("SELECT MIN(started_at) FROM stats WHERE duration > 0")
	abstract suspend fun getEarliestSessionTimestamp(): Long?

	@Query("SELECT MIN(started_at) FROM stats WHERE duration > 0")
	abstract fun observeEarliestSessionTimestamp(): Flow<Long?>

	@Query(
		"""
		SELECT history.manga_id FROM history
		INNER JOIN manga ON manga.manga_id = history.manga_id
		WHERE history.deleted_at = 0
		ORDER BY history.updated_at DESC
		LIMIT :limit
		""",
	)
	abstract suspend fun findSampleMangaIds(limit: Int): List<Long>

	@Query("SELECT * FROM stats ORDER BY started_at LIMIT :limit OFFSET :offset")
	protected abstract suspend fun findAll(offset: Int, limit: Int): List<StatsEntity>
	fun dumpEnabled(): Flow<StatsEntity> = flow {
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

data class MangaPagesRead(val mangaId: Long, val pages: Int)

data class StatsSessionRow(
	val mangaId: Long,
	val startedAt: Long,
	val duration: Long,
	val pages: Int,
	val title: String,
	val coverUrl: String,
	val fallbackCoverUrl: String = "",
	val source: String,
	val chapters: Int,
	val historyPercent: Float,
)
