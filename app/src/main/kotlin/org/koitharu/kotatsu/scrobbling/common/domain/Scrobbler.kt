package org.koitharu.kotatsu.scrobbling.common.domain

import androidx.annotation.FloatRange
import androidx.collection.LongSparseArray
import androidx.collection.getOrElse
import androidx.core.text.parseAsHtml
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.util.ext.findKeyByValue
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.sanitize
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerLibraryEntry
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import java.util.EnumMap

abstract class Scrobbler(
	protected val db: MangaDatabase,
	val scrobblerService: ScrobblerService,
	private val repository: ScrobblerRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
) {

	private val infoCache = LongSparseArray<ScrobblerMangaInfo>()
	protected val statuses = EnumMap<ScrobblingStatus, String>(ScrobblingStatus::class.java)

	val user: Flow<ScrobblerUser> = flow {
		repository.cachedUser?.let {
			emit(it)
		}
		runCatchingCancellable {
			repository.loadUser()
		}.onSuccess {
			emit(it)
		}.onFailure {
			it.printStackTraceDebug()
		}
	}

	val isEnabled: Boolean
		get() = repository.isAuthorized

	/** True only when genuinely signed in with real account credentials (not Test Mode sandbox). */
	val isConnected: Boolean
		get() = repository.isAuthorized && !repository.isTestSandbox

	suspend fun authorize(authCode: String): ScrobblerUser {
		repository.authorize(authCode)
		return repository.loadUser()
	}

	fun logout() {
		repository.logout()
	}

	suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		return repository.findManga(query, offset)
	}

	suspend fun linkManga(mangaId: Long, targetId: Long) {
		repository.createRate(mangaId, targetId)
	}

	/**
	 * Links [mangaId] to [targetId] and syncs [localChapter] ONLY if it is strictly greater than
	 * the remote entry's existing chapter progress. Never downgrades higher progress on the tracker.
	 * Returns the resulting chapter count on the tracker.
	 */
	suspend fun linkAndSyncNonDowngrading(mangaId: Long, targetId: Long, localChapter: Int): Int {
		repository.createRate(mangaId, targetId)
		val entity = db.getScrobblingDao().find(scrobblerService.id, mangaId) ?: return localChapter.coerceAtLeast(0)
		if (localChapter > entity.chapter) {
			repository.updateRate(entity.id, entity.mangaId, localChapter)
			return localChapter
		}
		return entity.chapter
	}

	/** Pulls the signed-in user's remote manga list for importing into Kotatsu. */
	suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		return repository.fetchUserList()
	}

	/** Persists a link for an entry already present on the user's tracker list (used during Import). */
	suspend fun saveImportedRate(mangaId: Long, entry: ScrobblerLibraryEntry) {
		val rateId = if (repository.isTestSandbox) {
			val raw = entry.rateId.takeIf { it != 0 } ?: entry.targetId.toInt()
			-kotlin.math.abs(raw).coerceAtLeast(1)
		} else {
			entry.rateId
		}
		val entity = ScrobblingEntity(
			scrobbler = scrobblerService.id,
			id = rateId,
			mangaId = mangaId,
			targetId = entry.targetId,
			status = entry.status?.let { statuses[it] },
			chapter = entry.chaptersRead,
			comment = null,
			rating = entry.rating.coerceIn(0f, 1f),
		)
		db.getScrobblingDao().upsert(entity)
	}

	suspend fun scrobble(manga: Manga, chapterId: Long) {
		val entity = db.getScrobblingDao().find(scrobblerService.id, manga.id) ?: return
		if (scrobblerService.isBookTracker) {
			// EPUB / local books often synthesize chapter IDs that aren't in the parser's download chapter list.
			val chapters = manga.chapters
			val chapter = chapters?.findById(chapterId)
			val number = when {
				chapter != null && chapter.number > 0f -> chapter.number.toInt()
				chapter != null && chapters != null -> chapters.filter { it.branch == chapter.branch }.indexOf(chapter) + 1
				else -> {
					val history = db.getHistoryDao().find(manga.id)
					if (history != null && history.percent > 0f) {
						(history.percent * 100f).toInt().coerceAtLeast(1)
					} else {
						1
					}
				}
			}
			repository.updateRate(entity.id, entity.mangaId, number)
			return
		}
		var chapters = manga.chapters
		if (chapters.isNullOrEmpty()) {
			chapters = mangaRepositoryFactory.create(manga.source).getDetails(manga).chapters
		}
		requireNotNull(chapters)
		val chapter = checkNotNull(chapters.findById(chapterId)) {
			"Chapter $chapterId not found in this manga"
		}
		val number = if (chapter.number > 0f) {
			chapter.number.toInt()
		} else {
			chapters = chapters.filter { x -> x.branch == chapter.branch }
			chapters.indexOf(chapter) + 1
		}
		repository.updateRate(entity.id, entity.mangaId, number)
	}

	suspend fun getScrobblingInfoOrNull(mangaId: Long): ScrobblingInfo? {
		val entity = db.getScrobblingDao().find(scrobblerService.id, mangaId) ?: return null
		return entity.toScrobblingInfo()
	}

	abstract suspend fun updateScrobblingInfo(
		mangaId: Long,
		@FloatRange(from = 0.0, to = 1.0) rating: Float,
		status: ScrobblingStatus?,
		comment: String?,
	)

	fun observeScrobblingInfo(mangaId: Long): Flow<ScrobblingInfo?> {
		return db.getScrobblingDao().observe(scrobblerService.id, mangaId)
			.map { it?.toScrobblingInfo() }
	}

	fun observeAllScrobblingInfo(): Flow<List<ScrobblingInfo>> {
		return db.getScrobblingDao().observe(scrobblerService.id)
			.map { entities ->
				coroutineScope {
					entities.map {
						async {
							it.toScrobblingInfo()
						}
					}.awaitAll()
				}.filterNotNull()
			}
	}

	suspend fun unregisterScrobbling(mangaId: Long) {
		repository.unregister(mangaId)
	}

	suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		return repository.getMangaInfo(id)
	}

	fun resolveStatus(rawStatus: String?): ScrobblingStatus? {
		return statuses.findKeyByValue(rawStatus)
	}

	private suspend fun ScrobblingEntity.toScrobblingInfo(): ScrobblingInfo? {
		val mangaInfo = infoCache.getOrElse(targetId) {
			runCatchingCancellable {
				getMangaInfo(targetId)
			}.onFailure {
				it.printStackTraceDebug()
			}.onSuccess {
				infoCache.put(targetId, it)
			}.getOrNull() ?: return null
		}
		return ScrobblingInfo(
			scrobbler = scrobblerService,
			mangaId = mangaId,
			targetId = targetId,
			status = statuses.findKeyByValue(status),
			chapter = chapter,
			comment = comment,
			rating = rating,
			title = mangaInfo.name,
			coverUrl = mangaInfo.cover,
			description = mangaInfo.descriptionHtml.parseAsHtml().sanitize(),
			externalUrl = mangaInfo.url,
		)
	}
}

suspend fun Scrobbler.tryScrobble(manga: Manga, chapterId: Long): Boolean {
	return runCatchingCancellable {
		scrobble(manga, chapterId)
	}.onFailure {
		it.printStackTraceDebug()
	}.isSuccess
}
