package org.koitharu.kotatsu.search.domain

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.BOOK_CONTENT_TYPE
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isBookOrNovel
import org.koitharu.kotatsu.core.model.isTextSource
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource

/**
 * Narrowing for global search so readers can look specifically for manga/comics, novels, or books
 * without mixing results together.
 */
enum class SearchContentFilter(@StringRes val titleResId: Int) {

	ALL(R.string.all),
	MANGA(R.string.content_type_manga),
	MANHWA(R.string.content_type_manhwa),
	MANHUA(R.string.content_type_manhua),
	NOVEL(R.string.content_type_novels_plural),
	BOOK(R.string.content_type_books_plural),
	COMICS(R.string.comics_and_manga),
	;

	fun matchesSource(source: MangaSource): Boolean = when (this) {
		ALL -> true
		MANGA -> (source.unwrap() as? ParserMangaSource)?.contentType == ContentType.MANGA
		MANHWA -> (source.unwrap() as? ParserMangaSource)?.contentType == ContentType.MANHWA
		MANHUA -> (source.unwrap() as? ParserMangaSource)?.contentType == ContentType.MANHUA
		COMICS -> !source.isTextSource()
		NOVEL -> {
			val unwrapped = source.unwrap()
			unwrapped == LocalMangaSource || (unwrapped as? ParserMangaSource)?.contentType == ContentType.NOVEL
		}

		BOOK -> {
			val unwrapped = source.unwrap()
			val bookType = BOOK_CONTENT_TYPE
			unwrapped == LocalMangaSource ||
				(bookType != null && (unwrapped as? ParserMangaSource)?.contentType == bookType)
		}
	}

	fun matchesManga(manga: Manga): Boolean = when (this) {
		ALL -> true
		MANGA -> (manga.source.unwrap() as? ParserMangaSource)?.contentType == ContentType.MANGA
		MANHWA -> (manga.source.unwrap() as? ParserMangaSource)?.contentType == ContentType.MANHWA
		MANHUA -> (manga.source.unwrap() as? ParserMangaSource)?.contentType == ContentType.MANHUA
		COMICS -> !manga.isBookOrNovel()
		NOVEL -> {
			val unwrapped = manga.source.unwrap()
			(unwrapped as? ParserMangaSource)?.contentType == ContentType.NOVEL ||
				(unwrapped == LocalMangaSource && manga.isBookOrNovel())
		}

		BOOK -> {
			val unwrapped = manga.source.unwrap()
			val bookType = BOOK_CONTENT_TYPE
			(bookType != null && (unwrapped as? ParserMangaSource)?.contentType == bookType) ||
				(unwrapped == LocalMangaSource && manga.isBookOrNovel())
		}
	}

	companion object {

		/** Returns filters supported by the active parser contract (hiding [BOOK] if unavailable). */
		fun available(availableTypes: Set<ContentType>? = null): List<SearchContentFilter> = buildList {
			add(ALL)
			if (availableTypes == null || ContentType.MANGA in availableTypes) {
				add(MANGA)
			}
			if (availableTypes == null || ContentType.MANHWA in availableTypes) {
				add(MANHWA)
			}
			if (availableTypes == null || ContentType.MANHUA in availableTypes) {
				add(MANHUA)
			}
			if (availableTypes == null || ContentType.NOVEL in availableTypes) {
				add(NOVEL)
			}
			val bookType = BOOK_CONTENT_TYPE
			if (bookType != null && (availableTypes == null || bookType in availableTypes)) {
				add(BOOK)
			}
			add(COMICS)
		}

		fun fromName(name: String?): SearchContentFilter = entries.firstOrNull { it.name == name } ?: ALL
	}
}
