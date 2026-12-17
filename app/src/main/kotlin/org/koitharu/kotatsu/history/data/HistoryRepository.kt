package org.koitharu.kotatsu.history.data

import android.content.Context
import androidx.room.withTransaction
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaState
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaList
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.core.db.entity.toMangaTagsList
import org.koitharu.kotatsu.core.model.LibraryQueryMatcher
import org.koitharu.kotatsu.core.model.findSameChapter
import org.koitharu.kotatsu.core.model.getPreferredBranch
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.model.toMangaSources
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.core.util.ext.mapItems
import org.koitharu.kotatsu.history.domain.HistoryWriteLog
import org.koitharu.kotatsu.history.domain.model.MangaWithHistory
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.util.almostEquals
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.scrobbling.common.domain.AutoTrackUseCase
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.tryScrobble
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
import kotlin.math.abs
import kotlin.math.ceil
import java.util.EnumSet
import javax.inject.Inject
import javax.inject.Provider

@Reusable
class HistoryRepository @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val mangaRepository: MangaDataRepository,
	private val localObserver: HistoryLocalObserver,
	private val newChaptersUseCaseProvider: Provider<CheckNewChaptersUseCase>,
	private val autoTrackUseCaseProvider: Provider<AutoTrackUseCase>,
	@ApplicationContext private val context: Context,
) {

	suspend fun getList(offset: Int, limit: Int): List<Manga> {
		val entities = db.getHistoryDao().findAll(offset, limit)
		return entities.map { it.toManga() }
	}

	suspend fun getListWithProgress(offset: Int, limit: Int): List<MangaWithHistory> {
		return db.getHistoryDao().findAll(offset, limit).map { MangaWithHistory(it.toManga(), it.history.toMangaHistory()) }
	}

	suspend fun search(query: String, kind: SearchKind, limit: Int): List<Manga> {
		val dao = db.getHistoryDao()
		val q = "%$query%"
		val entities = when (kind) {
			SearchKind.SIMPLE,
			SearchKind.TITLE -> dao.searchByTitle(q, limit).sortedBy { it.manga.title.levenshteinDistance(query) }

			SearchKind.AUTHOR -> dao.searchByAuthor(q, limit)
			SearchKind.TAG -> dao.searchByTag(q, limit)
		}
		return entities.toMangaList()
	}

	suspend fun getLastOrNull(): Manga? {
		val entity = db.getHistoryDao().findAll(0, 1).firstOrNull() ?: return null
		return entity.toManga()
	}

	fun observeLast(): Flow<Manga?> {
		return db.getHistoryDao().observeAll(1).map {
			val first = it.firstOrNull()
			first?.toManga()
		}
	}

	fun observeAll(): Flow<List<Manga>> {
		return db.getHistoryDao().observeAll().mapItems {
			it.toManga()
		}
	}

	fun observeAll(limit: Int): Flow<List<Manga>> {
		return db.getHistoryDao().observeAll(limit).mapItems {
			it.toManga()
		}
	}

	fun observeAllWithHistory(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		searchQuery: String = "",
	): Flow<List<MangaWithHistory>> {
		if (ListFilterOption.Downloaded in filterOptions) {
			// The on-device observer reads the filesystem index rather than the history table, so it
			// cannot apply a SQL predicate; narrow its results in memory instead.
			val downloaded = localObserver.observeAll(order, filterOptions, limit)
			return if (searchQuery.isEmpty()) downloaded else downloaded.map { list ->
				list.filter { LibraryQueryMatcher.matchesManga(it.manga, searchQuery, context) }
			}
		}
		return db.getHistoryDao().observeAll(order, filterOptions, limit, searchQuery, context).mapItems {
			MangaWithHistory(
				it.toManga(),
				it.history.toMangaHistory(),
			)
		}
	}

	fun observeOne(id: Long): Flow<MangaHistory?> {
		return db.getHistoryDao().observe(id).map {
			it?.toMangaHistory()
		}
	}

	suspend fun addOrUpdate(manga: Manga, chapterId: Long, page: Int, scroll: Int, percent: Float, force: Boolean) {
		if (!force && shouldSkip(manga)) {
			HistoryWriteLog.skipped(manga)
			return
		}
		assert(manga.chapters != null)
		// A reader opened on an older load can still be on an id that the source has replaced since
		val currentChapterId = manga.chapters?.takeIf { it.findById(chapterId) == null }
			?.let { chapters -> mangaRepository.findCachedChapter(manga.id, chapterId)?.let(chapters::findSameChapter) }
			?.id ?: chapterId
		HistoryWriteLog.write(manga, currentChapterId, page, percent, force, db.getHistoryDao().find(manga.id) == null)
		db.withTransaction {
			mangaRepository.storeManga(manga, replaceExisting = true)
			val branch = manga.chapters?.findById(currentChapterId)?.branch
			db.getHistoryDao().upsert(
				HistoryEntity(
					mangaId = manga.id,
					createdAt = System.currentTimeMillis(),
					updatedAt = System.currentTimeMillis(),
					chapterId = currentChapterId,
					page = page,
					scroll = scroll.toFloat(), // we migrate to int, but decide to not update database
					percent = percent,
					chaptersCount = manga.chapters?.count { it.branch == branch } ?: 0,
					deletedAt = 0L,
				),
			)
			newChaptersUseCaseProvider.get()(manga, currentChapterId)
			scrobblers.forEach {
				if (it.scrobblerService.supportsManga(manga)) {
					it.tryScrobble(manga, currentChapterId)
				}
			}
		}
		autoTrackUseCaseProvider.get().onChapterReadAsync(manga, currentChapterId)
	}

	suspend fun getOne(manga: Manga): MangaHistory? {
		return db.getHistoryDao().find(manga.id)?.recoverIfNeeded(manga)?.toMangaHistory()
	}

	suspend fun findSimilarByTitle(manga: Manga, limit: Int): List<MangaHistory> {
		val title = manga.title.trim()
		if (title.length < MIN_TITLE_MATCH_LENGTH) {
			return emptyList()
		}
		val result = ArrayList<MangaHistory>()
		for (candidate in db.getMangaDao().searchByTitle("%$title%", limit)) {
			if (candidate.manga.id == manga.id || !candidate.manga.title.matchesTitle(manga)) {
				continue
			}
			db.getHistoryDao().find(candidate.manga.id)?.toMangaHistory()?.let(result::add)
		}
		return result
	}

	suspend fun getProgress(mangaId: Long, mode: ProgressIndicatorMode): ReadingProgress? {
		val entity = db.getHistoryDao().find(mangaId) ?: return null
		val fixedPercent = if (ReadingProgress.isCompleted(entity.percent)) 1f else entity.percent
		return ReadingProgress(
			percent = fixedPercent,
			totalChapters = entity.chaptersCount,
			mode = mode,
		).takeIf { it.isValid() }
	}

	suspend fun clear() {
		db.getHistoryDao().clear()
	}

	suspend fun delete(manga: Manga) = db.withTransaction {
		HistoryWriteLog.deleted(manga.title, manga.id, "delete(manga)")
		db.getHistoryDao().delete(manga.id)
		mangaRepository.gcChaptersCache()
	}

	suspend fun deleteAfter(minDate: Long) = db.withTransaction {
		db.getHistoryDao().deleteAfter(minDate)
		mangaRepository.gcChaptersCache()
	}

	suspend fun deleteNotFavorite() = db.withTransaction {
		db.getHistoryDao().deleteNotFavorite()
		mangaRepository.gcChaptersCache()
	}

	suspend fun delete(ids: Collection<Long>): ReversibleHandle {
		db.withTransaction {
			for (id in ids) {
				HistoryWriteLog.deleted(null, id, "delete(ids), ${ids.size} total")
				db.getHistoryDao().delete(id)
			}
			mangaRepository.gcChaptersCache()
		}
		return ReversibleHandle {
			recover(ids)
		}
	}

	/**
	 * Try to replace one manga with another one
	 * Useful for replacing saved manga on deleting it with remote source
	 */
	suspend fun deleteOrSwap(manga: Manga, alternative: Manga?) {
		if (alternative == null || db.getMangaDao().update(alternative.toEntity()) <= 0) {
			delete(manga)
		}
	}

	suspend fun getPopularTags(limit: Int): List<MangaTag> {
		return db.getHistoryDao().findPopularTags(limit).toMangaTagsList()
	}

	suspend fun findPopularTagTitles(limit: Int): List<String> {
		return db.getHistoryDao().findPopularTagTitles(limit)
	}

	suspend fun getPopularSources(limit: Int): List<MangaSource> {
		return db.getHistoryDao().findPopularSources(limit).toMangaSources()
	}

	suspend fun findStates(): Set<MangaState> {
		return db.getHistoryDao().findAllStates()
			.mapNotNullTo(EnumSet.noneOf(MangaState::class.java)) { MangaState(it) }
	}

	fun shouldSkip(manga: Manga): Boolean = settings.isIncognitoModeEnabled(manga.isNsfw())

	fun observeShouldSkip(manga: Manga): Flow<Boolean> {
		return settings.observe(AppSettings.KEY_INCOGNITO_MODE, AppSettings.KEY_INCOGNITO_NSFW)
			.map { shouldSkip(manga) }
			.distinctUntilChanged()
	}

	private suspend fun recover(ids: Collection<Long>) {
		db.withTransaction {
			for (id in ids) {
				db.getHistoryDao().recover(id)
			}
		}
	}

	private suspend fun HistoryEntity.recoverIfNeeded(manga: Manga): HistoryEntity {
		val allChapters = manga.chapters
		// The history chapter can be in any branch: only a chapter gone from the whole list needs recovering.
		// Looking for it in the recovery branch alone rewrote the history of every reader of another branch
		// (for sources with branches of equal size, every branch but the first one) to that branch.
		if (manga.isLocal || allChapters.isNullOrEmpty() || allChapters.findById(chapterId) != null) {
			return this
		}
		// The source gave the chapter a new id: the stored list still says which chapter it was
		val previous = mangaRepository.findCachedChapter(manga.id, chapterId)
		val same = previous?.let(allChapters::findSameChapter)
		if (same != null) {
			val newEntity = copy(chapterId = same.id)
			db.getHistoryDao().update(newEntity)
			return newEntity
		}
		// Otherwise guess the position from the percentage, in the branch the chapter was read in if it still exists
		val chapters = previous?.let { manga.getChapters(it.branch) }?.takeUnless { it.isEmpty() }
			?: manga.findRecoveryChapters(this)
		if (chapters.isNullOrEmpty()) {
			return this
		}
		val newChapterIndex = estimateRecoveredChapterIndex(chapters.size) ?: return this
		val newChapterId = chapters.getOrNull(newChapterIndex)?.id ?: return this
		val newEntity = copy(
			chapterId = newChapterId,
			percent = estimateRecoveredPercent(chapters.size),
			chaptersCount = chapters.size,
		)
		db.getHistoryDao().update(newEntity)
		return newEntity
	}

	private fun Manga.findRecoveryChapters(history: HistoryEntity): List<MangaChapter>? {
		val allChapters = chapters?.takeUnless { it.isEmpty() } ?: return null
		if (history.chaptersCount > 0) {
			return allChapters.groupBy { it.branch }
				.values
				.minByOrNull { abs(it.size - history.chaptersCount) }
		}
		return getChapters(getPreferredBranch(null)).takeUnless { it.isEmpty() } ?: allChapters
	}

	private fun HistoryEntity.estimateRecoveredChapterIndex(newChaptersCount: Int): Int? {
		if (newChaptersCount <= 0 || !ReadingProgress.isValid(percent)) {
			return null
		}
		val referenceCount = chaptersCount.takeIf { it > 0 } ?: newChaptersCount
		val referenceIndex = if (ReadingProgress.isCompleted(percent)) {
			referenceCount - 1
		} else {
			// percent counts the page currently on screen as read, so a value on an exact
			// chapter boundary is ambiguous: "finished chapter i" or "still inside chapter i"
			// (single-page long-strip chapters always sit on the boundary). Resolve to
			// chapter i — never skip ahead — the preserved page/scroll belong to it anyway.
			ceil(percent.toDouble() * referenceCount).toInt() - 1
		}
		return referenceIndex.coerceIn(0, newChaptersCount - 1)
	}

	private fun HistoryEntity.estimateRecoveredPercent(newChaptersCount: Int): Float {
		if (chaptersCount <= 0 || newChaptersCount <= 0 || !ReadingProgress.isValid(percent)) {
			return percent
		}
		return (percent * chaptersCount / newChaptersCount).coerceIn(0f, 1f)
	}

	private fun HistoryWithManga.toManga() = manga.toManga(tags.toMangaTags(), null)

	private fun String.matchesTitle(manga: Manga): Boolean {
		if (almostEquals(manga.title, TITLE_MATCH_THRESHOLD)) {
			return true
		}
		return manga.altTitles.any { altTitle ->
			altTitle.isNotBlank() && almostEquals(altTitle, TITLE_MATCH_THRESHOLD)
		}
	}

	private companion object {

		const val MIN_TITLE_MATCH_LENGTH = 4
		const val TITLE_MATCH_THRESHOLD = 0.12f
	}
}
