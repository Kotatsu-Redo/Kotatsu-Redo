package org.koitharu.kotatsu.favourites.data

import android.content.Context
import android.database.DatabaseUtils.sqlEscapeString
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.intellij.lang.annotations.Language
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.db.contentTypeCondition
import org.koitharu.kotatsu.core.db.librarySearchCondition
import org.koitharu.kotatsu.core.db.TABLE_FAVOURITES
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.favourites.domain.model.Cover
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.ReadingProgress.Companion.PROGRESS_COMPLETED

@Dao
abstract class FavouritesDao : MangaQueryBuilder.ConditionCallback {

	/** SELECT **/

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 GROUP BY manga_id ORDER BY created_at DESC")
	abstract suspend fun findAll(): List<FavouriteManga>

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 GROUP BY manga_id ORDER BY created_at DESC LIMIT :limit")
	abstract suspend fun findLast(limit: Int): List<FavouriteManga>

	/** Changes whenever anything is added or removed. */
	@Query("SELECT count(*) || ':' || ifnull(max(created_at), 0) FROM favourites WHERE deleted_at = 0")
	abstract suspend fun getLibraryVersion(): String

	/** See [LibraryRow]. */
	@Query(
		"""SELECT m.manga_id AS id, m.title AS title, m.alt_title AS altTitles, m.source AS source, m.url AS url,
		NULL AS percent, NULL AS updatedAt, NULL AS chapters,
		(SELECT group_concat(t.title, '|') FROM manga_tags mt JOIN tags t ON t.tag_id = mt.tag_id WHERE mt.manga_id = m.manga_id) AS tags
		FROM manga m WHERE m.manga_id IN (SELECT manga_id FROM favourites WHERE deleted_at = 0)""",
	)
	abstract suspend fun findLibraryRows(): List<org.koitharu.kotatsu.history.data.LibraryRow>

	@Transaction
	@Query("SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND (manga.title LIKE :query OR manga.alt_title LIKE :query) LIMIT :limit")
	abstract suspend fun searchByTitle(query: String, limit: Int): List<MangaWithTags>

	/**
	 * Free-text match over everything that identifies an entry on the Favourites screen: title,
	 * author, genre/tag, status, content type, source, and category (list).
	 */
	suspend fun filter(query: String, limit: Int, context: Context? = null): List<MangaWithTags> {
		val condition = librarySearchCondition(TABLE_FAVOURITES, query, context)
		val sql = "SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id " +
			"WHERE favourites.deleted_at = 0 AND $condition " +
			"GROUP BY favourites.manga_id ORDER BY favourites.created_at DESC LIMIT $limit"
		return filterRaw(SimpleSQLiteQuery(sql))
	}

	@Transaction
	@RawQuery
	protected abstract suspend fun filterRaw(query: SupportSQLiteQuery): List<MangaWithTags>

	@Query(
		"""SELECT DISTINCT tags.title FROM tags
		JOIN manga_tags ON tags.tag_id = manga_tags.tag_id
		JOIN favourites ON favourites.manga_id = manga_tags.manga_id
		WHERE favourites.deleted_at = 0 AND TRIM(tags.title) != '' AND tags.title LIKE :pattern
		GROUP BY tags.title COLLATE NOCASE
		ORDER BY COUNT(DISTINCT manga_tags.manga_id) DESC
		LIMIT :limit""",
	)
	abstract suspend fun findMatchingTagTitles(pattern: String, limit: Int): List<String>

	@Query(
		"""SELECT DISTINCT manga.author FROM favourites
		JOIN manga ON manga.manga_id = favourites.manga_id
		WHERE favourites.deleted_at = 0 AND manga.author IS NOT NULL AND TRIM(manga.author) != '' AND manga.author LIKE :pattern
		ORDER BY manga.author COLLATE NOCASE
		LIMIT :limit""",
	)
	abstract suspend fun findMatchingAuthors(pattern: String, limit: Int): List<String>

	@Transaction
	@Query("SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND (manga.author LIKE :query) LIMIT :limit")
	abstract suspend fun searchByAuthor(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query("SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND EXISTS(SELECT 1 FROM tags LEFT JOIN manga_tags ON manga_tags.tag_id = tags.tag_id WHERE manga_tags.manga_id = manga.manga_id AND tags.title LIKE :query) LIMIT :limit")
	abstract suspend fun searchByTag(query: String, limit: Int): List<MangaWithTags>

	fun observeAll(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		searchQuery: String = "",
		context: Context? = null,
	): Flow<List<FavouriteManga>> = observeAll(0L, order, filterOptions, limit, searchQuery, context)

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 ORDER BY created_at DESC LIMIT :limit OFFSET :offset")
	abstract suspend fun findAllRaw(offset: Int, limit: Int): List<FavouriteManga>

	@Query("SELECT DISTINCT manga_id FROM favourites WHERE deleted_at = 0 AND category_id IN (SELECT category_id FROM favourite_categories WHERE track = 1 AND deleted_at = 0)")
	abstract suspend fun findIdsWithTrack(): LongArray

	@Transaction
	@Query(
		"SELECT * FROM favourites WHERE category_id = :categoryId AND deleted_at = 0 " +
			"GROUP BY manga_id ORDER BY created_at DESC",
	)
	abstract suspend fun findAll(categoryId: Long): List<FavouriteManga>

	fun observeAll(
		categoryId: Long,
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		searchQuery: String = "",
		context: Context? = null,
	): Flow<List<FavouriteManga>> = observeAllImpl(
		MangaQueryBuilder(TABLE_FAVOURITES, this)
			.join("LEFT JOIN manga ON favourites.manga_id = manga.manga_id")
			.where("deleted_at = 0")
			.let { if (searchQuery.isEmpty()) it else it.where(librarySearchCondition(TABLE_FAVOURITES, searchQuery, context)) }
			.where(
				if (categoryId != 0L) {
					"category_id = $categoryId"
				} else {
					"(SELECT show_in_lib FROM favourite_categories WHERE favourite_categories.category_id = favourites.category_id) = 1"
				},
			)
			.filters(filterOptions)
			.groupBy("favourites.manga_id")
			.orderBy(getOrderBy(order))
			.limit(limit)
			.build(),
	)

	suspend fun findCovers(categoryId: Long, order: ListSortOrder): List<Cover> {
		val orderBy = getOrderBy(order)

		@Language("RoomSql")
		val query = SimpleSQLiteQuery(
			"SELECT manga.cover_url AS url, manga.source AS source FROM favourites " +
				"LEFT JOIN manga ON favourites.manga_id = manga.manga_id " +
				"WHERE favourites.category_id = ? AND deleted_at = 0 ORDER BY $orderBy",
			arrayOf<Any>(categoryId),
		)
		return findCoversImpl(query)
	}

	suspend fun findCovers(order: ListSortOrder, limit: Int): List<Cover> {
		val orderBy = getOrderBy(order)

		@Language("RoomSql")
		val query = SimpleSQLiteQuery(
			"SELECT manga.cover_url AS url, manga.source AS source FROM favourites " +
				"LEFT JOIN manga ON favourites.manga_id = manga.manga_id " +
				"WHERE deleted_at = 0 AND " +
				"(SELECT show_in_lib FROM favourite_categories WHERE favourite_categories.category_id = favourites.category_id) = 1 " +
				"GROUP BY manga.manga_id ORDER BY $orderBy LIMIT ?",
			arrayOf<Any>(limit),
		)
		return findCoversImpl(query)
	}

	@Query("SELECT COUNT(DISTINCT manga_id) FROM favourites WHERE deleted_at = 0")
	abstract fun observeMangaCount(): Flow<Int>

	@Query("SELECT * FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun findAllRaw(mangaId: Long): List<FavouriteEntity>

	@Query("SELECT DISTINCT category_id FROM favourites WHERE manga_id = :id AND deleted_at = 0")
	abstract fun observeIds(id: Long): Flow<List<Long>>

	@Query("SELECT favourite_categories.* FROM favourites LEFT JOIN favourite_categories ON favourite_categories.category_id = favourites.category_id WHERE favourites.manga_id = :mangaId AND favourites.deleted_at = 0")
	abstract fun observeCategories(mangaId: Long): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT DISTINCT category_id FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0 ORDER BY favourites.created_at ASC")
	abstract suspend fun findCategoriesIds(mangaId: Long): List<Long>

	@Query("SELECT COUNT(category_id) FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun findCategoriesCount(mangaId: Long): Int

	@Query("SELECT manga.source AS count FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit")
	abstract suspend fun findPopularSources(limit: Int): List<String>

	@Query("SELECT manga.source AS count FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.category_id = :categoryId GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit")
	abstract suspend fun findPopularSources(categoryId: Long, limit: Int): List<String>

	@Query("SELECT DISTINCT manga.source FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0")
	abstract suspend fun findAllSources(): List<String>

	@Query("SELECT DISTINCT manga.source FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND favourites.category_id = :categoryId")
	abstract suspend fun findAllSources(categoryId: Long): List<String>

	@Query("SELECT DISTINCT manga.state FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND manga.state IS NOT NULL")
	abstract suspend fun findAllStates(): List<String>

	@Query("SELECT DISTINCT manga.state FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND favourites.category_id = :categoryId AND manga.state IS NOT NULL")
	abstract suspend fun findAllStates(categoryId: Long): List<String>

	@Query("SELECT EXISTS(SELECT 1 FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND manga.source = 'LOCAL' AND (lower(manga.url) LIKE '%.epub' OR lower(manga.url) LIKE '%.epub#%' OR lower(manga.url) LIKE '%.epub?%' OR lower(manga.url) LIKE '%.pdf' OR lower(manga.url) LIKE '%.pdf#%' OR lower(manga.url) LIKE '%.pdf?%' OR lower(manga.url) LIKE '%.fb2' OR lower(manga.url) LIKE '%.fb2#%' OR lower(manga.url) LIKE '%.fb2?%'))")
	abstract suspend fun hasLocalBooks(): Boolean

	@Query("SELECT EXISTS(SELECT 1 FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND favourites.category_id = :categoryId AND manga.source = 'LOCAL' AND (lower(manga.url) LIKE '%.epub' OR lower(manga.url) LIKE '%.epub#%' OR lower(manga.url) LIKE '%.epub?%' OR lower(manga.url) LIKE '%.pdf' OR lower(manga.url) LIKE '%.pdf#%' OR lower(manga.url) LIKE '%.pdf?%' OR lower(manga.url) LIKE '%.fb2' OR lower(manga.url) LIKE '%.fb2#%' OR lower(manga.url) LIKE '%.fb2?%'))")
	abstract suspend fun hasLocalBooks(categoryId: Long): Boolean

	@Query(
		"""SELECT tags.title FROM tags
		LEFT JOIN manga_tags ON tags.tag_id = manga_tags.tag_id
		INNER JOIN favourites ON favourites.manga_id = manga_tags.manga_id
		WHERE favourites.deleted_at = 0 AND TRIM(tags.title) != ''
		GROUP BY tags.title COLLATE NOCASE
		ORDER BY COUNT(DISTINCT manga_tags.manga_id) DESC
		LIMIT :limit""",
	)
	abstract suspend fun findPopularTagTitles(limit: Int): List<String>

	@Query(
		"""SELECT tags.title FROM tags
		LEFT JOIN manga_tags ON tags.tag_id = manga_tags.tag_id
		INNER JOIN favourites ON favourites.manga_id = manga_tags.manga_id
		WHERE favourites.category_id = :categoryId AND favourites.deleted_at = 0 AND TRIM(tags.title) != ''
		GROUP BY tags.title COLLATE NOCASE
		ORDER BY COUNT(DISTINCT manga_tags.manga_id) DESC
		LIMIT :limit""",
	)
	abstract suspend fun findPopularTagTitles(categoryId: Long, limit: Int): List<String>

	fun dump(): Flow<FavouriteManga> = flow {
		val window = 10
		var offset = 0
		while (currentCoroutineContext().isActive) {
			val list = findAllRaw(offset, window)
			if (list.isEmpty()) {
				break
			}
			offset += window
			list.forEach { emit(it) }
		}
	}

	/** INSERT **/

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun insert(favourite: FavouriteEntity)

	/** DELETE **/

	suspend fun delete(mangaId: Long) = setDeletedAt(
		mangaId = mangaId,
		deletedAt = System.currentTimeMillis(),
	)

	suspend fun delete(mangaId: Long, categoryId: Long) = setDeletedAt(
		categoryId = categoryId,
		mangaId = mangaId,
		deletedAt = System.currentTimeMillis(),
	)

	suspend fun deleteAll(categoryId: Long) = setDeletedAtAll(
		categoryId = categoryId,
		deletedAt = System.currentTimeMillis(),
	)

	/**
	 * Puts back what was removed. A removal that a sync may already have sent is put back as added just now: with its
	 * old date the removal would be the later of the two wherever they meet, and the manga would go again.
	 *
	 * @param syncedUntil removals up to this time may have been sent, zero if none can have been
	 */
	suspend fun recover(mangaId: Long, syncedUntil: Long) = recoverImpl(
		mangaId = mangaId,
		syncedUntil = syncedUntil,
		now = System.currentTimeMillis(),
	)

	/** See [recover]. */
	suspend fun recover(categoryId: Long, mangaId: Long, syncedUntil: Long) = recoverImpl(
		categoryId = categoryId,
		mangaId = mangaId,
		syncedUntil = syncedUntil,
		now = System.currentTimeMillis(),
	)

	@Query("DELETE FROM favourites WHERE deleted_at != 0 AND deleted_at < :maxDeletionTime")
	abstract suspend fun gc(maxDeletionTime: Long)

	/** TOOLS **/

	@Upsert
	abstract suspend fun upsert(entity: FavouriteEntity)

	@Transaction
	@RawQuery(observedEntities = [FavouriteEntity::class])
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<FavouriteManga>>

	@RawQuery
	protected abstract suspend fun findCoversImpl(query: SupportSQLiteQuery): List<Cover>

	@Query("UPDATE favourites SET deleted_at = :deletedAt WHERE manga_id = :mangaId")
	protected abstract suspend fun setDeletedAt(mangaId: Long, deletedAt: Long)

	@Query("UPDATE favourites SET deleted_at = :deletedAt WHERE manga_id = :mangaId AND category_id = :categoryId")
	protected abstract suspend fun setDeletedAt(categoryId: Long, mangaId: Long, deletedAt: Long)

	@Query("UPDATE favourites SET deleted_at = :deletedAt WHERE category_id = :categoryId AND deleted_at = 0")
	protected abstract suspend fun setDeletedAtAll(categoryId: Long, deletedAt: Long)

	@Query(
		"UPDATE favourites SET " +
			"created_at = CASE WHEN deleted_at != 0 AND deleted_at <= :syncedUntil THEN :now ELSE created_at END, " +
			"deleted_at = 0 WHERE manga_id = :mangaId",
	)
	protected abstract suspend fun recoverImpl(mangaId: Long, syncedUntil: Long, now: Long)

	@Query(
		"UPDATE favourites SET " +
			"created_at = CASE WHEN deleted_at != 0 AND deleted_at <= :syncedUntil THEN :now ELSE created_at END, " +
			"deleted_at = 0 WHERE manga_id = :mangaId AND category_id = :categoryId",
	)
	protected abstract suspend fun recoverImpl(categoryId: Long, mangaId: Long, syncedUntil: Long, now: Long)

	@Query("UPDATE favourites SET pinned = :isPinned WHERE manga_id = :mangaId AND category_id = :categoryId AND deleted_at = 0")
	abstract suspend fun setPinned(mangaId: Long, categoryId: Long, isPinned: Boolean)

	@Query("UPDATE favourites SET pinned = :isPinned WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun setPinned(mangaId: Long, isPinned: Boolean)

	@Query("SELECT DISTINCT manga_id FROM favourites WHERE category_id = :categoryId AND pinned = 1 AND deleted_at = 0")
	abstract suspend fun findPinnedIds(categoryId: Long): List<Long>

	@Query("SELECT DISTINCT manga_id FROM favourites WHERE pinned = 1 AND deleted_at = 0")
	abstract suspend fun findAllPinnedIds(): List<Long>

	private fun getOrderBy(sortOrder: ListSortOrder) = "favourites.pinned DESC, " + when (sortOrder) {
		ListSortOrder.RATING -> "manga.rating DESC"
		ListSortOrder.NEWEST -> "favourites.created_at DESC"
		ListSortOrder.OLDEST -> "favourites.created_at ASC"
		ListSortOrder.ALPHABETIC -> "manga.title ASC"
		ListSortOrder.ALPHABETIC_REVERSE -> "manga.title DESC"
		ListSortOrder.NEW_CHAPTERS -> "IFNULL((SELECT chapters_new FROM tracks WHERE tracks.manga_id = manga.manga_id), 0) DESC"
		ListSortOrder.PROGRESS -> "IFNULL((SELECT percent FROM history WHERE history.manga_id = manga.manga_id), 0) DESC"
		ListSortOrder.UNREAD -> "IFNULL((SELECT percent FROM history WHERE history.manga_id = manga.manga_id), 0) ASC"
		ListSortOrder.LAST_READ -> "IFNULL((SELECT updated_at FROM history WHERE history.manga_id = manga.manga_id), 0) DESC"
		ListSortOrder.LONG_AGO_READ -> "IFNULL((SELECT updated_at FROM history WHERE history.manga_id = manga.manga_id), 0) ASC"
		ListSortOrder.UPDATED -> "IFNULL((SELECT last_chapter_date FROM tracks WHERE tracks.manga_id = manga.manga_id), 0) DESC"

		else -> throw IllegalArgumentException("Sort order $sortOrder is not supported")
	}

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.COMPLETED -> "EXISTS(SELECT * FROM history WHERE history.manga_id = favourites.manga_id AND history.percent >= $PROGRESS_COMPLETED)"
		ListFilterOption.Macro.NEW_CHAPTERS -> "(SELECT chapters_new FROM tracks WHERE tracks.manga_id = favourites.manga_id) > 0"
		ListFilterOption.Macro.NSFW -> "manga.nsfw = 1"
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE favourites.manga_id = manga_tags.manga_id AND tag_id = ${option.tagId})"
		is ListFilterOption.TagTitle -> "EXISTS(SELECT * FROM manga_tags LEFT JOIN tags ON tags.tag_id = manga_tags.tag_id WHERE favourites.manga_id = manga_tags.manga_id AND tags.title = ${sqlEscapeString(option.titleText)} COLLATE NOCASE)"
		ListFilterOption.Downloaded -> "EXISTS(SELECT * FROM local_index WHERE local_index.manga_id = favourites.manga_id)"
		is ListFilterOption.Source -> "manga.source = ${sqlEscapeString(option.mangaSource.name)}"
		is ListFilterOption.ContentType -> contentTypeCondition(option.contentType)
		is ListFilterOption.State -> "manga.state = ${sqlEscapeString(option.state.name)}"
		else -> null
	}
}
