package org.koitharu.kotatsu.reader.text

import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isTextContent
import org.koitharu.kotatsu.core.model.isTextPageUrl
import org.koitharu.kotatsu.local.data.hasEpubExtension
import org.koitharu.kotatsu.parsers.model.Manga

/**
 * Whether this title is a book to be read as text. It is a cheap test on purpose, as it runs for every title the image
 * reader is asked to open: the title is from a novel or book source, the file is an EPUB, or the first chapter is a text
 * document of the book.
 */
fun Manga.isTextBook(): Boolean {
	// The chapters of a novel or book source are fetched by the text reader itself
	if (isTextContent()) {
		return true
	}
	if (!isLocal) {
		return false
	}
	if (hasEpubExtension(url.substringBefore('#').substringBefore('?'))) {
		return true
	}
	val first = chapters?.firstOrNull() ?: return false
	return isTextPageUrl(first.url)
}
