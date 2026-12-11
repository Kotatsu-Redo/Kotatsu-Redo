package org.koitharu.kotatsu.local.data.output

import android.net.Uri
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.internal.closeQuietly
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.takeIfReadable
import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import org.koitharu.kotatsu.core.zip.ZipOutput
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import java.io.File

class LocalMangaDirOutput(
	rootFile: File,
	manga: Manga,
) : LocalMangaOutput(rootFile) {

	private val chaptersOutput = HashMap<MangaChapter, ZipOutput>()
	private val pendingChapters = HashMap<MangaChapter, Pair<IndexedValue<MangaChapter>, String>>()
	private val chapterPageCounts = HashMap<MangaChapter, Int>()
	private val index = MangaIndex(File(rootFile, ENTRY_NAME_INDEX).takeIfReadable()?.readText())
	private val mutex = Mutex()

	init {
		if (!manga.isLocal) {
			index.setMangaInfo(manga)
		}
	}

	override suspend fun mergeWithExisting() = Unit

	override suspend fun addCover(file: File, type: MimeType?) = mutex.withLock {
		val name = buildString {
			append("cover")
			MimeTypes.getExtension(type)?.let { ext ->
				append('.')
				append(ext)
			}
		}
		runInterruptible(Dispatchers.IO) {
			val target = File(rootFile, name)
			val tmp = File(rootFile, "$name$SUFFIX_TMP")
			try {
				file.copyTo(tmp, overwrite = true)
				DownloadIntegrity.replaceFileAtomically(tmp, target)
			} catch (e: Throwable) {
				tmp.delete()
				throw e
			}
		}
		index.setCoverEntry(name)
		flushIndex()
	}

	override suspend fun addPage(chapter: IndexedValue<MangaChapter>, file: File, pageNumber: Int, type: MimeType?) =
		mutex.withLock {
			val fileName = pendingChapters[chapter.value]?.second ?: chapterFileName(chapter)
			val output = chaptersOutput.getOrPut(chapter.value) {
				ZipOutput(File(rootFile, fileName + SUFFIX_TMP))
			}
			val name = buildString {
				append(FILENAME_PATTERN.format(chapter.value.branch.hashCode(), chapter.index + 1, pageNumber))
				MimeTypes.getExtension(type)?.let { ext ->
					append('.')
					append(ext)
				}
			}
			runInterruptible(Dispatchers.IO) {
				output.put(name, file)
			}
			pendingChapters[chapter.value] = chapter to fileName
			chapterPageCounts[chapter.value] = (chapterPageCounts[chapter.value] ?: 0) + 1
		}

	override suspend fun flushChapter(chapter: MangaChapter): Boolean = mutex.withLock {
		val output = chaptersOutput.remove(chapter) ?: return@withLock false
		val pending = pendingChapters.remove(chapter)
		val pageCount = chapterPageCounts.remove(chapter) ?: 0
		output.flushAndFinish(minEntries = pageCount.coerceAtLeast(1))
		if (pending != null) {
			index.addChapter(pending.first, pending.second)
		}
		flushIndex()
		true
	}

	override suspend fun discardChapter(chapter: MangaChapter) = mutex.withLock {
		pendingChapters.remove(chapter)
		chapterPageCounts.remove(chapter)
		val output = chaptersOutput.remove(chapter) ?: return@withLock
		output.closeQuietly()
		output.file.deleteAwait()
	}

	override suspend fun finish() = mutex.withLock {
		for ((chapter, output) in chaptersOutput) {
			val pending = pendingChapters[chapter]
			val pageCount = chapterPageCounts[chapter] ?: 0
			output.flushAndFinish(minEntries = pageCount.coerceAtLeast(1))
			if (pending != null) {
				index.addChapter(pending.first, pending.second)
			}
		}
		chaptersOutput.clear()
		pendingChapters.clear()
		chapterPageCounts.clear()
		flushIndex()
	}

	override suspend fun cleanup() = mutex.withLock {
		for (output in chaptersOutput.values) {
			output.closeQuietly()
			output.file.deleteAwait()
		}
		chaptersOutput.clear()
		pendingChapters.clear()
		chapterPageCounts.clear()
	}

	override fun close() {
		for (output in chaptersOutput.values) {
			output.closeQuietly()
		}
	}

	suspend fun deleteChapters(ids: Set<Long>) = mutex.withLock {
		val chapters = checkNotNull(
			(index.getMangaInfo() ?: LocalMangaParser(rootFile).getManga(withDetails = true).manga).chapters,
		) {
			"No chapters found"
		}.withIndex()
		val victimsIds = ids.toMutableSet()
		for (chapter in chapters) {
			if (!victimsIds.remove(chapter.value.id)) {
				continue
			}
			val chapterFile = index.getChapterFileName(chapter.value.id)?.let {
				File(rootFile, it)
			} ?: chapter.value.url.toUri().chapterFile()
			// Never the manga itself: a chapter address that resolved to the whole folder took every chapter with it
			check(chapterFile.canonicalPath != rootFile.canonicalPath && chapterFile.canonicalPath.startsWith(rootFile.canonicalPath + File.separator)) {
				"Chapter ${chapter.value.id} does not resolve to a file inside ${rootFile.name}"
			}
			chapterFile.deleteAwait()
			index.removeChapter(chapter.value.id)
		}
		check(victimsIds.isEmpty()) {
			"${victimsIds.size} of ${ids.size} chapters was not removed: not found"
		}
	}

	/**
	 * The file of a chapter found without an index: the manga's folder with the chapter's own path in the fragment
	 * (`file:///.../Manga#Chapter 1.cbz`), so the path alone is the whole manga.
	 */
	private fun Uri.chapterFile(): File {
		val base = toFile()
		val entry = fragment
		return if (entry.isNullOrEmpty()) base else File(base, entry)
	}

	fun setIndex(newIndex: MangaIndex) {
		index.setFrom(newIndex)
	}

	private suspend fun ZipOutput.flushAndFinish(minEntries: Int) = runInterruptible(Dispatchers.IO) {
		val e: Throwable? = try {
			finish()
			null
		} catch (e: Throwable) {
			e
		} finally {
			close()
		}
		if (e == null) {
			try {
				DownloadIntegrity.verifyZipArchive(file, minEntries = minEntries)
				val resFile = File(file.absolutePath.removeSuffix(SUFFIX_TMP))
				DownloadIntegrity.replaceFileAtomically(file, resFile)
			} catch (verifyError: Throwable) {
				file.delete()
				throw verifyError
			}
		} else {
			file.delete()
			throw e
		}
	}

	private fun chapterFileName(chapter: IndexedValue<MangaChapter>): String {
		index.getChapterFileName(chapter.value.id)?.let {
			return it
		}
		val baseName = buildString {
			append(chapter.index)
			chapter.value.title?.nullIfEmpty()?.let {
				append('_')
				append(it.toFileNameSafe())
			}
			if (length > 32) {
				deleteRange(31, lastIndex)
			}
		}
		var i = 0
		while (true) {
			val name = (if (i == 0) baseName else baseName + "_$i") + ".cbz"
			if (!File(rootFile, name).exists()) {
				return name
			}
			i++
		}
	}

	private suspend fun flushIndex() = runInterruptible(Dispatchers.IO) {
		DownloadIntegrity.writeTextAtomically(File(rootFile, ENTRY_NAME_INDEX), index.toString())
	}

	companion object {

		private const val FILENAME_PATTERN = "%08d_%04d%04d"
	}
}
