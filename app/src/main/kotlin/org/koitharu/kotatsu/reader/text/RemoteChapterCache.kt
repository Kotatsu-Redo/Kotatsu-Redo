package org.koitharu.kotatsu.reader.text

import java.io.File
import java.io.FileOutputStream

/** A remote chapter as the site gave it, decoded, and the public address its relative links are measured from. */
data class RemoteChapterText(val html: String, val publicUrl: String)

/** A remote illustration belonging to a book/novel chapter, cached alongside its chapter text. */
class CachedRemoteImage(val mimeType: String, val bytes: ByteArray)

/**
 * Remote chapters and chapter images on disk, one file per entry.
 *
 * Chapters store raw HTML before preparation so policy/script updates apply retroactively. Both
 * chapters and images share a single LRU cap (typically a percentage of available device storage),
 * evicting the oldest-used entries first whenever the combined size exceeds the budget.
 */
class RemoteChapterCache(
	private val dir: File,
	private val maxBytesProvider: (currentBytes: Long) -> Long,
) {

	constructor(
		dir: File,
		maxBytes: Long = DEFAULT_MAX_BYTES,
	) : this(dir, { maxBytes })

	@Synchronized
	fun get(key: String): RemoteChapterText? = read(key, touch = true)

	/**
	 * Checks whether [key] is present on disk and refreshes its LRU timestamp without reading the
	 * file contents. Returns false if the entry was evicted or cleared.
	 */
	@Synchronized
	fun touchIfPresent(key: String): Boolean {
		val file = File(dir, key)
		if (!file.isFile) {
			return false
		}
		runCatching { file.setLastModified(System.currentTimeMillis()) }
		return true
	}

	/**
	 * Like [get] but the file's time of use stays as it was. For searching and measuring, which look at many chapters
	 * that nobody is reading: they must not make the chapter being read the oldest.
	 */
	@Synchronized
	fun peek(key: String): RemoteChapterText? = read(key, touch = false)

	/** Snapshot of all file names currently present on disk (single directory listing for fast search skipping). */
	@Synchronized
	fun existingKeys(): Set<String> = dir.list()?.toHashSet().orEmpty()

	@Synchronized
	fun getSanitized(key: String, expectedVersion: Int): SanitizedChapter? {
		val file = File(dir, key)
		return try {
			if (!file.isFile) {
				return null
			}
			val text = file.readText(Charsets.UTF_8)
			val nl1 = text.indexOf('\n')
			if (nl1 < 0) return null
			val header = text.substring(0, nl1)
			if (!header.startsWith(SANITIZED_PREFIX)) {
				return null
			}
			val restHeader = header.substring(SANITIZED_PREFIX.length)
			val space = restHeader.indexOf(' ')
			if (space < 0) return null
			val version = restHeader.substring(0, space).toIntOrNull() ?: return null
			if (version != expectedVersion) {
				return null
			}
			val publicUrl = restHeader.substring(space + 1)
			val nl2 = text.indexOf('\n', nl1 + 1)
			if (nl2 < 0) return null
			val lengthsLine = text.substring(nl1 + 1, nl2)
			val lengths = parseLengths(lengthsLine) ?: return null
			file.setLastModified(System.currentTimeMillis())
			SanitizedChapter(
				html = text.substring(nl2 + 1),
				blockLengths = lengths,
				publicUrl = publicUrl,
			)
		} catch (e: Exception) {
			runCatching { file.delete() }
			null
		}
	}

	@Synchronized
	fun putSanitized(key: String, version: Int, chapter: SanitizedChapter) {
		try {
			dir.mkdirs()
			val temp = File(dir, "$key.tmp")
			val address = chapter.publicUrl.replace('\n', ' ').replace('\r', ' ')
			val lengthsLine = chapter.blockLengths.joinToString(",")
			temp.writeText("$SANITIZED_PREFIX$version $address\n$lengthsLine\n${chapter.html}", Charsets.UTF_8)
			val target = File(dir, key)
			if (!moveIntoPlace(temp, target)) {
				temp.delete()
				return
			}
			trim()
		} catch (e: Exception) {
			// Nothing worth failing a chapter over
		}
	}

	private fun parseLengths(line: String): IntArray? {
		if (line.isEmpty()) return IntArray(0)
		var count = 1
		for (i in line.indices) {
			if (line[i] == ',') count++
		}
		val result = IntArray(count)
		var idx = 0
		var start = 0
		for (i in 0..line.length) {
			if (i == line.length || line[i] == ',') {
				val v = line.substring(start, i).toIntOrNull() ?: return null
				result[idx++] = v
				start = i + 1
			}
		}
		return result
	}

	private fun read(key: String, touch: Boolean): RemoteChapterText? {
		val file = File(dir, key)
		return try {
			if (!file.isFile) {
				return null
			}
			val text = file.readText(Charsets.UTF_8)
			val newline = text.indexOf('\n')
			val header = if (newline < 0) "" else text.substring(0, newline)
			if (header.startsWith(SANITIZED_PREFIX)) {
				val restHeader = header.substring(SANITIZED_PREFIX.length)
				val space = restHeader.indexOf(' ')
				val nl2 = if (newline >= 0) text.indexOf('\n', newline + 1) else -1
				if (space < 0 || nl2 < 0) {
					file.delete()
					return null
				}
				if (touch) {
					file.setLastModified(System.currentTimeMillis())
				}
				return RemoteChapterText(
					html = text.substring(nl2 + 1),
					publicUrl = restHeader.substring(space + 1),
				)
			}
			if (!header.startsWith(FORMAT_PREFIX)) {
				// A chapter stored prepared by an older version: its page would carry that version's policy and script
				file.delete()
				return null
			}
			// Opening counts as use: it is the one just opened that must outlive the others
			if (touch) {
				file.setLastModified(System.currentTimeMillis())
			}
			RemoteChapterText(html = text.substring(newline + 1), publicUrl = header.substring(FORMAT_PREFIX.length))
		} catch (e: Exception) {
			runCatching { file.delete() }
			null
		}
	}

	@Synchronized
	fun put(key: String, chapter: RemoteChapterText) {
		try {
			dir.mkdirs()
			val temp = File(dir, "$key.tmp")
			// An address never holds a line break, but the header must stay one line whatever the parser returned
			val address = chapter.publicUrl.replace('\n', ' ').replace('\r', ' ')
			temp.writeText("$FORMAT_PREFIX$address\n${chapter.html}", Charsets.UTF_8)
			val target = File(dir, key)
			if (!moveIntoPlace(temp, target)) {
				temp.delete()
				return
			}
			trim()
		} catch (e: Exception) {
			// Nothing worth failing a chapter over
		}
	}

	@Synchronized
	fun getImage(key: String): CachedRemoteImage? {
		val file = File(dir, IMAGE_FILE_PREFIX + key)
		return try {
			if (!file.isFile) {
				return null
			}
			val raw = file.readBytes()
			val newline = raw.indexOf('\n'.code.toByte())
			if (newline < 0) {
				file.delete()
				return null
			}
			val header = String(raw, 0, newline, Charsets.UTF_8)
			if (!header.startsWith(IMAGE_FORMAT_PREFIX)) {
				file.delete()
				return null
			}
			val mime = header.substring(IMAGE_FORMAT_PREFIX.length)
			if (mime.isBlank() || newline + 1 >= raw.size) {
				file.delete()
				return null
			}
			file.setLastModified(System.currentTimeMillis())
			CachedRemoteImage(mimeType = mime, bytes = raw.copyOfRange(newline + 1, raw.size))
		} catch (e: Exception) {
			runCatching { file.delete() }
			null
		}
	}

	@Synchronized
	fun putImage(key: String, mimeType: String, bytes: ByteArray) {
		if (bytes.isEmpty() || mimeType.isBlank()) return
		try {
			dir.mkdirs()
			val name = IMAGE_FILE_PREFIX + key
			val temp = File(dir, "$name.tmp")
			val cleanMime = mimeType.replace('\n', ' ').replace('\r', ' ').trim()
			FileOutputStream(temp).use { out ->
				out.write("$IMAGE_FORMAT_PREFIX$cleanMime\n".toByteArray(Charsets.UTF_8))
				out.write(bytes)
			}
			val target = File(dir, name)
			if (!moveIntoPlace(temp, target)) {
				temp.delete()
				return
			}
			trim()
		} catch (e: Exception) {
			// Nothing worth failing an image over
		}
	}

	/** Re-evaluates the dynamic storage budget and evicts the oldest entries if over budget. */
	@Synchronized
	fun trimNow() {
		try {
			trim()
		} catch (_: Exception) {
			// Best effort
		}
	}

	private fun moveIntoPlace(temp: File, target: File): Boolean {
		if (temp.renameTo(target)) return true
		if (target.exists() && target.delete() && temp.renameTo(target)) return true
		return false
	}

	private fun trim() {
		val files = dir.listFiles { file -> file.isFile && !file.name.endsWith(".tmp") } ?: return
		val entries = files.map { RemoteText.CacheEntry(it.name, it.length(), it.lastModified()) }
		val currentBytes = entries.sumOf { it.size }
		val maxBytes = maxBytesProvider(currentBytes)
		for (name in RemoteText.entriesToEvict(entries, maxBytes)) {
			File(dir, name).delete()
		}
	}

	companion object {

		const val DEFAULT_MAX_BYTES = 30L * 1024 * 1024

		private const val FORMAT_PREFIX = "kr-text-v2 "
		private const val SANITIZED_PREFIX = "kr-text-v3 "
		private const val IMAGE_FILE_PREFIX = "img_"
		private const val IMAGE_FORMAT_PREFIX = "kr-img-v1 "
	}
}
