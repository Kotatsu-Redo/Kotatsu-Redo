package org.koitharu.kotatsu.local.data

import org.koitharu.kotatsu.core.model.isTextContentType
import org.koitharu.kotatsu.parsers.model.ContentType

/** What a title of local storage is for the "Books" and "Comics" choice of its list. */
enum class LocalKind {
	BOOK,
	COMIC,
}

object LocalKinds {

	/**
	 * Told from what the parser has already read to list the title, so that sorting the list into books and comics
	 * never opens an archive again: a book is an EPUB (also one made from a text file, which is an EPUB too), a PDF, or
	 * a download of something that is text at its source, a novel or a book. Everything else is a comic.
	 *
	 * @param fileName the name of the file or folder
	 * @param isEpubBook whether it is an EPUB, which a zip with another name can also be
	 * @param indexedSourceIsText whether the `index.json` of a download names a novel or book source; false without one
	 */
	fun of(fileName: String, isEpubBook: Boolean, indexedSourceIsText: Boolean): LocalKind = when {
		isEpubBook || hasEpubExtension(fileName) || hasPdfExtension(fileName) || indexedSourceIsText -> LocalKind.BOOK
		else -> LocalKind.COMIC
	}

	/**
	 * What a filter of types asks for. Novels and books mean the books, every other type the comics, and asking for both
	 * (or for neither) is not asking for anything: null.
	 */
	fun wanted(types: Collection<ContentType>): LocalKind? {
		val books = types.any { it.isTextContentType() }
		val comics = types.any { !it.isTextContentType() }
		return when {
			books && !comics -> LocalKind.BOOK
			comics && !books -> LocalKind.COMIC
			else -> null
		}
	}
}
