package org.koitharu.kotatsu.local.data

import java.io.File
import java.util.zip.ZipFile

private const val EPUB_MIME_TYPE = "application/epub+zip"

// An EPUB is a zip with a different name, so it opens the same way
private fun isZipExtension(ext: String?): Boolean {
	return ext.equals("cbz", ignoreCase = true) || ext.equals("zip", ignoreCase = true) || isEpubExtension(ext)
}

private fun isEpubExtension(ext: String?): Boolean = ext.equals("epub", ignoreCase = true)

fun hasZipExtension(string: String): Boolean {
	val ext = string.substringAfterLast('.', "")
	return isZipExtension(ext)
}

fun hasEpubExtension(string: String): Boolean {
	return isEpubExtension(string.substringAfterLast('.', ""))
}

fun hasPdfExtension(string: String): Boolean {
	return string.substringAfterLast('.', "").equals("pdf", ignoreCase = true)
}

fun hasTextExtension(string: String): Boolean {
	return string.substringAfterLast('.', "").equals("txt", ignoreCase = true)
}

/** A PDF document: one file that holds every page of the title, like a book does. */
val File.isPdfDocument: Boolean
	get() = isFile && hasPdfExtension(name)

val File.isZipArchive: Boolean
	get() = isFile && isZipExtension(extension)

/**
 * A book: named `.epub`, or a zip whose `mimetype` entry says it is one. Such a file is a book even if it also has an
 * `index.json`.
 */
val File.isEpubBook: Boolean
	get() = isFile && (isEpubExtension(extension) || (isZipArchive && hasEpubMimeType()))

private fun File.hasEpubMimeType(): Boolean = try {
	ZipFile(this).use { zip ->
		val entry = zip.getEntry("mimetype")
		entry != null && entry.size in 1..256 &&
			zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.US_ASCII).trim() == EPUB_MIME_TYPE
	}
} catch (e: Exception) {
	false
}
