package org.koitharu.kotatsu.local.data.input.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Draws pages of PDF files. A [PdfRenderer] is not safe to use from several threads and has one page open at a time, so
 * each file has one renderer and one lock, and the reader, the thumbnails and the cover all go through them. Renderers
 * are kept for a short while since opening one parses the whole file, which would otherwise be paid for every page.
 *
 * Everything here runs on the IO dispatcher, whatever the caller is on.
 */
@Singleton
class PdfPageRenderer @Inject constructor() {

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val listLock = Mutex()
	private val open = LinkedHashMap<String, Entry>() // least recently used first

	/** The page drawn on white, with its width in the limits of [PdfRenderSize]. */
	suspend fun render(file: File, pageIndex: Int, targetWidth: Int? = null): Bitmap = withContext(Dispatchers.IO) {
		val entry = acquire(file)
		try {
			entry.lock.withLock {
				val renderer = entry.open()
				renderer.openPage(pageIndex).use { page ->
					val (width, height) = PdfRenderSize.compute(page.width, page.height, targetWidth)
					val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
					// A page is transparent where nothing is drawn, which would show as black behind it
					Canvas(bitmap).drawColor(Color.WHITE)
					page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
					bitmap
				}
			}
		} finally {
			// Even when cancelled: otherwise the renderer and its file stay open for the life of the process
			withContext(NonCancellable) { release(entry) }
		}
	}

	private suspend fun acquire(file: File): Entry = listLock.withLock {
		val key = file.absolutePath
		val modified = file.lastModified()
		var entry = open.remove(key)
		if (entry != null && entry.modified != modified) {
			// The file was replaced. A page still being drawn from the old one is left to finish
			if (entry.users == 0) closeEntry(entry) else entry.retired = true
			entry = null
		}
		if (entry == null) {
			entry = Entry(file, modified)
		}
		entry.idleJob?.cancel()
		entry.users++
		open[key] = entry // last in the order of use
		evictSurplus()
		entry
	}

	private suspend fun release(entry: Entry) {
		listLock.withLock {
			entry.users--
			if (entry.users == 0 && entry.retired) {
				closeEntry(entry)
			} else if (entry.users == 0) {
				entry.idleJob = scope.launch {
					delay(IDLE_MS)
					closeIfIdle(entry)
				}
			}
		}
	}

	private suspend fun closeIfIdle(entry: Entry) = listLock.withLock {
		if (entry.users == 0) {
			if (open[entry.file.absolutePath] === entry) {
				open.remove(entry.file.absolutePath)
			}
			closeEntry(entry)
		}
	}

	/** Keeps only the latest few files open. A file in use is never closed from under its reader. */
	private fun evictSurplus() {
		if (open.size <= MAX_OPEN) return
		val iterator = open.values.iterator()
		while (open.size > MAX_OPEN && iterator.hasNext()) {
			val candidate = iterator.next()
			if (candidate.users == 0) {
				iterator.remove()
				closeEntry(candidate)
			}
		}
	}

	private fun closeEntry(entry: Entry) {
		entry.idleJob?.cancel()
		runCatching { entry.close() }.onFailure { it.printStackTraceDebug() }
	}

	private class Entry(val file: File, val modified: Long) {

		val lock = Mutex()
		var users = 0
		var retired = false
		var idleJob: Job? = null
		private var descriptor: ParcelFileDescriptor? = null
		private var renderer: PdfRenderer? = null

		/** Opens the file on first use. Called with [lock] held, so that two callers do not open it twice. */
		fun open(): PdfRenderer {
			renderer?.let { return it }
			val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
			try {
				return PdfRenderer(fd).also {
					renderer = it
					descriptor = fd
				}
			} catch (e: Throwable) {
				fd.close()
				throw e
			}
		}

		fun close() {
			renderer?.close()
			descriptor?.close()
			renderer = null
			descriptor = null
		}
	}

	companion object {

		private const val IDLE_MS = 20_000L
		private const val MAX_OPEN = 3

		/**
		 * How many pages a PDF has, 0 for one that cannot be opened (damaged, or locked with a password), which then
		 * still lists, without a chapter. Opens the file on its own, since listing a library must not wait for, or
		 * disturb, the renderers a reader is using.
		 */
		fun countPages(file: File): Int = try {
			ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
				PdfRenderer(fd).use { it.pageCount }
			}
		} catch (e: Throwable) {
			// A SecurityException for a locked file, an IOException for a broken one; neither may reach the list
			if (e is OutOfMemoryError) throw e
			e.printStackTraceDebug()
			0
		}
	}
}
