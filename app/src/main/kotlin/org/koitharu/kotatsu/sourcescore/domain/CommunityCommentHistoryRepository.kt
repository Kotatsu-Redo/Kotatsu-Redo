package org.koitharu.kotatsu.sourcescore.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.sourcescore.data.CommentDto
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryEntity
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryItem
import org.koitharu.kotatsu.sourcescore.data.CommentWorkMetaEntity
import org.koitharu.kotatsu.sourcescore.data.CommunityApi
import org.koitharu.kotatsu.sourcescore.data.CommunityDatabase
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.data.NotificationDto
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared local store for the reader's posted comments and received replies.
 *
 * The community server intentionally holds no per-user history table, so every surface that creates,
 * edits, deletes, loads, or receives community comments funnels updates through this repository.
 */
@Singleton
class CommunityCommentHistoryRepository @Inject constructor(
	private val database: CommunityDatabase,
	private val mangaDatabase: MangaDatabase,
	private val settings: CommunitySettings,
	private val api: CommunityApi,
) {

	private val dao get() = database.getCommentHistoryDao()

	@OptIn(ExperimentalCoroutinesApi::class)
	fun observeHistory(): Flow<List<CommentHistoryItem>> =
		settings.observeAccountScope().flatMapLatest { scope ->
			if (scope == null) flowOf(emptyList()) else dao.observeAll(scope)
		}

	@OptIn(ExperimentalCoroutinesApi::class)
	fun observeUnreadRepliesCount(): Flow<Int> =
		settings.observeAccountScope().flatMapLatest { scope ->
			if (scope == null) flowOf(0) else dao.observeUnreadRepliesCount(scope)
		}

	suspend fun recordWorkMeta(workId: String, manga: Manga) {
		recordWorkMeta(
			workId = workId,
			mangaId = manga.id,
			source = manga.source.name,
			title = manga.title,
			coverUrl = manga.coverUrl ?: manga.largeCoverUrl,
		)
	}

	suspend fun recordWorkMeta(
		workId: String,
		mangaId: Long?,
		source: String?,
		title: String?,
		coverUrl: String?,
	) = withContext(Dispatchers.IO) {
		if (workId.isBlank()) return@withContext
		val existing = dao.findWorkMeta(workId)
		val mergedTitle = title?.takeIf { it.isNotBlank() } ?: existing?.title
		val mergedCover = coverUrl?.takeIf { it.isNotBlank() } ?: existing?.coverUrl
		val mergedMangaId = mangaId ?: existing?.mangaId
		val mergedSource = source?.takeIf { it.isNotBlank() } ?: existing?.source
		if (mergedTitle == null && mergedCover == null && mergedMangaId == null && mergedSource == null) {
			return@withContext
		}
		dao.upsertWorkMeta(
			CommentWorkMetaEntity(
				workId = workId,
				mangaId = mergedMangaId,
				source = mergedSource,
				title = mergedTitle,
				coverUrl = mergedCover,
				updatedAt = System.currentTimeMillis(),
			),
		)
	}

	suspend fun recordPostedComment(
		workId: String,
		chapterId: Long?,
		comment: CommentDto,
		chapterLabel: String? = null,
		scopeOverride: String? = null,
	) = withContext(Dispatchers.IO) {
		val scope = scopeOverride ?: settings.accountScope() ?: return@withContext
		val now = System.currentTimeMillis()
		val existing = dao.findById(scope, comment.id)
		dao.upsert(
			CommentHistoryEntity(
				accountScope = scope,
				commentId = comment.id,
				workId = workId.ifBlank { comment.workId },
				chapterId = chapterId ?: comment.chapterId?.toLongOrNull() ?: existing?.chapterId,
				parentId = comment.parentId ?: existing?.parentId,
				kind = CommentHistoryEntity.KIND_POSTED,
				author = comment.author,
				avatar = comment.effectiveAvatar ?: settings.avatar ?: existing?.avatar,
				body = if (comment.deleted) null else comment.body,
				preview = null,
				isSpoiler = if (comment.deleted) null else comment.isSpoiler,
				createdAt = comment.createdAt.ifBlank { existing?.createdAt.orEmpty() },
				createdAtMs = parseCreatedAtMs(comment.createdAt, existing?.createdAtMs ?: now),
				up = if (comment.deleted) null else comment.up,
				down = if (comment.deleted) null else comment.down,
				deleted = comment.deleted,
				readAt = now,
				lastSyncedAt = now,
				chapterLabel = chapterLabel?.takeIf { it.isNotBlank() } ?: existing?.chapterLabel,
			),
		)
	}

	suspend fun recordEditedComment(
		comment: CommentDto,
		workIdHint: String? = null,
		chapterIdHint: Long? = null,
		chapterLabel: String? = null,
		scopeOverride: String? = null,
	) = withContext(Dispatchers.IO) {
		val scope = scopeOverride ?: settings.accountScope() ?: return@withContext
		val now = System.currentTimeMillis()
		val existing = dao.findById(scope, comment.id)
		dao.upsert(
			CommentHistoryEntity(
				accountScope = scope,
				commentId = comment.id,
				workId = existing?.workId ?: workIdHint?.takeIf { it.isNotBlank() } ?: comment.workId,
				chapterId = existing?.chapterId ?: chapterIdHint ?: comment.chapterId?.toLongOrNull(),
				parentId = existing?.parentId ?: comment.parentId,
				kind = existing?.kind ?: CommentHistoryEntity.KIND_POSTED,
				author = comment.author.ifBlank { existing?.author.orEmpty() },
				avatar = comment.effectiveAvatar ?: existing?.avatar ?: settings.avatar,
				body = if (comment.deleted) null else comment.body,
				preview = null,
				isSpoiler = if (comment.deleted) null else (existing?.isSpoiler ?: comment.isSpoiler),
				createdAt = existing?.createdAt?.takeIf { it.isNotBlank() } ?: comment.createdAt,
				createdAtMs = existing?.createdAtMs ?: parseCreatedAtMs(comment.createdAt, now),
				up = if (comment.deleted) null else comment.up,
				down = if (comment.deleted) null else comment.down,
				deleted = comment.deleted,
				readAt = existing?.readAt ?: now,
				lastSyncedAt = now,
				chapterLabel = chapterLabel?.takeIf { it.isNotBlank() } ?: existing?.chapterLabel,
			),
		)
	}

	suspend fun recordDeletedComment(commentId: String, scopeOverride: String? = null) = withContext(Dispatchers.IO) {
		val scope = scopeOverride ?: settings.accountScope() ?: return@withContext
		dao.markDeleted(scope, commentId, System.currentTimeMillis())
	}

	/**
	 * Deletes a comment on the server first and only replaces the local history entry with a
	 * scrubbed tombstone after the server confirms success.
	 */
	suspend fun deleteComment(commentId: String) {
		val scope = settings.accountScope()
		api.deleteComment(commentId)
		if (scope != null && scope == settings.accountScope()) {
			recordDeletedComment(commentId, scopeOverride = scope)
		}
	}

	suspend fun recordVotedComment(comment: CommentDto, scopeOverride: String? = null) = withContext(Dispatchers.IO) {
		val scope = scopeOverride ?: settings.accountScope() ?: return@withContext
		val existing = dao.findById(scope, comment.id) ?: return@withContext
		if (existing.deleted) return@withContext
		dao.upsert(
			existing.copy(
				up = comment.up,
				down = comment.down,
				lastSyncedAt = System.currentTimeMillis(),
			),
		)
	}

	/**
	 * Reconciles a fetched thread page against local history:
	 * - Discovers older comments authored by this user (`comment.isMine`) so revisiting a thread
	 *   backfills pre-update comments.
	 * - Upgrades received reply notifications with full body, exact spoiler flag, vote counts, and
	 *   confirmed server tombstones without ever resetting an already-read timestamp.
	 */
	suspend fun reconcileThread(
		workId: String,
		chapterId: Long?,
		comments: List<CommentDto>,
		chapterLabel: String? = null,
		scopeOverride: String? = null,
	) = withContext(Dispatchers.IO) {
		val scope = scopeOverride ?: settings.accountScope() ?: return@withContext
		if (comments.isEmpty()) return@withContext
		val now = System.currentTimeMillis()
		val toUpsert = ArrayList<CommentHistoryEntity>()

		for (comment in comments) {
			val existing = dao.findById(scope, comment.id)
			if (!comment.isMine && existing == null) continue

			val effectiveKind = when {
				comment.isMine -> CommentHistoryEntity.KIND_POSTED
				else -> existing!!.kind
			}
			val isDeleted = comment.deleted
			val resolvedReadAt = when {
				effectiveKind == CommentHistoryEntity.KIND_POSTED -> existing?.readAt ?: now
				isDeleted -> existing?.readAt ?: now
				else -> existing?.readAt
			}
			toUpsert += CommentHistoryEntity(
				accountScope = scope,
				commentId = comment.id,
				workId = workId.ifBlank { existing?.workId ?: comment.workId },
				chapterId = chapterId ?: comment.chapterId?.toLongOrNull() ?: existing?.chapterId,
				parentId = comment.parentId ?: existing?.parentId,
				kind = effectiveKind,
				author = if (isDeleted) "" else comment.author,
				avatar = if (isDeleted) null else (comment.effectiveAvatar ?: existing?.avatar),
				body = if (isDeleted) null else comment.body,
				preview = if (isDeleted) null else existing?.preview,
				isSpoiler = if (isDeleted) null else comment.isSpoiler,
				createdAt = comment.createdAt.ifBlank { existing?.createdAt.orEmpty() },
				createdAtMs = parseCreatedAtMs(comment.createdAt, existing?.createdAtMs ?: now),
				up = if (isDeleted) null else comment.up,
				down = if (isDeleted) null else comment.down,
				deleted = isDeleted,
				readAt = resolvedReadAt,
				lastSyncedAt = now,
				chapterLabel = chapterLabel?.takeIf { it.isNotBlank() } ?: existing?.chapterLabel,
			)
		}
		if (toUpsert.isNotEmpty()) {
			dao.upsertAll(toUpsert)
		}
	}

	/**
	 * Persists every reply returned by `/v1/notifications`.
	 *
	 * Preserves existing `readAt`, full `body`, `isSpoiler`, and vote totals on re-delivery so a
	 * notification preview never downgrades a synced comment or re-marks a read reply as unread.
	 */
	suspend fun recordReceivedReplies(
		replies: List<NotificationDto>,
		scopeOverride: String? = null,
	) = withContext(Dispatchers.IO) {
		val scope = scopeOverride ?: settings.accountScope() ?: return@withContext
		if (replies.isEmpty()) return@withContext
		val now = System.currentTimeMillis()
		val toUpsert = ArrayList<CommentHistoryEntity>(replies.size)

		for (reply in replies) {
			if (reply.commentId.isBlank() || reply.workId.isBlank()) continue
			val existing = dao.findById(scope, reply.commentId)
			if (existing != null && existing.kind == CommentHistoryEntity.KIND_POSTED) {
				// Never turn the user's own posted comment into a received reply.
				continue
			}
			val isDeleted = existing?.deleted == true
			toUpsert += CommentHistoryEntity(
				accountScope = scope,
				commentId = reply.commentId,
				workId = reply.workId,
				chapterId = reply.chapterId?.toLongOrNull() ?: existing?.chapterId,
				parentId = reply.parentId ?: existing?.parentId,
				kind = CommentHistoryEntity.KIND_RECEIVED,
				author = if (isDeleted) "" else reply.author.ifBlank { existing?.author.orEmpty() },
				avatar = if (isDeleted) null else (reply.effectiveAvatar ?: existing?.avatar),
				body = if (isDeleted) null else existing?.body,
				preview = if (isDeleted) null else (existing?.preview ?: reply.preview.takeIf { it.isNotBlank() }),
				isSpoiler = if (isDeleted) null else existing?.isSpoiler,
				createdAt = existing?.createdAt?.takeIf { it.isNotBlank() } ?: reply.createdAt,
				createdAtMs = existing?.createdAtMs ?: parseCreatedAtMs(reply.createdAt, now),
				up = if (isDeleted) null else existing?.up,
				down = if (isDeleted) null else existing?.down,
				deleted = isDeleted,
				readAt = existing?.readAt,
				lastSyncedAt = existing?.lastSyncedAt ?: 0L,
				chapterLabel = existing?.chapterLabel,
			)
		}
		if (toUpsert.isNotEmpty()) {
			dao.upsertAll(toUpsert)
		}
	}

	suspend fun markReplyRead(commentId: String) = withContext(Dispatchers.IO) {
		val scope = settings.accountScope() ?: return@withContext
		dao.markRead(scope, commentId, System.currentTimeMillis())
	}

	/** Marks all currently unread replies as read and returns their IDs so the UI can offer Undo. */
	suspend fun markAllRepliesRead(): List<String> = withContext(Dispatchers.IO) {
		val scope = settings.accountScope() ?: return@withContext emptyList()
		val unreadIds = dao.findUnreadReplyIds(scope)
		if (unreadIds.isEmpty()) return@withContext emptyList()
		dao.markReadIds(scope, unreadIds, System.currentTimeMillis())
		unreadIds
	}

	suspend fun undoMarkRepliesRead(commentIds: List<String>) = withContext(Dispatchers.IO) {
		if (commentIds.isEmpty()) return@withContext
		val scope = settings.accountScope() ?: return@withContext
		dao.markUnreadIds(scope, commentIds)
	}

	suspend fun repointWork(oldWorkId: String, newWorkId: String) = withContext(Dispatchers.IO) {
		dao.repointWork(oldWorkId, newWorkId)
	}

	suspend fun clearCurrentScope() = withContext(Dispatchers.IO) {
		val scope = settings.accountScope() ?: return@withContext
		dao.clearScope(scope)
	}

	suspend fun clearAll() = withContext(Dispatchers.IO) {
		dao.clearAllHistory()
		dao.clearAllWorkMeta()
	}

	/**
	 * Resolves a local [Manga] for the series header if the series is still in [MangaDatabase].
	 * Never throws if missing; opening the comment thread remains independent of local manga state.
	 */
	suspend fun findLocalManga(workId: String, metaMangaId: Long?): Manga? = withContext(Dispatchers.IO) {
		if (metaMangaId != null) {
			mangaDatabase.getMangaDao().find(metaMangaId)?.toManga()?.let { return@withContext it }
		}
		val meta = dao.findWorkMeta(workId)
		meta?.mangaId?.let { id ->
			mangaDatabase.getMangaDao().find(id)?.toManga()?.let { return@withContext it }
		}
		null
	}

	companion object {

		internal fun parseCreatedAtMs(iso: String?, fallbackMs: Long): Long {
			if (iso.isNullOrBlank()) return fallbackMs
			return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(fallbackMs)
		}

		/**
		 * Formats a community chapter key (chapter number scaled by 100, e.g. `4200` -> `42`,
		 * `1250` -> `12.5`) into a display number, or returns null when the key cannot be safely
		 * interpreted.
		 */
		internal fun formatChapterNumber(chapterId: Long?): String? {
			if (chapterId == null || chapterId <= 0L) return null
			val whole = chapterId / 100L
			val frac = chapterId % 100L
			return when {
				frac == 0L -> whole.toString()
				frac % 10L == 0L -> "$whole.${frac / 10L}"
				else -> "$whole.${frac.toString().padStart(2, '0')}"
			}
		}
	}
}
