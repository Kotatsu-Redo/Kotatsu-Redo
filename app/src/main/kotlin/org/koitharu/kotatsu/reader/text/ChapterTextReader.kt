package org.koitharu.kotatsu.reader.text

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile

/**
 * Reads the raw text of chapters that is already on the device: the documents of an EPUB, the chapters that were
 * downloaded, and the chapters of an online title that the reader has fetched before. It never fetches anything. The
 * file of the last chapter is kept open, as chapters of one book come one after the other; close it when done. Not for
 * use from two coroutines at once.
 *
 * @param resolve where a chapter's text comes from; as the reader shows it
 * @param cachedRemote the raw HTML of an online chapter that is in the disk cache, or null when it is not
 */
class ChapterTextReader(
	private val resolve: suspend (MangaChapter) -> ChapterLocation,
	private val cachedRemote: suspend (MangaChapter) -> String?,
) : Closeable {

	private var openPath: String? = null
	private var open: ZipFile? = null

	/** The chapter's HTML, or null when it is not on the device or cannot be read. */
	suspend fun read(chapter: MangaChapter): String? = withContext(Dispatchers.IO) {
		try {
			when (val location = resolve(chapter)) {
				ChapterLocation.Remote -> cachedRemote(chapter)
				is ChapterLocation.Entry -> {
					val path = location.source.filePath
					if (open == null || openPath != path) {
						close()
						open = ZipFile(File(path))
						openPath = path
					}
					val zip = requireNotNull(open)
					val entry = requireNotNull(zip.getEntry(location.source.entryPath)) { "Missing entry" }
					zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8).removePrefix("﻿")
				}
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
			null
		}
	}

	override fun close() {
		runCatching { open?.close() }
		open = null
		openPath = null
	}
}
