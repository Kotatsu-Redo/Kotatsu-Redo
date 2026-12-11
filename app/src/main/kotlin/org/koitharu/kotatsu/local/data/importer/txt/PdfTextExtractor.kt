package org.koitharu.kotatsu.local.data.importer.txt

import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.content.PdfPageTextContent
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Reads the text layer of a PDF with the system's renderer, which only offers it from Android 15. Opens the file on its
 * own, so that it neither waits for nor disturbs the renderer a reader may be using for the same file.
 */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
object PdfTextExtractor {

	/**
	 * @param onProgress called with the number of pages done and of all pages
	 * @return the lines of each page, in the order the PDF gives them; a page without text is an empty list
	 */
	suspend fun extract(file: File, onProgress: (Int, Int) -> Unit): List<List<PdfReflow.Line>> {
		ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
			PdfRenderer(fd).use { renderer ->
				val total = renderer.pageCount
				val pages = ArrayList<List<PdfReflow.Line>>(total)
				for (index in 0 until total) {
					currentCoroutineContext().ensureActive()
					renderer.openPage(index).use { page ->
						pages.add(toLines(page.textContents))
					}
					onProgress(index + 1, total)
				}
				return pages
			}
		}
	}

	/**
	 * A piece of text may hold several lines. Where the PDF says where each one is, that is kept, for it is what tells a
	 * gap between paragraphs from the space between two lines; where it says only where the whole piece is, the lines of
	 * a one-line piece take it, and any other has to do without.
	 */
	private fun toLines(contents: List<PdfPageTextContent>): List<PdfReflow.Line> {
		val lines = ArrayList<PdfReflow.Line>()
		for (content in contents) {
			val parts = content.text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
			val bounds = content.bounds
			parts.forEachIndexed { i, text ->
				val box = if (bounds.size == parts.size) bounds[i] else null
				val whole = bounds.takeIf { parts.size == 1 && it.isNotEmpty() }
				val top = box?.top ?: whole?.minOf { it.top }
				val bottom = box?.bottom ?: whole?.maxOf { it.bottom }
				lines.add(PdfReflow.Line(text, top, bottom))
			}
		}
		return lines
	}
}
