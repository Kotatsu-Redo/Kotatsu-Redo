package org.koitharu.kotatsu.local.data.importer.txt

import java.io.File
import java.io.IOException
import java.nio.charset.Charset

/** Makes a book of a plain text file, so that the text reader and the library need to know nothing about it. */
object TxtToEpub {

	/**
	 * Writes `<name>.epub` into [outputDir], or `<name>_1.epub` and so on if that is taken: an import never replaces
	 * what the user already has. The book is written under a temporary name and moved into place at the end, so that a
	 * failure leaves nothing that looks like a book.
	 */
	fun convert(
		bytes: ByteArray,
		fileName: String,
		outputDir: File,
		detect: (ByteArray) -> Charset? = { null },
		partLabel: (Int) -> String = { "Part $it" },
		/** Draws the cover of the book from its title, as PNG bytes; a failure to draw one leaves the book without. */
		drawCover: ((String) -> ByteArray?)? = null,
	): File {
		val title = bookTitle(fileName)
		val text = TextDecoding.decode(bytes, detect)
		val chapters = TextChapters.split(text, defaultTitle = title, partLabel = partLabel)
		if (chapters.all { it.paragraphs.isEmpty() && !it.showHeading }) {
			throw IOException("The text file is empty")
		}
		val temp = File.createTempFile("import", ".tmp", outputDir)
		try {
			val cover = drawCover?.let { draw -> runCatching { draw(title) }.getOrNull() }
			temp.outputStream().buffered().use { EpubTextBook.write(it, title, chapters, cover = cover) }
			val dest = reserveName(outputDir, title)
			// Not every platform lets a rename replace the file the name was reserved with
			dest.delete()
			if (!temp.renameTo(dest)) {
				throw IOException("Cannot move the book to $dest")
			}
			return dest
		} finally {
			temp.delete()
		}
	}

	/** The file name without its extension, which is also what the book is called. */
	fun bookTitle(fileName: String): String {
		val base = fileName.substringAfterLast('/').substringBeforeLast('.', fileName)
		return base.trim().ifEmpty { "Text" }
	}

	/** Creates the file, which is what makes the name taken: two imports at once cannot end up on the same one. */
	internal fun reserveName(dir: File, base: String): File {
		var n = 0
		while (true) {
			val candidate = File(dir, if (n == 0) "$base.epub" else "${base}_$n.epub")
			if (candidate.createNewFile()) {
				return candidate
			}
			n++
		}
	}
}
