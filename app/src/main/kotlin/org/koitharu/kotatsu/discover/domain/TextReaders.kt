package org.koitharu.kotatsu.discover.domain

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import org.koitharu.kotatsu.core.model.isTextContentType
import org.koitharu.kotatsu.core.model.toMangaSources
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When novels and books belong in the suggestions and on the Explore screen: for readers who read them, and for nobody
 * else, who would only find them in the way. These are the decisions, apart from where the facts come from.
 */
object TextReading {

	/** The types Explore always offers; what the others are is up to [exploreTypes]. */
	val COMIC_TYPES = listOf(ContentType.MANGA, ContentType.MANHWA, ContentType.MANHUA)

	/**
	 * Whether the reader's history or favourites hold a text title: a novel or book of a source, or a book on the
	 * device (an EPUB, which is also what a text file is made into).
	 *
	 * @param sourceTypes the content type of each source the titles come from, null for one that has none
	 * @param hasLocalBook whether a title of the device's own storage is an EPUB
	 */
	fun readsText(sourceTypes: Collection<ContentType?>, hasLocalBook: Boolean): Boolean =
		hasLocalBook || sourceTypes.any { it.isTextContentType() }

	/**
	 * The type chips of Explore. Novels and books only for those who [readsText], and each only if a source of that type
	 * is enabled, as a chip with nothing behind it would only ever show an empty list. [bookType] is null where the
	 * parsers have no type for books.
	 */
	fun exploreTypes(
		readsText: Boolean,
		enabledTypes: Set<ContentType>,
		bookType: ContentType? = BOOK_CONTENT_TYPE,
	): List<ContentType> = buildList {
		addAll(COMIC_TYPES)
		if (readsText) {
			if (ContentType.NOVEL in enabledTypes) add(ContentType.NOVEL)
			if (bookType != null && bookType in enabledTypes) add(bookType)
		}
	}

	/**
	 * Whether a source belongs among those asked for [type] on Explore. A text type is only asked of sources of that
	 * type; no type asks every source, the text ones only for those who [readsText].
	 */
	fun usesSource(sourceType: ContentType?, type: ContentType?, readsText: Boolean): Boolean = when {
		type != null && type.isTextContentType() -> readsText && sourceType == type
		else -> readsText || !sourceType.isTextContentType()
	}
}

/**
 * The fact [TextReading.readsText] needs, from the reader's history and favourites. It is a few short queries over
 * the sources of the library, not over its titles, and is kept for a while: the suggestions worker and every rebuild of
 * Explore ask, and the answer rarely changes.
 */
@Singleton
class TextReaders @Inject constructor(
	private val database: MangaDatabase,
) {

	private val lock = Mutex()

	@Volatile
	private var cached: Pair<Boolean, Long>? = null

	suspend fun readsText(): Boolean {
		fresh()?.let { return it }
		return lock.withLock {
			// Another caller may have found out while this one waited
			fresh() ?: compute().also { cached = it to System.currentTimeMillis() }
		}
	}

	/** After something that may have changed the answer, such as a refresh. */
	fun invalidate() {
		cached = null
	}

	private fun fresh(): Boolean? = cached?.takeIf { System.currentTimeMillis() - it.second < MAX_AGE_MS }?.first

	private suspend fun compute(): Boolean {
		val history = database.getHistoryDao()
		val favourites = database.getFavouritesDao()
		val types = (history.findAllSources() + favourites.findAllSources()).distinct()
			.toMangaSources()
			.map { (it.unwrap() as? ParserMangaSource)?.contentType }
		return TextReading.readsText(types, history.hasLocalBooks() || favourites.hasLocalBooks())
	}

	private companion object {

		const val MAX_AGE_MS = 2 * 60 * 1000L
	}
}
