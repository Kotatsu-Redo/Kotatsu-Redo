package org.koitharu.kotatsu.core.model

import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource

private val TEXT_PAGE_EXTENSIONS = arrayOf(".xhtml", ".html", ".htm", ".txt")

// The zip address the app writes, and the older ones it still reads (see Uri.isZipUri)
private val ZIP_SCHEMES = arrayOf("$URI_SCHEME_ZIP:", "zip:", "cbz:")

/** Whether [url] names an entry inside an archive of the device, such as a document of an EPUB. */
fun isZipEntryAddress(url: String): Boolean {
	val lower = url.trim().lowercase()
	return ZIP_SCHEMES.any { lower.startsWith(it) } && '#' in lower
}

/**
 * Whether a page is text to be read rather than an image to be decoded: a book chapter inside a local EPUB, or (later)
 * the inline text of a remote novel. The image reader and everything that feeds it must leave such pages alone.
 *
 * Only the device's own files (`file:` and zip entry addresses) and `data:text/` addresses can be text pages. A site's
 * page address never is, not even a relative one: parsers return addresses such as `/manga/x/c001/2.html` for pages
 * whose picture they find later, and those are image pages. Remote novels carry their text in a `data:` address.
 */
fun isTextPageUrl(url: String): Boolean {
	val lower = url.trim().lowercase()
	if (lower.startsWith("data:text/")) {
		return true
	}
	if (!lower.startsWith("file:") && ZIP_SCHEMES.none { lower.startsWith(it) }) {
		return false
	}
	// A zip address keeps the entry in its fragment; anything else may carry a query we have to ignore
	val target = if ('#' in lower) {
		lower.substringAfter('#')
	} else {
		lower.substringBefore('?')
	}
	return TEXT_PAGE_EXTENSIONS.any { target.endsWith(it) }
}

fun MangaPage.isTextPage(): Boolean = isTextPageUrl(url)

/** A chapter is text if any of its pages is; the two kinds are never mixed in one chapter. */
fun List<MangaPage>.isTextChapter(): Boolean = any { it.isTextPage() }

/** Novels and books are text whatever the site; both are read in the text reader, never by the image reader. */
fun ContentType?.isTextContentType(): Boolean = this == ContentType.NOVEL || (this != null && name == BOOK_TYPE_NAME)

/**
 * `ContentType.BOOK` is new in parsers contract 2. It is found by name, so that the app builds and runs against
 * contract 1 as well, where it does not exist and this is null.
 */
const val BOOK_TYPE_NAME = "BOOK"

val BOOK_CONTENT_TYPE: ContentType? = ContentType.entries.firstOrNull { it.name == BOOK_TYPE_NAME }

/**
 * Whether this source is a text source (novels, books). Cheap and offline: it only looks at the content type the
 * parser declares. The pages of such a source carry web addresses, so [isTextPage] cannot tell them apart.
 */
fun MangaSource.isTextSource(): Boolean = (unwrap() as? ParserMangaSource)?.contentType.isTextContentType()

/** Whether this title belongs to a text source; see [isTextSource]. */
fun Manga.isTextContent(): Boolean = source.isTextSource()

/** Whether this title is a book or novel (text source or local EPUB/FB2/PDF file). */
fun Manga.isBookOrNovel(): Boolean = isTextContent() || hasBookFileExtension(url)

/** Whether this title is a single-file local book (EPUB, PDF, or FB2). */
fun Manga.isSingleFileBook(): Boolean = isLocal && hasBookFileExtension(url)

private fun hasBookFileExtension(url: String): Boolean {
	val clean = url.substringBefore('#').substringBefore('?')
	return clean.endsWith(".epub", ignoreCase = true) ||
		clean.endsWith(".fb2", ignoreCase = true) ||
		clean.endsWith(".pdf", ignoreCase = true)
}
