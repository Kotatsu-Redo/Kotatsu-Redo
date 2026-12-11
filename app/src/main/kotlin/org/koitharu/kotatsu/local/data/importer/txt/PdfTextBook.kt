package org.koitharu.kotatsu.local.data.importer.txt

import org.koitharu.kotatsu.local.data.input.pdf.PdfChapterRange
import java.io.File
import java.io.IOException

/** The PDF has no text to take out of it: it is made of pictures, such as a scan. */
class NoTextLayerException : IOException("The PDF has no text layer")

/** Makes a book of the text of a PDF, written next to it, which then lists in the library as a book of its own. */
object PdfTextBook {

	/** How many pages go into one chapter: a PDF has no chapters of its own that can be relied on. */
	const val PAGES_PER_CHAPTER = 10

	/** What the PDF is called: the name of the file without its extension. */
	fun title(pdfFileName: String): String = TxtToEpub.bookTitle(pdfFileName)

	/** What the copy is called: the title of the PDF and a mark that tells the two apart in the library. */
	fun copyTitle(pdfFileName: String, suffix: String): String = "${title(pdfFileName)} ($suffix)"

	fun hasText(pages: List<List<PdfReflow.Line>>): Boolean = pages.any { page -> page.any { it.text.isNotBlank() } }

	/**
	 * @param paragraphs the paragraphs of each page, as [PdfReflow.paragraphs] gives them
	 * @param pagesLabel the title of a chapter of several pages, from the first to the last number (counted from 1)
	 * @param pageLabel the title of a chapter that is a single page
	 * @param ranges the chapters the PDF's own outline makes, as pages counted from 0; null to group the pages in tens
	 */
	fun chapters(
		paragraphs: List<List<String>>,
		pagesLabel: (Int, Int) -> String,
		pageLabel: (Int) -> String,
		ranges: List<PdfChapterRange>? = null,
	): List<TextChapter> {
		val result = ArrayList<TextChapter>()
		if (ranges != null) {
			for (range in ranges) {
				val from = range.first.coerceAtLeast(0)
				val to = (range.last + 1).coerceAtMost(paragraphs.size) // exclusive
				if (from >= to) continue
				val text = paragraphs.subList(from, to).flatten()
				if (text.isEmpty()) continue
				val title = range.title?.takeIf { it.isNotBlank() }
					?: if (to - from == 1) pageLabel(from + 1) else pagesLabel(from + 1, to)
				result.add(TextChapter(title, text, showHeading = false))
			}
			return result
		}
		var from = 0
		while (from < paragraphs.size) {
			val to = minOf(from + PAGES_PER_CHAPTER, paragraphs.size) // exclusive
			val text = paragraphs.subList(from, to).flatten()
			if (text.isNotEmpty()) {
				val title = if (to - from == 1) pageLabel(from + 1) else pagesLabel(from + 1, to)
				result.add(TextChapter(title, text, showHeading = false))
			}
			from = to
		}
		return result
	}

	/**
	 * Writes `<name> (<suffix>).epub` into [outputDir], or `<name> (text)_1.epub` and so on: an existing file is never
	 * replaced. Nothing is left behind when it fails, and a PDF without text writes nothing at all.
	 *
	 * @throws NoTextLayerException when the PDF has no text
	 */
	fun write(
		pdfFileName: String,
		pages: List<List<PdfReflow.Line>>,
		outputDir: File,
		pagesLabel: (Int, Int) -> String,
		pageLabel: (Int) -> String,
		cover: ByteArray? = null,
		suffix: String = "text",
		ranges: List<PdfChapterRange>? = null,
	): File {
		if (!hasText(pages)) {
			throw NoTextLayerException()
		}
		val title = copyTitle(pdfFileName, suffix)
		val chapters = chapters(PdfReflow.paragraphs(pages), pagesLabel, pageLabel, ranges)
		if (chapters.isEmpty()) {
			throw NoTextLayerException()
		}
		val temp = File.createTempFile("textcopy", ".tmp", outputDir)
		try {
			temp.outputStream().buffered().use { EpubTextBook.write(it, title, chapters, cover = cover) }
			val dest = TxtToEpub.reserveName(outputDir, title)
			dest.delete()
			if (!temp.renameTo(dest)) {
				throw IOException("Cannot move the book to $dest")
			}
			return dest
		} finally {
			temp.delete()
		}
	}
}
