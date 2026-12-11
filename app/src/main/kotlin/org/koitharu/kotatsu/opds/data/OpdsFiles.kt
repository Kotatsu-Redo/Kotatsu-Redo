package org.koitharu.kotatsu.opds.data

import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import java.io.File
import java.util.zip.ZipFile

const val OPDS_MAX_DOWNLOAD_BYTES = 300L * 1024 * 1024

private const val MAX_BASE_NAME_LENGTH = 100
private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "jxl", "bmp")

/** The format to download when the user just taps a book: EPUB first, then CBZ, never one the app cannot open. */
fun chooseAcquisition(acquisitions: List<OpdsAcquisition>): OpdsAcquisition? {
	return acquisitions.filter { it.format.isSupported }.minByOrNull { it.format.ordinal }
}

/** "Title_Author" without anything a file system could object to, and without the extension. */
fun bookFileBaseName(title: String, authors: List<String>): String {
	val parts = listOf(title, authors.firstOrNull().orEmpty())
		.map { it.toFileNameSafe().trim('_') }
		.filter { it.isNotEmpty() }
	val name = parts.joinToString("_").take(MAX_BASE_NAME_LENGTH).trim('_')
	return name.ifEmpty { "book" }
}

/** A file in [dir] that does not exist yet: `name.ext`, then `name_2.ext`, `name_3.ext`... */
fun uniqueFile(dir: File, baseName: String, extension: String): File {
	var file = File(dir, "$baseName.$extension")
	var n = 2
	while (file.exists()) {
		file = File(dir, "${baseName}_$n.$extension")
		n++
	}
	return file
}

/**
 * Checks what was downloaded really is the format it was offered as. [file] may have any name.
 * An EPUB is a zip with a `mimetype` entry or a `META-INF/container.xml`; a CBZ is a zip with at least one image.
 */
fun isValidDownload(file: File, format: OpdsFormat): Boolean = try {
	ZipFile(file).use { zip ->
		when (format) {
			OpdsFormat.EPUB -> {
				val mime = zip.getEntry("mimetype")
				val byMime = mime != null && mime.size in 1..256 &&
					zip.getInputStream(mime).use { it.readBytes() }.toString(Charsets.US_ASCII).trim() ==
					"application/epub+zip"
				byMime || zip.getEntry("META-INF/container.xml") != null
			}

			OpdsFormat.CBZ -> zip.entries().asSequence().any { entry ->
				!entry.isDirectory && entry.name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
			}

			else -> false
		}
	}
} catch (e: Exception) {
	false
}
