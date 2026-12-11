package org.koitharu.kotatsu.opds.data

/**
 * What a catalogue serves a book as. Kept apart from the feed syntax so an OPDS 2.0 (JSON) reader could fill the same
 * model later.
 */
enum class OpdsFormat(val extension: String, val isSupported: Boolean) {
	EPUB("epub", true),
	CBZ("cbz", true),
	PDF("pdf", false),
	OTHER("bin", false),
}

class OpdsAcquisition(
	val url: String,
	/** Lower-case MIME type without parameters, empty if the link had none. */
	val mimeType: String,
	val length: Long?,
) {

	val format: OpdsFormat
		get() = formatOf(mimeType, url)
}

class OpdsEntry(
	val id: String,
	val title: String,
	val authors: List<String>,
	val summary: String?,
	val coverUrl: String?,
	val thumbnailUrl: String?,
	/** Link to another feed, if the entry is a folder rather than a book. */
	val navigationUrl: String?,
	val acquisitions: List<OpdsAcquisition>,
) {

	val isBook: Boolean
		get() = acquisitions.isNotEmpty()

	/** Acquisitions in the order they should be offered: EPUB, then CBZ, then the ones the app cannot open. */
	val sortedAcquisitions: List<OpdsAcquisition>
		get() = acquisitions.sortedBy { it.format.ordinal }
}

class OpdsFeed(
	val title: String,
	val entries: List<OpdsEntry>,
	val nextUrl: String?,
	/** Either an OpenSearch description document, or (when [isSearchTemplate]) a URL template with `{searchTerms}`. */
	val searchUrl: String?,
	val isSearchTemplate: Boolean,
)

sealed interface OpdsParseResult {

	class Success(val feed: OpdsFeed) : OpdsParseResult

	class Failure(val reason: Reason, val detail: String? = null) : OpdsParseResult

	enum class Reason {
		NOT_A_FEED,
		MALFORMED,
	}
}

internal fun formatOf(mimeType: String, url: String = ""): OpdsFormat = when (mimeType) {
	"application/epub+zip" -> OpdsFormat.EPUB
	"application/pdf" -> OpdsFormat.PDF
	"application/x-cbz",
	"application/vnd.comicbook+zip",
	"application/x-cbr-zip",
	"application/zip",
	"application/x-zip-compressed" -> OpdsFormat.CBZ

	else -> when (url.substringBefore('?').substringAfterLast('.', "").lowercase()) {
		"epub" -> OpdsFormat.EPUB
		"cbz" -> OpdsFormat.CBZ
		"pdf" -> OpdsFormat.PDF
		else -> OpdsFormat.OTHER
	}
}
