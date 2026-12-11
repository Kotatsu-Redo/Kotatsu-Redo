package org.koitharu.kotatsu.reader.text

import org.koitharu.kotatsu.core.exceptions.NotTextChapterException
import org.koitharu.kotatsu.core.model.isTextPageUrl
import org.koitharu.kotatsu.core.model.isZipEntryAddress

/** Where the text of one chapter is to be read from. Decided per chapter, as a title can mix both kinds. */
sealed interface ChapterLocation {

	/**
	 * A document inside a file of the device: a chapter of an EPUB, or a chapter of a novel that was downloaded (which
	 * is stored as an HTML entry of its archive and read exactly like one of a book).
	 */
	data class Entry(val source: ChapterSource) : ChapterLocation

	/** A chapter of a novel or book source that is not on the device and is fetched from the site. */
	data object Remote : ChapterLocation
}

object ChapterLocations {

	/**
	 * @param chapterUrl the chapter's own address
	 * @param isLocalSource whether the chapter belongs to the local storage (a downloaded chapter takes the place of
	 * the online one in the list of an online title, with the same id)
	 * @param pageUrls the addresses of the pages of a local chapter; only asked for when the chapter's own address is
	 * not already a document
	 * @throws NotTextChapterException when a local chapter holds no text at all
	 */
	suspend fun decide(
		chapterUrl: String,
		isLocalSource: Boolean,
		pageUrls: suspend () -> List<String>,
	): ChapterLocation {
		if (!isLocalSource) {
			// Whatever its address looks like, a site's chapter is not a file of ours
			return ChapterLocation.Remote
		}
		// A chapter of a book is a zip entry address already, whatever its document is called (EPUB spines may use .xml);
		// a downloaded chapter is its file (`file:`), whose pages say where its text is
		if (isZipEntryAddress(chapterUrl)) {
			BookPaths.parseChapterUrl(chapterUrl)?.let { return ChapterLocation.Entry(it) }
		}
		val text = pageUrls().firstOrNull { isTextPageUrl(it) }
			?: throw NotTextChapterException("Chapter $chapterUrl holds no text")
		val source = BookPaths.parseChapterUrl(text)
			?: throw NotTextChapterException("Chapter $chapterUrl has a bad text address: ${text.take(80)}")
		return ChapterLocation.Entry(source)
	}
}
