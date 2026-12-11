package org.koitharu.kotatsu.reader.text

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.exceptions.NotTextChapterException
import org.koitharu.kotatsu.core.exceptions.resolve.CaptchaAutoResolveCoordinator
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches the chapters of novel and book sources and prepares them for the text reader. A source gives one page per
 * chapter whose text comes back from `getPageUrl` as a `data:` address; that text is kept on disk, so that reopening or
 * rotating a chapter does not go to the network again, and it is prepared afresh each time it is shown.
 */
@Singleton
class RemoteChapterLoader @Inject constructor(
	private val cache: RemoteChapterCache,
	private val repositoryFactory: MangaRepository.Factory,
	private val captchaCoordinator: CaptchaAutoResolveCoordinator,
) {

	// One fetch at a time: a prefetch of the next chapter and its being opened must not both go to the site
	private val fetchLock = Mutex()

	// Tiny in-memory LRU of sanitized chapters (last 3 opened) so resuming a book skips disk I/O
	// and Jsoup parsing while keeping a single file per chapter on disk (no double cache).
	private val sanitizedCacheLock = Any()
	private val sanitizedCache = object : LinkedHashMap<String, SanitizedChapter>(4, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SanitizedChapter>?): Boolean =
			size > MAX_PREPARED_MEMORY_ENTRIES
	}

	private val nativeCacheLock = Any()
	private val nativeCache = object : LinkedHashMap<String, NativeChapter>(4, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NativeChapter>?): Boolean =
			size > MAX_PREPARED_MEMORY_ENTRIES
	}

	/**
	 * Loads a remote chapter directly into native [NativeBlock]s for the RecyclerView/ViewPager2
	 * reader (no WebView HTML assembly). Shares the single disk cache entry in [RemoteChapterCache].
	 */
	suspend fun loadNative(manga: Manga, chapter: MangaChapter, interactive: Boolean = true): NativeChapter {
		val key = RemoteText.cacheKey(manga.source.name, chapter.url)
		synchronized(nativeCacheLock) { nativeCache[key] }?.let { mem ->
			if (withContext(Dispatchers.IO) { cache.touchIfPresent(key) }) {
				return mem
			}
			synchronized(nativeCacheLock) { nativeCache.remove(key) }
		}
		val sanitized = loadSanitized(key, manga, chapter, interactive)
		val nativeChapter = withContext(Dispatchers.Default) {
			NativeChapterParser.parse(sanitized.html, remotePageUrl = sanitized.publicUrl.ifEmpty { null })
		}
		synchronized(nativeCacheLock) { nativeCache[key] = nativeChapter }
		return nativeChapter
	}

	/**
	 * @param interactive whether a Cloudflare check may be started for the user; a prefetch only waits for one
	 * @throws NotTextChapterException when the source gave something other than text
	 */
	suspend fun load(manga: Manga, chapter: MangaChapter, interactive: Boolean = true): PreparedChapter {
		val key = RemoteText.cacheKey(manga.source.name, chapter.url)
		val sanitized = loadSanitized(key, manga, chapter, interactive)
		// Fast string assembly (<5ms) so CSP, fresh nonce, styles, and reader script always come from live app code
		return withContext(Dispatchers.Default) {
			ChapterHtml.assemble(sanitized, isRemote = true)
		}
	}

	/**
	 * The raw HTML of a chapter that is in the cache already, or null; never goes to the site. For searching and
	 * measuring, so it does not count as a use of the chapter.
	 */
	suspend fun cachedHtml(manga: Manga, chapter: MangaChapter): String? = withContext(Dispatchers.IO) {
		cache.peek(RemoteText.cacheKey(manga.source.name, chapter.url))?.html
	}

	/** Snapshot of cached chapter keys on disk so [BookSearcher] can skip uncached chapters in O(1) without stat calls. */
	fun cachedKeys(): Set<String> = cache.existingKeys()

	/** Brings the chapter into the cache, if it is not there already. Errors are the caller's to ignore. */
	suspend fun prefetch(manga: Manga, chapter: MangaChapter) {
		val key = RemoteText.cacheKey(manga.source.name, chapter.url)
		loadSanitized(key, manga, chapter, interactive = false)
	}

	private suspend fun loadSanitized(
		key: String,
		manga: Manga,
		chapter: MangaChapter,
		interactive: Boolean,
	): SanitizedChapter {
		synchronized(sanitizedCacheLock) { sanitizedCache[key] }?.let { mem ->
			if (withContext(Dispatchers.IO) { cache.touchIfPresent(key) }) {
				return mem
			}
			synchronized(sanitizedCacheLock) { sanitizedCache.remove(key) }
		}
		withContext(Dispatchers.IO) { cache.getSanitized(key, ChapterHtml.PREP_VERSION) }?.let { disk ->
			synchronized(sanitizedCacheLock) { sanitizedCache[key] = disk }
			return disk
		}
		return fetchLock.withLock {
			withContext(Dispatchers.IO) { cache.getSanitized(key, ChapterHtml.PREP_VERSION) }?.let { disk ->
				synchronized(sanitizedCacheLock) { sanitizedCache[key] = disk }
				return@withLock disk
			}
			val text = cached(key) ?: captchaCoordinator.runWithVerification(manga.source, mayStartVerification = interactive) {
				fetch(manga, chapter)
			}
			val sanitized = withContext(Dispatchers.Default) {
				ChapterHtml.sanitizeAndNumber(text.html, remotePageUrl = text.publicUrl)
			}
			withContext(Dispatchers.IO) {
				cache.putSanitized(key, ChapterHtml.PREP_VERSION, sanitized)
			}
			synchronized(sanitizedCacheLock) { sanitizedCache[key] = sanitized }
			sanitized
		}
	}

	private suspend fun cached(key: String): RemoteChapterText? = withContext(Dispatchers.IO) { cache.get(key) }

	private suspend fun fetch(manga: Manga, chapter: MangaChapter): RemoteChapterText {
		val repository = repositoryFactory.create(manga.source)
		val page = repository.getPages(chapter).firstOrNull()
			?: throw NotTextChapterException("Chapter ${chapter.url} has no pages")
		val address = repository.getPageUrl(page)
		val html = RemoteText.decodeDataUrl(address)
			?: throw NotTextChapterException("Chapter ${chapter.url} is not text: ${address.take(80)}")
		return RemoteChapterText(html = html, publicUrl = ChapterAddress.publicUrl(manga, repository, page, chapter))
	}

	private companion object {
		const val MAX_PREPARED_MEMORY_ENTRIES = 3
	}
}
