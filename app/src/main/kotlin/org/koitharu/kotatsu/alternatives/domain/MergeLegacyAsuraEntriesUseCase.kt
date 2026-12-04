package org.koitharu.kotatsu.alternatives.domain

import android.util.Log
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaLinkResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.almostEquals
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

/**
 * Merges AsuraComic entries saved under a link that still carries Asura's rotating slug token into the entry
 * the source gives the same series today.
 *
 * Asura adds one site-wide token to every series link (`/comics/<slug>-00dcbf97`) and changes it whenever the
 * site is redeployed, which is when new chapters go up. Parser versions from before the token was dropped kept
 * it in the stored url, and so in the id, of every manga and chapter: each redeploy made every series a new
 * manga to the app. A favourite, its feed entry and the copy opened from the source could be three different
 * manga, each at a different chapter, and the favourite stopped getting updates.
 *
 * The parser now stores the bare slug, but nothing joined back what was split before. Each stale entry is moved
 * onto the entry for the bare slug the way a manual migration would move it: favourites, history, feed tracking
 * and scrobbling. Where the clean entry was read more recently, its reading position is the one kept.
 *
 * A single query when there is nothing to do. An entry that cannot be merged (offline, or the series renamed on
 * the site, so the bare slug leads nowhere) is left as it is and tried again on the next start.
 */
class MergeLegacyAsuraEntriesUseCase @Inject constructor(
	private val mangaDataRepository: MangaDataRepository,
	private val linkResolver: MangaLinkResolver,
	private val migrateUseCase: MigrateUseCase,
	private val networkState: NetworkState,
) {

	suspend operator fun invoke() {
		val source = MangaSource(SOURCE_NAME)
		if (source == UnknownMangaSource) {
			return
		}
		val stale = mangaDataRepository.findLibraryMangaBySource(source).mapNotNull { manga ->
			val cleanUrl = canonicalAsuraUrl(manga.url)
			if (cleanUrl == null || cleanUrl == manga.url) null else manga to cleanUrl
		}
		if (stale.isEmpty() || !networkState.value) {
			return
		}
		Log.i(TAG, "Found ${stale.size} AsuraComic entries under a stale url")
		// Several stale entries (one per token they were saved under) can lead to the same series
		val targets = HashMap<String, Manga>()
		for ((manga, cleanUrl) in stale) {
			runCatchingCancellable {
				val target = targets[cleanUrl] ?: linkResolver.resolveFresh(source, cleanUrl).also {
					targets[cleanUrl] = it
				}
				// A slug can end in eight hex digits of its own (a date), and without them be another series
				if (!target.isSameSeriesAs(manga)) {
					Log.w(TAG, "Not merging ${manga.url}: $cleanUrl is \"${target.title}\", not \"${manga.title}\"")
					return@runCatchingCancellable
				}
				// With the chapters stored for it: those still have the ids its history points at
				val old = mangaDataRepository.findMangaById(manga.id, withChapters = true) ?: manga
				migrateUseCase(old, target, keepNewerTargetHistory = true)
			}.onFailure { e ->
				Log.w(TAG, "Could not merge ${manga.url} into $cleanUrl", e)
			}
		}
	}

	private fun Manga.isSameSeriesAs(other: Manga): Boolean {
		if (other.title.isBlank()) {
			return true // nothing to compare with, and the slug matched
		}
		val titles = altTitles + title
		return titles.any { it.almostEquals(other.title, TITLE_THRESHOLD) } ||
			other.altTitles.any { alt -> titles.any { it.almostEquals(alt, TITLE_THRESHOLD) } }
	}

	private companion object {

		const val TITLE_THRESHOLD = 0.2f
		const val TAG = "LegacyAsuraEntries"
		const val SOURCE_NAME = "ASURASCANS"
	}
}

private val slugTokenRegex = Regex("""-[0-9a-f]{8}$""")

/**
 * The url the AsuraComic parser stores today for the series at [url], which may be one saved by an older version
 * of it: `/comics/<slug>-<token>`, `/series/<slug>-<token>` from when the site was asuracomic.net, or either
 * one absolute. Null if [url] is not a series url.
 */
internal fun canonicalAsuraUrl(url: String): String? {
	val segments = url.substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
	val index = segments.indexOfFirst { it == "comics" || it == "series" }
	if (index < 0) {
		return null
	}
	val slug = segments.getOrNull(index + 1)?.replace(slugTokenRegex, "")?.ifEmpty { null } ?: return null
	return "/comics/$slug"
}
