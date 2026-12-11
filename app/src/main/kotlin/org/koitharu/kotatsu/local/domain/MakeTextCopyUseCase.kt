package org.koitharu.kotatsu.local.domain

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.importer.txt.PdfTextBook
import org.koitharu.kotatsu.local.data.importer.txt.PdfTextExtractor
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.input.pdf.PdfChapters
import org.koitharu.kotatsu.local.data.input.pdf.PdfOutlineCache
import org.koitharu.kotatsu.local.data.input.pdf.PdfPageRenderer
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.inject.Inject

/**
 * Writes the text of a PDF as a book next to it, so that it can be read in the text reader, reflowed to the screen. The
 * system can give the text of a PDF only from Android 15 on.
 */
class MakeTextCopyUseCase @Inject constructor(
	@ApplicationContext private val context: Context,
	private val pageRenderer: PdfPageRenderer,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
) {

	/**
	 * @return the book written
	 * @throws org.koitharu.kotatsu.local.data.importer.txt.NoTextLayerException when the PDF is made of pictures only; no
	 * file is written then
	 */
	@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
	suspend operator fun invoke(pdf: File, onProgress: (Int, Int) -> Unit): File {
		val pages = withContext(Dispatchers.IO) { PdfTextExtractor.extract(pdf, onProgress) }
		val cover = drawCover(pdf)
		// The chapters of the PDF's own outline when it has one; without it the pages are grouped in tens
		val ranges = withContext(Dispatchers.IO) {
			PdfOutlineCache.get(pdf)?.let {
				PdfChapters.of(it.entries, pages.size, it.title ?: PdfTextBook.title(pdf.name))
			}
		}
		val outputDir = pdf.absoluteFile.parentFile ?: throw IOException("No folder for ${pdf.name}")
		val book = withContext(Dispatchers.IO) {
			PdfTextBook.write(
				pdfFileName = pdf.name,
				pages = pages,
				outputDir = outputDir,
				pagesLabel = { from, to -> context.getString(R.string.text_copy_pages, from, to) },
				pageLabel = { page -> context.getString(R.string.text_copy_page, page) },
				cover = cover,
				suffix = context.getString(R.string.text_copy_suffix),
				ranges = ranges,
			)
		}
		runCatching {
			localStorageChanges.emit(LocalMangaParser(book).getManga(withDetails = false))
		}.onFailure { it.printStackTraceDebug() }
		return book
	}

	/** The first page of the PDF is the cover of its copy, as it is of the PDF in the library; no cover if it fails. */
	private suspend fun drawCover(pdf: File): ByteArray? = try {
		val bitmap = pageRenderer.render(pdf, 0, COVER_WIDTH)
		try {
			ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
		} finally {
			bitmap.recycle()
		}
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		e.printStackTraceDebug()
		null
	}

	private companion object {

		const val COVER_WIDTH = 600
	}
}
