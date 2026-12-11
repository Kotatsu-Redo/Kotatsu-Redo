package org.koitharu.kotatsu.local.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.model.getLocalizedTitle
import org.koitharu.kotatsu.core.model.isTextPage
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.importer.txt.EpubDocument
import org.koitharu.kotatsu.local.data.importer.txt.EpubExport
import org.koitharu.kotatsu.local.data.importer.txt.EpubMetadata
import org.koitharu.kotatsu.local.data.importer.txt.EpubWriter
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.reader.text.BookPaths
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile
import javax.inject.Inject

/** There is nothing in the title that can be exported: none of its chapters is text. */
class NothingToExportException : IOException("No text chapters")

/**
 * Takes a downloaded novel or book out of the app as one EPUB, written to a place the user chose. A long book does not
 * fit in memory with its pictures, so the chapters and the pictures wait on disk, in a folder of the cache, until they
 * are written, and only one chapter is held at a time.
 */
class ExportEpubUseCase @Inject constructor(
	@ApplicationContext private val context: Context,
	private val localMangaRepository: LocalMangaRepository,
) {

	/** @param onProgress called with the number of chapters done and of all chapters */
	suspend operator fun invoke(manga: Manga, destination: Uri, onProgress: (Int, Int) -> Unit) {
		val work = File(context.cacheDir, "epub-export-" + UUID.randomUUID())
		// The destination is only touched at the very end, so a book that fails or is cancelled before that costs the
		// user nothing; only a copy that fails part way leaves a half file there
		val touched = BooleanArray(1)
		var written = false
		try {
			withContext(Dispatchers.IO) {
				check(work.mkdirs()) { "Cannot create $work" }
				export(manga, destination, work, touched, onProgress)
				written = true
			}
		} finally {
			withContext(NonCancellable + Dispatchers.IO) {
				work.deleteRecursively()
				if (!written && touched[0]) {
					// Not a half book left at the place the user chose
					runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }
						.onFailure { it.printStackTraceDebug() }
				}
			}
		}
	}

	private suspend fun export(
		manga: Manga,
		destination: Uri,
		work: File,
		touched: BooleanArray,
		onProgress: (Int, Int) -> Unit,
	) {
		val details = localMangaRepository.getDetails(manga)
		val chapters = details.chapters.orEmpty()
		var imageCount = 0
		val images = EpubExport.ImageStore { bytes ->
			val file = File(work, "img" + imageCount++)
			file.writeBytes(bytes)
			val read: () -> ByteArray = { file.readBytes() }
			read
		}
		val documents = ArrayList<EpubDocument>()
		val archives = HashMap<String, ZipFile>()
		try {
			for ((i, chapter) in chapters.withIndex()) {
				currentCoroutineContext().ensureActive()
				val title = chapter.getLocalizedTitle(context.resources, i)
				val pages = localMangaRepository.getPages(chapter).filter { it.isTextPage() }
				if (pages.isNotEmpty()) {
					val html = pages.joinToString("\n") { page ->
						readText(archives, page.url) ?: throw IOException("Cannot read $title")
					}
					documents.add(
						EpubExport.convertChapter(title, html, images) { text ->
							val file = File(work, "doc" + documents.size)
							file.writeText(text, Charsets.UTF_8)
							val read: () -> String = { file.readText(Charsets.UTF_8) }
							read
						},
					)
				}
				onProgress(i + 1, chapters.size)
			}
			if (documents.isEmpty()) {
				throw NothingToExportException()
			}
			val cover = details.coverUrl?.let { url ->
				runCatching {
					val bytes = readBytes(archives, url)
					bytes?.let { b -> EpubWriter.sniffImageType(b)?.let { EpubExport.Cover(b, it) } }
				}.onFailure { it.printStackTraceDebug() }.getOrNull()
			}
			// The whole book is built beside the work files first: the destination may hold an earlier good export
			val book = File(work, "book.epub")
			book.outputStream().buffered().use {
				EpubWriter.write(
					it,
					EpubMetadata(
						title = details.title,
						authors = details.authors.toList(),
						description = details.description,
					),
					documents,
					images.resources,
					cover?.let { c -> EpubExport.coverResource(c) },
				)
			}
			currentCoroutineContext().ensureActive()
			val output = context.contentResolver.openOutputStream(destination, "wt")
				?: throw IOException("Cannot write to $destination")
			touched[0] = true
			output.buffered().use { out ->
				book.inputStream().use { input ->
					val buffer = ByteArray(COPY_BUFFER)
					while (true) {
						val n = input.read(buffer)
						if (n < 0) break
						out.write(buffer, 0, n)
						currentCoroutineContext().ensureActive()
					}
				}
			}
		} finally {
			archives.values.forEach { runCatching { it.close() } }
		}
	}

	private fun readBytes(archives: MutableMap<String, ZipFile>, url: String): ByteArray? {
		val source = BookPaths.parseChapterUrl(url) ?: return null
		val zip = archives.getOrPut(source.filePath) { ZipFile(File(source.filePath)) }
		val entry = zip.getEntry(source.entryPath) ?: return null
		if (entry.size > MAX_ENTRY_BYTES) {
			return null
		}
		return zip.getInputStream(entry).use { it.readBytes() }
	}

	private fun readText(archives: MutableMap<String, ZipFile>, url: String): String? =
		readBytes(archives, url)?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF")

	private companion object {

		/** A chapter of a novel is text and a few pictures; a bigger entry is not one. */
		const val MAX_ENTRY_BYTES = 128L * 1024 * 1024

		const val COPY_BUFFER = 64 * 1024
	}
}
