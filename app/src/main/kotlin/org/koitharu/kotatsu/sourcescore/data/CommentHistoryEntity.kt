package org.koitharu.kotatsu.sourcescore.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Local history of community comments posted by this user and replies received from others.
 *
 * Scoped by [accountScope] (a non-secret hash of server + identity) so switching servers or
 * restoring another identity never leaks a different account's history.
 */
@Entity(
	tableName = "comment_history",
	primaryKeys = ["account_scope", "comment_id"],
	indices = [
		Index(value = ["account_scope", "created_at_ms"]),
		Index(value = ["account_scope", "kind", "read_at"]),
		Index(value = ["account_scope", "work_id"]),
	],
)
data class CommentHistoryEntity(
	@ColumnInfo(name = "account_scope") val accountScope: String,
	@ColumnInfo(name = "comment_id") val commentId: String,
	@ColumnInfo(name = "work_id") val workId: String,
	@ColumnInfo(name = "chapter_id") val chapterId: Long?,
	@ColumnInfo(name = "parent_id") val parentId: String?,
	@ColumnInfo(name = "kind") val kind: String,
	@ColumnInfo(name = "author") val author: String,
	@ColumnInfo(name = "avatar") val avatar: String?,
	@ColumnInfo(name = "body") val body: String?,
	@ColumnInfo(name = "preview") val preview: String?,
	@ColumnInfo(name = "is_spoiler") val isSpoiler: Boolean?,
	@ColumnInfo(name = "created_at") val createdAt: String,
	@ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
	@ColumnInfo(name = "up") val up: Int?,
	@ColumnInfo(name = "down") val down: Int?,
	@ColumnInfo(name = "deleted") val deleted: Boolean,
	@ColumnInfo(name = "read_at") val readAt: Long?,
	@ColumnInfo(name = "last_synced_at") val lastSyncedAt: Long,
	@ColumnInfo(name = "chapter_label") val chapterLabel: String?,
) {
	companion object {
		const val KIND_POSTED = "POSTED"
		const val KIND_RECEIVED = "RECEIVED"
	}
}

/**
 * Lightweight series context cached per community [workId] so history cards can display the
 * title and cover even when the user isn't currently on the manga's details screen.
 */
@Entity(tableName = "comment_work_meta", primaryKeys = ["work_id"])
data class CommentWorkMetaEntity(
	@ColumnInfo(name = "work_id") val workId: String,
	@ColumnInfo(name = "manga_id") val mangaId: Long?,
	@ColumnInfo(name = "source") val source: String?,
	@ColumnInfo(name = "title") val title: String?,
	@ColumnInfo(name = "cover_url") val coverUrl: String?,
	@ColumnInfo(name = "updated_at") val updatedAt: Long,
)

data class CommentHistoryItem(
	@Embedded val entry: CommentHistoryEntity,
	@ColumnInfo(name = "work_title") val workTitle: String?,
	@ColumnInfo(name = "work_cover_url") val workCoverUrl: String?,
	@ColumnInfo(name = "work_manga_id") val workMangaId: Long?,
	@ColumnInfo(name = "work_source") val workSource: String?,
) {
	val isPosted: Boolean get() = entry.kind == CommentHistoryEntity.KIND_POSTED
	val isReceivedReply: Boolean get() = entry.kind == CommentHistoryEntity.KIND_RECEIVED
	val isOwnReply: Boolean get() = isPosted && !entry.parentId.isNullOrEmpty()
	val isUnread: Boolean get() = isReceivedReply && !entry.deleted && entry.readAt == null
}

@Dao
abstract class CommentHistoryDao {

	@Query(
		"""
		SELECT ch.*,
			m.title AS work_title,
			m.cover_url AS work_cover_url,
			m.manga_id AS work_manga_id,
			m.source AS work_source
		FROM comment_history ch
		LEFT JOIN comment_work_meta m ON m.work_id = ch.work_id
		WHERE ch.account_scope = :scope
		ORDER BY ch.created_at_ms DESC, ch.comment_id DESC
		""",
	)
	abstract fun observeAll(scope: String): Flow<List<CommentHistoryItem>>

	@Query(
		"""
		SELECT COUNT(*) FROM comment_history
		WHERE account_scope = :scope
			AND kind = 'RECEIVED'
			AND deleted = 0
			AND read_at IS NULL
		""",
	)
	abstract fun observeUnreadRepliesCount(scope: String): Flow<Int>

	@Query("SELECT * FROM comment_history WHERE account_scope = :scope AND comment_id = :commentId LIMIT 1")
	abstract suspend fun findById(scope: String, commentId: String): CommentHistoryEntity?

	@Query(
		"""
		SELECT comment_id FROM comment_history
		WHERE account_scope = :scope
			AND kind = 'RECEIVED'
			AND deleted = 0
			AND read_at IS NULL
		""",
	)
	abstract suspend fun findUnreadReplyIds(scope: String): List<String>

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun upsert(entity: CommentHistoryEntity)

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun upsertAll(entities: List<CommentHistoryEntity>)

	@Query(
		"""
		UPDATE comment_history
		SET read_at = :readAt
		WHERE account_scope = :scope AND comment_id = :commentId AND read_at IS NULL
		""",
	)
	abstract suspend fun markRead(scope: String, commentId: String, readAt: Long)

	@Query(
		"""
		UPDATE comment_history
		SET read_at = :readAt
		WHERE account_scope = :scope AND comment_id IN (:commentIds) AND read_at IS NULL
		""",
	)
	abstract suspend fun markReadIds(scope: String, commentIds: List<String>, readAt: Long)

	@Query(
		"""
		UPDATE comment_history
		SET read_at = NULL
		WHERE account_scope = :scope AND comment_id IN (:commentIds) AND kind = 'RECEIVED' AND deleted = 0
		""",
	)
	abstract suspend fun markUnreadIds(scope: String, commentIds: List<String>)

	@Query(
		"""
		UPDATE comment_history
		SET body = NULL,
			preview = NULL,
			avatar = NULL,
			is_spoiler = NULL,
			up = NULL,
			down = NULL,
			deleted = 1,
			read_at = COALESCE(read_at, :syncedAt),
			last_synced_at = :syncedAt
		WHERE account_scope = :scope AND comment_id = :commentId
		""",
	)
	abstract suspend fun markDeleted(scope: String, commentId: String, syncedAt: Long)

	@Query("UPDATE comment_history SET work_id = :newWorkId WHERE work_id = :oldWorkId")
	abstract suspend fun repointHistoryWork(oldWorkId: String, newWorkId: String)

	@Query("SELECT * FROM comment_work_meta WHERE work_id = :workId LIMIT 1")
	abstract suspend fun findWorkMeta(workId: String): CommentWorkMetaEntity?

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun upsertWorkMeta(meta: CommentWorkMetaEntity)

	@Query("DELETE FROM comment_work_meta WHERE work_id = :workId")
	abstract suspend fun deleteWorkMeta(workId: String)

	@Transaction
	open suspend fun repointWork(oldWorkId: String, newWorkId: String) {
		if (oldWorkId == newWorkId) return
		repointHistoryWork(oldWorkId, newWorkId)
		val oldMeta = findWorkMeta(oldWorkId) ?: return
		val existingNew = findWorkMeta(newWorkId)
		if (existingNew == null) {
			upsertWorkMeta(oldMeta.copy(workId = newWorkId))
		} else {
			upsertWorkMeta(
				existingNew.copy(
					mangaId = existingNew.mangaId ?: oldMeta.mangaId,
					source = existingNew.source ?: oldMeta.source,
					title = existingNew.title?.takeIf { it.isNotBlank() } ?: oldMeta.title,
					coverUrl = existingNew.coverUrl?.takeIf { it.isNotBlank() } ?: oldMeta.coverUrl,
				),
			)
		}
		deleteWorkMeta(oldWorkId)
	}

	@Query("DELETE FROM comment_history WHERE account_scope = :scope")
	abstract suspend fun clearScope(scope: String)

	@Query("DELETE FROM comment_history")
	abstract suspend fun clearAllHistory()

	@Query("DELETE FROM comment_work_meta")
	abstract suspend fun clearAllWorkMeta()
}
