package org.koitharu.kotatsu.local.data.importer.txt

import java.io.OutputStream
import java.util.Date
import java.util.UUID

/** Writes chapters of text as a standard EPUB 3, so that everything that reads books reads it. */
object EpubTextBook {

	fun chapterPath(index: Int): String = EpubWriter.documentPath(index)

	/** @param cover a PNG for the cover of the book, or null for a book without one */
	fun write(
		output: OutputStream,
		title: String,
		chapters: List<TextChapter>,
		identifier: String = "urn:uuid:" + UUID.randomUUID(),
		modified: Date = Date(),
		cover: ByteArray? = null,
	) {
		EpubWriter.write(
			output,
			EpubMetadata(title = title, identifier = identifier, modified = modified),
			chapters.map { EpubDocument(it.title, chapterXhtml(it)) },
			cover = cover?.let { EpubResource("images/cover.png", "image/png", it) },
		)
	}

	fun chapterXhtml(chapter: TextChapter): String {
		val body = StringBuilder()
		if (chapter.showHeading) {
			body.append("<h2>").append(escape(chapter.title)).append("</h2>\n")
		}
		for (paragraph in chapter.paragraphs) {
			body.append("<p>").append(escape(paragraph)).append("</p>\n")
		}
		return EpubWriter.xhtml(chapter.title, body.toString())
	}

	fun escape(text: String): String = EpubWriter.escape(text)
}
