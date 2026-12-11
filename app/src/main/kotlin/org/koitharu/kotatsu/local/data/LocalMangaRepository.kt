package org.koitharu.kotatsu.local.data

import android.content.Context
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toCollection
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.takeIfWriteable
import org.koitharu.kotatsu.core.util.ext.withChildren
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.LocalMangaUtil
import org.koitharu.kotatsu.local.domain.ChapterIdRemap
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.util.EnumSet
import javax.inject.Inject
import javax.inject.Singleton

private const val MAX_PARALLELISM = 4
private const val FILENAME_SKIP = ".notamanga"

@Singleton
class LocalMangaRepository @Inject constructor(
	private val storageManager: LocalStorageManager,
	private val localMangaIndex: LocalMangaIndex,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
	private val settings: AppSettings,
	private val lock: MangaLock,
	private val database: MangaDatabase,
	@ApplicationContext private val context: Context,
) : MangaRepository {

	override val source = LocalMangaSource

	/** What the last listing found there is, so that "Books" and "Comics" are only offered when there is a choice. */
	@Volatile
	private var knownKinds: Set<LocalKind>? = null

	private val pdfStartTitle by lazy { context.getString(R.string.pdf_start_chapter) }

	override val filterCapabilities: MangaListFilterCapabilities
		get() = MangaListFilterCapabilities(
			isMultipleTagsSupported = true,
			isTagsExclusionSupported = true,
			isSearchSupported = true,
			isSearchWithFiltersSupported = true,
		)

	override val sortOrders: Set<SortOrder> = EnumSet.of(
		SortOrder.ALPHABETICAL,
		SortOrder.RATING,
		SortOrder.NEWEST,
		SortOrder.RELEVANCE,
	)

	override var defaultSortOrder: SortOrder
		get() = settings.localListOrder
		set(value) {
			settings.localListOrder = value
		}

	override suspend fun getFilterOptions() = MangaListFilterOptions(
		availableTags = localMangaIndex.getAvailableTags(
			skipNsfw = settings.isNsfwContentDisabled,
		).mapToSet { MangaTag(title = it, key = it, source = source) },
		availableContentRating = if (!settings.isNsfwContentDisabled) {
			EnumSet.of(ContentRating.SAFE, ContentRating.ADULT)
		} else {
			emptySet()
		},
		availableContentTypes = availableKinds(),
	)

	/**
	 * The two choices of the list, as the types they are filtered by: comics, and books (the type of novels where
	 * there is no type for books). Nothing is known before the first listing, and then both are offered.
	 */
	private fun availableKinds(): Set<ContentType> {
		if (knownKinds?.let { it.size < 2 } == true) {
			return emptySet()
		}
		return EnumSet.of(ContentType.COMICS, BOOK_CONTENT_TYPE ?: ContentType.NOVEL)
	}

	override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<Manga> {
		if (offset > 0) {
			return emptyList()
		}
		val list = getRawList()
		knownKinds = list.mapTo(HashSet()) { it.kind }
		if (settings.isNsfwContentDisabled) {
			list.removeAll { it.manga.isNsfw() }
		}
		if (filter != null) {
			val query = filter.query
			if (!query.isNullOrEmpty()) {
				list.retainAll { x -> x.isMatchesQuery(query) }
			}
			if (filter.tags.isNotEmpty()) {
				list.retainAll { x -> x.containsTags(filter.tags.mapToSet { it.title }) }
			}
			if (filter.tagsExclude.isNotEmpty()) {
				list.removeAll { x -> x.containsAnyTag(filter.tagsExclude.mapToSet { it.title }) }
			}
			LocalKinds.wanted(filter.types)?.let { wanted ->
				list.retainAll { it.kind == wanted }
			}
			filter.contentRating.singleOrNull()?.let { contentRating ->
				val isNsfw = contentRating == ContentRating.ADULT
				list.retainAll { it.manga.isNsfw() == isNsfw }
			}
			if (!query.isNullOrEmpty() && order == SortOrder.RELEVANCE) {
				list.sortBy { it.manga.title.levenshteinDistance(query) }
			}
		}
		when (order) {
			SortOrder.ALPHABETICAL -> list.sortWith(compareBy(AlphanumComparator()) { x -> x.manga.title })
			SortOrder.RATING -> list.sortByDescending { it.manga.rating }
			SortOrder.NEWEST,
			SortOrder.UPDATED -> list.sortWith(compareBy({ -it.createdAt }, { it.manga.id }))

			else -> Unit
		}
		return list.unwrap()
	}

	override suspend fun getDetails(manga: Manga): Manga = when {
		!manga.isLocal -> requireNotNull(findSavedManga(manga, withDetails = true)?.manga) {
			"Manga is not local or saved"
		}

		else -> LocalMangaParser(manga.url.toUri(), pdfStartTitle).getManga(withDetails = true).manga
	}

	override suspend fun getPages(chapter: MangaChapter): List<MangaPage> {
		return LocalMangaParser(chapter.url.toUri()).getPages(chapter)
	}

	suspend fun delete(manga: Manga): Boolean {
		val file = manga.url.toUri().toFile()
		val result = file.deleteAwait()
		if (result) {
			localMangaIndex.delete(manga.id)
			localStorageChanges.emit(null)
		}
		return result
	}

	suspend fun deleteChapters(manga: Manga, ids: Set<Long>) = lock.withLock(manga) {
		val subject = if (manga.isLocal) manga else checkNotNull(findSavedManga(manga, withDetails = false)) {
			"Manga is not stored on local storage"
		}.manga
		// Without an index the chapters are numbered by position, so deleting one renumbers the ones after it
		val before = if (hasPositionalChapterIds(subject)) getDetails(subject).chapters else null
		try {
			LocalMangaUtil(subject).deleteChapters(ids)
		} finally {
			// Also when it stopped half way: the chapters deleted until then have already moved the others
			if (before != null) {
				runCatchingCancellable { getDetails(subject).chapters.orEmpty() }.getOrNull()?.let { after ->
					followRenumberedChapters(subject.id, ChapterIdRemap.of(before, after))
				}
			}
		}
		val updated = getDetails(subject)
		localStorageChanges.emit(LocalManga(updated))
	}

	private suspend fun hasPositionalChapterIds(manga: Manga): Boolean = runCatchingCancellable {
		LocalMangaParser(manga.url.toUri()).getMangaInfo() == null
	}.getOrDefault(false)

	/** The reading place, the bookmarks and the text highlights keep pointing at the same chapters after their ids moved. */
	private suspend fun followRenumberedChapters(mangaId: Long, remap: Map<Long, Long>) {
		if (remap.isEmpty()) {
			return
		}
		runCatchingCancellable {
			database.withTransaction {
				for ((oldId, newId) in remap) {
					database.getHistoryDao().replaceChapterId(mangaId, oldId, newId)
					database.getBookmarksDao().replaceChapterId(mangaId, oldId, newId)
					database.getTextHighlightDao().replaceChapterId(mangaId, oldId, newId)
				}
			}
		}.onFailure {
			it.printStackTraceDebug()
		}
	}

	suspend fun getRemoteManga(localManga: Manga): Manga? {
		return runCatchingCancellable {
			LocalMangaParser(localManga.url.toUri()).getMangaInfo()?.takeUnless { it.isLocal }
		}.onFailure {
			it.printStackTraceDebug()
		}.getOrNull()
	}

	private val unindexedScanLock = Any()
	private var unindexedScanSnapshot: List<String> = emptyList()
	private var unindexedScanIds: Map<Long, File> = emptyMap()

	suspend fun findSavedManga(remoteManga: Manga, withDetails: Boolean = true): LocalManga? = runCatchingCancellable {
		// very fast path
		localMangaIndex.get(remoteManga.id, withDetails)?.let { cached ->
			return@runCatchingCancellable cached
		}
		// fast path
		LocalMangaParser.find(storageManager.getReadableDirs(), remoteManga)?.let {
			return it.getManga(withDetails)
		}
		// slow path: only inspect files that are not already tracked in localMangaIndex,
		// and reuse the parsed id map while the set of unindexed files is unchanged
		val indexedPaths = localMangaIndex.findAllPaths()
		val unindexedFiles = getAllFiles().filter { it.path !in indexedPaths }.toList()
		if (unindexedFiles.isEmpty()) {
			return@runCatchingCancellable null
		}
		val snapshot = unindexedFiles.map { "${it.path}|${it.length()}|${it.lastModified()}" }
		val cachedIds = synchronized(unindexedScanLock) {
			if (snapshot == unindexedScanSnapshot) unindexedScanIds else null
		}
		if (cachedIds != null) {
			val matchedFile = cachedIds[remoteManga.id] ?: return@runCatchingCancellable null
			return@runCatchingCancellable LocalMangaParser.getOrNull(matchedFile)?.getManga(withDetails)
		}
		val discovered = HashMap<Long, File>()
		var matched: LocalMangaParser? = null
		for (file in unindexedFiles) {
			val mangaInput = LocalMangaParser.getOrNull(file) ?: continue
			val mangaInfo = runCatchingCancellable { mangaInput.getMangaInfo() }.onFailure {
				it.printStackTraceDebug()
			}.getOrNull() ?: continue
			discovered[mangaInfo.id] = file
			if (mangaInfo.id == remoteManga.id && matched == null) {
				matched = mangaInput
			}
		}
		synchronized(unindexedScanLock) {
			unindexedScanSnapshot = snapshot
			unindexedScanIds = discovered
		}
		matched?.getManga(withDetails)
	}.onSuccess { x: LocalManga? ->
		if (x != null) {
			localMangaIndex.put(x)
		}
	}.onFailure {
		it.printStackTraceDebug()
	}.getOrNull()

	override suspend fun getPageUrl(page: MangaPage) = page.url

	override suspend fun getRelated(seed: Manga): List<Manga> = emptyList()

	suspend fun getOutputDir(manga: Manga, fallback: File?): File? {
		val defaultDir = fallback?.takeIfWriteable() ?: storageManager.getDefaultWriteableDir()
		if (defaultDir != null && LocalMangaOutput.get(defaultDir, manga) != null) {
			return defaultDir
		}
		return storageManager.getWriteableDirs()
			.firstOrNull {
				LocalMangaOutput.get(it, manga) != null
			} ?: defaultDir
	}

	suspend fun cleanup(): Boolean {
		if (lock.isNotEmpty()) {
			return false
		}
		val dirs = storageManager.getWriteableDirs()
		runInterruptible(Dispatchers.IO) {
			val filter = TempFileFilter()
			dirs.forEach { dir ->
				dir.withChildren { children ->
					children.forEach { child ->
						if (filter.accept(child)) {
							child.deleteRecursively()
						}
					}
				}
			}
		}
		return true
	}

	fun getRawListAsFlow(): Flow<LocalManga> = channelFlow {
		val files = getAllFiles()
		val dispatcher = Dispatchers.IO.limitedParallelism(MAX_PARALLELISM)
		for (file in files) {
			launch(dispatcher) {
				runCatchingCancellable {
					LocalMangaParser.getOrNull(file)?.getManga(withDetails = false)
				}.onFailure { e ->
					e.printStackTraceDebug()
				}.onSuccess { m ->
					if (m != null) send(m)
				}
			}
		}
	}

	private suspend fun getRawList(): ArrayList<LocalManga> = getRawListAsFlow().toCollection(ArrayList())

	private suspend fun getAllFiles() = storageManager.getReadableDirs()
		.asSequence()
		.flatMap { dir ->
			dir.withChildren { children -> children.filterNot { it.isHidden || it.shouldSkip() }.toList() }
		}

	private fun Collection<LocalManga>.unwrap(): List<Manga> = map { it.manga }

	private fun File.shouldSkip(): Boolean = isDirectory && File(this, FILENAME_SKIP).exists()
}
