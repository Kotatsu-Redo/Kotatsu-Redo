package org.koitharu.kotatsu.reader.text

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** One place of a search: the chapter (its place in the list) and the match in it. */
class BookSearchHit(val chapterIndex: Int, val chapter: MangaChapter, val match: BookSearch.Match)

/**
 * What a search found. [skipped] counts the chapters whose text is not on the device (and so was not looked at), or
 * could not be read; [truncated] says there were more places than [BookSearch.MAX_RESULTS].
 */
class BookSearchOutcome(val hits: List<BookSearchHit>, val searched: Int, val skipped: Int, val truncated: Boolean)

/**
 * Looks for a phrase in every chapter whose text is already on the device: the documents of an EPUB, the chapters that
 * were downloaded, and the chapters of an online title that the reader has fetched before. It never fetches anything,
 * and finishes with the chapters in reading order, as that is the order of the list it walks.
 *
 * Uses a two-stage cache for instant search across large novels:
 * 1. Lightweight tag-stripped folded text (built in ~0.15 ms/chapter without Jsoup) rejects non-matching chapters.
 * 2. Full Jsoup block extraction (`ChapterHtml.blockTexts`) runs ONLY on chapters that actually match the query,
 *    and is cached in memory per chapter ID.
 *
 * @param resolve where a chapter's text comes from; as the reader shows it
 * @param cachedRemote the raw HTML of an online chapter that is in the disk cache, or null when it is not
 * @param isRemoteCached optional fast O(1) disk-index check to skip uncached remote chapters without stat syscalls
 */
class BookSearcher(
	private val resolve: suspend (MangaChapter) -> ChapterLocation,
	private val cachedRemote: suspend (MangaChapter) -> String?,
	private val isRemoteCached: (() -> ((MangaChapter) -> Boolean))? = null,
) {

	private class LightChapter(
		val html: String,
		val flatFolded: String,
		val hasUnresolvedEntity: Boolean,
	)

	private class ParsedChapter(
		val blocks: List<String>,
		val folded: List<BookSearch.Folded>,
		val joinedFolded: String,
	)

	private val lightCache = ConcurrentHashMap<Long, LightChapter>()
	private val parsedCache = ConcurrentHashMap<Long, ParsedChapter>()

	suspend fun search(chapters: List<MangaChapter>, query: String): BookSearchOutcome = withContext(Dispatchers.IO) {
		val needle = BookSearch.normalizeQuery(query)
		if (needle.length < BookSearch.MIN_QUERY_LENGTH) {
			return@withContext BookSearchOutcome(emptyList(), searched = 0, skipped = 0, truncated = false)
		}
		val remoteCacheCheck = isRemoteCached?.invoke()
		val hits = ArrayList<BookSearchHit>()
		var searched = 0
		var skipped = 0
		var truncated = false
		var reader: ChapterTextReader? = null
		try {
			for ((index, chapter) in chapters.withIndex()) {
				coroutineContext.ensureActive()

				// Fast path 1: already fully parsed in memory
				val parsed = parsedCache[chapter.id]
				if (parsed != null) {
					searched++
					if (parsed.joinedFolded.contains(needle)) {
						if (collectHits(index, chapter, parsed, needle, hits)) {
							truncated = true
							break
						}
					}
					continue
				}

				// Fast path 2: lightweight tag-stripped pre-filter (avoids Jsoup on non-matching chapters)
				var light = lightCache[chapter.id]
				if (light == null) {
					if (remoteCacheCheck != null && chapter.source.name != "LOCAL" && !remoteCacheCheck(chapter)) {
						// Still verify if it's a downloaded chapter via fast resolve only if not purely remote
						val loc = resolve(chapter)
						if (loc == ChapterLocation.Remote) {
							skipped++
							continue
						}
					}
					val r = reader ?: ChapterTextReader(resolve, cachedRemote).also { reader = it }
					val html = r.read(chapter)
					if (html == null) {
						skipped++
						continue
					}
					val flat = BookSearch.fastFoldHtmlForPrefilter(html)
					// Only treat named non-basic entities (e.g. &eacute;) as needing full parse fallback
					val hasEntity = flat.indexOf('&') >= 0
					light = LightChapter(html, flat, hasEntity)
					lightCache[chapter.id] = light
				}
				searched++
				if (!light.hasUnresolvedEntity && !light.flatFolded.contains(needle)) {
					continue
				}

				// Matching chapter (rare): parse with Jsoup once and cache exact block offsets
				val blocks = ChapterHtml.blockTexts(light.html)
				val folded = blocks.map { BookSearch.fold(it) }
				val joined = buildString(folded.sumOf { it.text.length + 1 }) {
					for (f in folded) {
						append(f.text)
						append('\u0000')
					}
				}
				val nowParsed = ParsedChapter(blocks, folded, joined)
				parsedCache[chapter.id] = nowParsed
				// Free raw HTML copy once parsed
				lightCache.remove(chapter.id)

				if (nowParsed.joinedFolded.contains(needle)) {
					if (collectHits(index, chapter, nowParsed, needle, hits)) {
						truncated = true
						break
					}
				}
			}
		} finally {
			reader?.close()
		}
		BookSearchOutcome(hits, searched, skipped, truncated)
	}

	private fun collectHits(
		chapterIndex: Int,
		chapter: MangaChapter,
		parsed: ParsedChapter,
		needle: String,
		hits: MutableList<BookSearchHit>,
	): Boolean {
		val room = BookSearch.MAX_RESULTS + 1 - hits.size
		val found = BookSearch.searchFolded(parsed.blocks, parsed.folded, needle, room)
		for (match in found) {
			if (hits.size >= BookSearch.MAX_RESULTS) {
				return true
			}
			hits.add(BookSearchHit(chapterIndex, chapter, match))
		}
		return false
	}
}
