package org.koitharu.kotatsu.reader.text

import java.io.File
import java.io.IOException
import java.io.InputStream

/** What came of checking a file that was offered as the reader's font. */
enum class FontCheck { OK, TOO_BIG, NOT_A_FONT, UNREADABLE }

/**
 * The reader's own font: one file the reader picked, kept apart from the book so that it serves every book. Only
 * what looks like a font is accepted, as the file ends up in a WebView; the first bytes are what tell, since file
 * managers rarely know font types and the name proves nothing.
 */
object CustomFont {

	const val MAX_SIZE = 30L * 1024 * 1024

	const val DIRECTORY = "fonts"
	const val FILE_NAME = "reader-font"
	private const val TEMP_NAME = "reader-font.tmp"

	private const val HEADER_SIZE = 4
	private val TRUETYPE = byteArrayOf(0, 1, 0, 0)
	private val TRUE = "true".toByteArray(Charsets.US_ASCII)
	private val OPENTYPE = "OTTO".toByteArray(Charsets.US_ASCII)
	private val COLLECTION = "ttcf".toByteArray(Charsets.US_ASCII)
	private val WOFF = "wOFF".toByteArray(Charsets.US_ASCII)
	private val WOFF2 = "wOF2".toByteArray(Charsets.US_ASCII)

	/** Whether the first bytes are those of a TrueType, OpenType, collection, WOFF or WOFF2 font. */
	fun isFontHeader(header: ByteArray, length: Int = header.size): Boolean {
		if (length < HEADER_SIZE) {
			return false
		}
		return listOf(TRUETYPE, TRUE, OPENTYPE, COLLECTION, WOFF, WOFF2).any { magic ->
			magic.indices.all { header[it] == magic[it] }
		}
	}

	/** The type the WebView is told the file has; it looks at the bytes anyway, so this is a courtesy. */
	fun mimeType(header: ByteArray): String = when {
		header.size >= HEADER_SIZE && header.copyOf(HEADER_SIZE).contentEquals(WOFF) -> "font/woff"
		header.size >= HEADER_SIZE && header.copyOf(HEADER_SIZE).contentEquals(WOFF2) -> "font/woff2"
		header.size >= HEADER_SIZE && header.copyOf(HEADER_SIZE).contentEquals(OPENTYPE) -> "font/otf"
		else -> "font/ttf"
	}

	/** Judges a file by its start and its size; [size] is what has been counted, or is known to be, so far. */
	fun check(header: ByteArray, length: Int, size: Long): FontCheck = when {
		size > MAX_SIZE -> FontCheck.TOO_BIG
		!isFontHeader(header, length) -> FontCheck.NOT_A_FONT
		else -> FontCheck.OK
	}

	fun file(filesDir: File): File = File(File(filesDir, DIRECTORY), FILE_NAME)

	/**
	 * Copies [input] over the earlier font, if it is a font. The copy goes to a temporary file first and is renamed
	 * when whole, so that a refused or interrupted pick leaves the earlier font as it was. The size is counted while
	 * copying: what the provider says it is can be wrong.
	 */
	fun install(input: InputStream, filesDir: File): FontCheck {
		val target = file(filesDir)
		val folder = target.parentFile ?: return FontCheck.UNREADABLE
		val temp = File(folder, TEMP_NAME)
		return try {
			if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) {
				return FontCheck.UNREADABLE
			}
			val header = ByteArray(HEADER_SIZE)
			var headerLength = 0
			var total = 0L
			var verdict = FontCheck.OK
			temp.outputStream().use { out ->
				val buffer = ByteArray(64 * 1024)
				while (true) {
					val read = input.read(buffer)
					if (read < 0) break
					if (headerLength < HEADER_SIZE) {
						val take = minOf(HEADER_SIZE - headerLength, read)
						System.arraycopy(buffer, 0, header, headerLength, take)
						headerLength += take
					}
					total += read
					if (headerLength >= HEADER_SIZE && !isFontHeader(header, headerLength)) {
						verdict = FontCheck.NOT_A_FONT
						break
					}
					if (total > MAX_SIZE) {
						verdict = FontCheck.TOO_BIG
						break
					}
					out.write(buffer, 0, read)
				}
			}
			if (verdict == FontCheck.OK) {
				verdict = check(header, headerLength, total)
			}
			if (verdict != FontCheck.OK) {
				temp.delete()
				return verdict
			}
			val previous = target.lastModified()
			if (target.exists() && !target.delete()) {
				temp.delete()
				return FontCheck.UNREADABLE
			}
			if (!temp.renameTo(target)) {
				temp.delete()
				return FontCheck.UNREADABLE
			}
			// The version of the font is its time: a new file must never look like the one before it
			if (target.lastModified() <= previous) {
				target.setLastModified(previous + 1000)
			}
			FontCheck.OK
		} catch (e: IOException) {
			temp.delete()
			FontCheck.UNREADABLE
		}
	}

	/** The first bytes of the installed font, for telling its type, or empty if there is none. */
	fun readHeader(file: File): ByteArray = try {
		file.inputStream().use { input ->
			val header = ByteArray(HEADER_SIZE)
			val read = input.read(header)
			if (read == HEADER_SIZE) header else ByteArray(0)
		}
	} catch (e: IOException) {
		ByteArray(0)
	}

	/** The version to put into the style sheet: null when there is no font, so that the style falls back. */
	fun version(file: File): Long? = file.takeIf { it.isFile && it.length() > 0 }?.lastModified()
}
