package org.koitharu.kotatsu.sourcescore.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * Local mirror of this user's community star ratings, kept inside [CommunityDatabase] so
 * recommendations and taste profiles can boost 4-5 star favourites and treat <= 2.5 star reads as
 * dropped without ever touching upstream [org.koitharu.kotatsu.core.db.MangaDatabase].
 */
@Entity(tableName = "user_rating")
data class UserRatingEntity(
	@PrimaryKey @ColumnInfo(name = "work_id") val workId: String,
	/** Half-star steps 1..10 (matches server RatingScale), mirrored from RatingResponse.mine / setRating. */
	@ColumnInfo(name = "value") val value: Int,
	@ColumnInfo(name = "updated_at") val updatedAt: Long,
)

data class EntryRatingRow(
	@ColumnInfo(name = "source") val source: String,
	@ColumnInfo(name = "source_key") val sourceKey: String,
	@ColumnInfo(name = "value") val value: Int,
)

@Dao
abstract class UserRatingDao {

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun upsert(entity: UserRatingEntity)

	@Query("SELECT * FROM user_rating WHERE work_id = :workId")
	abstract suspend fun find(workId: String): UserRatingEntity?

	@Query("DELETE FROM user_rating WHERE work_id = :workId")
	abstract suspend fun delete(workId: String)

	@Query("SELECT * FROM user_rating")
	abstract suspend fun findAll(): List<UserRatingEntity>

	@Query(
		"""
		SELECT r.source, r.source_key, u.value
		FROM work_ref r
		JOIN user_rating u ON u.work_id = r.work_id
		""",
	)
	abstract suspend fun findEntryRatings(): List<EntryRatingRow>

	@Query("SELECT COUNT(*) || ':' || COALESCE(MAX(updated_at), 0) FROM user_rating")
	abstract suspend fun getVersion(): String

	@Transaction
	open suspend fun repoint(oldWorkId: String, newWorkId: String) {
		if (oldWorkId == newWorkId) return
		val old = find(oldWorkId) ?: return
		if (find(newWorkId) == null) {
			upsert(old.copy(workId = newWorkId))
		}
		delete(oldWorkId)
	}

	@Query("DELETE FROM user_rating")
	abstract suspend fun clear()
}
