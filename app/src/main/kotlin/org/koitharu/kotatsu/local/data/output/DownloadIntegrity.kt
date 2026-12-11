package org.koitharu.kotatsu.local.data.output

import okio.IOException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipFile

/**
 * Guards downloaded pages and chapter archives against truncation, HTML error pages served with
 * HTTP 200, and half-written files or indexes.
 */
object DownloadIntegrity {

	private const val TAIL_SCAN_JPEG_BYTES = 4096
	private const val TAIL_SCAN_SMALL_BYTES = 64

	private val PNG_MAGIC = byteArrayOf(
		0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
	)
	private val PNG_IEND = byteArrayOf(
		0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
	)
	private val JXL_CONTAINER = byteArrayOf(
		0x00, 0x00, 0x00, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A,
	)

	/**
	 * Verifies that [file] is non-empty, matches [expectedContentLength] when known, starts with a
	 * supported image magic header, and is not truncated according to its container structure.
	 *
	 * @throws IOException when the file is empty, truncated, or not a valid image
	 */
	@Throws(IOException::class)
	fun verifyImageFile(file: File, expectedContentLength: Long = -1L) {
		if (!file.isFile) {
			throw IOException("Downloaded file does not exist: ${file.name}")
		}
		val length = file.length()
		if (length <= 0L) {
			throw IOException("Downloaded image is empty: ${file.name}")
		}
		if (expectedContentLength >= 0L && length != expectedContentLength) {
			throw IOException(
				"Incomplete download for ${file.name}: expected $expectedContentLength bytes, got $length",
			)
		}
		val header = ByteArray(minOf(32L, length).toInt())
		RandomAccessFile(file, "r").use { raf ->
			raf.readFully(header)
			when {
				isJpeg(header) -> {
					if (length < 4L || !containsSequenceInTail(raf, length, TAIL_SCAN_JPEG_BYTES, 0xFF, 0xD9)) {
						throw IOException("Truncated JPEG image: ${file.name}")
					}
				}

				isPng(header) -> {
					if (length < 20L || !containsBytesInTail(raf, length, TAIL_SCAN_SMALL_BYTES, PNG_IEND)) {
						throw IOException("Truncated PNG image: ${file.name}")
					}
				}

				isWebp(header) -> {
					val riffSize = readLittleEndianUInt32(header, 4)
					val expectedSize = riffSize + 8L
					if (riffSize < 12L || length < expectedSize) {
						throw IOException(
							"Truncated WebP image: ${file.name} (expected at least $expectedSize bytes, got $length)",
						)
					}
				}

				isGif(header) -> {
					if (length < 14L || !containsByteInTail(raf, length, TAIL_SCAN_SMALL_BYTES, 0x3B)) {
						throw IOException("Truncated GIF image: ${file.name}")
					}
				}

				isBmp(header) -> {
					val declaredSize = readLittleEndianUInt32(header, 2)
					if (length < 26L || (declaredSize >= 26L && length < declaredSize)) {
						throw IOException(
							"Truncated BMP image: ${file.name} (expected at least $declaredSize bytes, got $length)",
						)
					}
				}

				isAvif(raf, header, length) -> {
					if (length < 32L) {
						throw IOException("Truncated AVIF image: ${file.name}")
					}
				}

				isJxl(header) -> {
					if (length < 12L) {
						throw IOException("Truncated JXL image: ${file.name}")
					}
				}

				else -> throw IOException("Downloaded file is not a supported image: ${file.name}")
			}
		}
	}

	/**
	 * Opens [file] as a [ZipFile] and verifies its central directory is readable, contains at least
	 * [minEntries] entries, and includes [requireEntry] when specified.
	 */
	@Throws(IOException::class)
	fun verifyZipArchive(
		file: File,
		minEntries: Int = 1,
		requireEntry: String? = null,
	) {
		if (!file.isFile || file.length() <= 0L) {
			throw IOException("Archive is empty or missing: ${file.name}")
		}
		ZipFile(file).use { zip ->
			var count = 0
			var foundRequired = requireEntry == null
			val entries = zip.entries()
			while (entries.hasMoreElements()) {
				val entry = entries.nextElement()
				if (entry.size < 0L) {
					throw IOException("Corrupted zip entry ${entry.name} in ${file.name}")
				}
				if (requireEntry != null && entry.name == requireEntry) {
					zip.getInputStream(entry).use { it.read() }
					foundRequired = true
				}
				if (!entry.isDirectory) {
					count++
				}
			}
			if (count < minEntries) {
				throw IOException(
					"Incomplete archive ${file.name}: expected at least $minEntries entries, found $count",
				)
			}
			if (!foundRequired) {
				throw IOException("Archive ${file.name} is missing required entry $requireEntry")
			}
		}
	}

	/**
	 * Replaces [target] with [source] without deleting an existing [target] until [source] is moved
	 * into place. Restores the previous [target] if the rename fails.
	 */
	@Throws(IOException::class)
	fun replaceFileAtomically(source: File, target: File) {
		if (!source.isFile) {
			throw IOException("Source file does not exist: ${source.absolutePath}")
		}
		target.parentFile?.mkdirs()
		if (!target.exists()) {
			if (!source.renameTo(target)) {
				throw IOException("Failed to rename ${source.name} to ${target.name}")
			}
			return
		}
		val backup = File(target.parentFile, "${target.name}.bak")
		if (backup.exists()) {
			backup.delete()
		}
		if (!target.renameTo(backup)) {
			throw IOException("Failed to stage existing ${target.name} before replacement")
		}
		if (source.renameTo(target)) {
			backup.delete()
		} else {
			backup.renameTo(target)
			throw IOException("Failed to replace ${target.name} with ${source.name}")
		}
	}

	/**
	 * Writes UTF-8 [text] to a temporary file, flushes and syncs it to disk, then replaces [target]
	 * atomically so crashes mid-write cannot leave a truncated file.
	 */
	@Throws(IOException::class)
	fun writeTextAtomically(target: File, text: String) {
		target.parentFile?.mkdirs()
		val tmp = File(target.parentFile, "${target.name}.tmp")
		try {
			FileOutputStream(tmp).use { fos ->
				fos.write(text.toByteArray(Charsets.UTF_8))
				fos.flush()
				runCatching { fos.fd.sync() }
			}
			replaceFileAtomically(tmp, target)
		} catch (e: Throwable) {
			tmp.delete()
			throw e
		}
	}

	private fun isJpeg(h: ByteArray): Boolean =
		h.size >= 3 && h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() && h[2] == 0xFF.toByte()

	private fun isPng(h: ByteArray): Boolean =
		h.size >= PNG_MAGIC.size && PNG_MAGIC.indices.all { h[it] == PNG_MAGIC[it] }

	private fun isWebp(h: ByteArray): Boolean =
		h.size >= 12 &&
			h[0] == 'R'.code.toByte() && h[1] == 'I'.code.toByte() && h[2] == 'F'.code.toByte() && h[3] == 'F'.code.toByte() &&
			h[8] == 'W'.code.toByte() && h[9] == 'E'.code.toByte() && h[10] == 'B'.code.toByte() && h[11] == 'P'.code.toByte()

	private fun isGif(h: ByteArray): Boolean =
		h.size >= 6 &&
			h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte() && h[2] == 'F'.code.toByte() &&
			h[3] == '8'.code.toByte() && (h[4] == '7'.code.toByte() || h[4] == '9'.code.toByte()) &&
			h[5] == 'a'.code.toByte()

	private fun isBmp(h: ByteArray): Boolean =
		h.size >= 6 && h[0] == 'B'.code.toByte() && h[1] == 'M'.code.toByte()

	private fun isJxl(h: ByteArray): Boolean =
		(h.size >= 2 && h[0] == 0xFF.toByte() && h[1] == 0x0A.toByte()) ||
			(h.size >= JXL_CONTAINER.size && JXL_CONTAINER.indices.all { h[it] == JXL_CONTAINER[it] })

	private fun isAvif(raf: RandomAccessFile, h: ByteArray, length: Long): Boolean {
		if (h.size < 16) return false
		if (h[4] != 'f'.code.toByte() || h[5] != 't'.code.toByte() || h[6] != 'y'.code.toByte() || h[7] != 'p'.code.toByte()) {
			return false
		}
		val boxSize = readBigEndianUInt32(h, 0)
		if (boxSize < 16L || boxSize > 256L || boxSize > length) return false
		val box = ByteArray(boxSize.toInt())
		raf.seek(0L)
		raf.readFully(box)
		if (isAvifBrand(box, 8)) return true
		var offset = 16
		while (offset + 4 <= box.size) {
			if (isAvifBrand(box, offset)) return true
			offset += 4
		}
		return false
	}

	private fun isAvifBrand(b: ByteArray, offset: Int): Boolean =
		b[offset] == 'a'.code.toByte() &&
			b[offset + 1] == 'v'.code.toByte() &&
			b[offset + 2] == 'i'.code.toByte() &&
			(b[offset + 3] == 'f'.code.toByte() || b[offset + 3] == 's'.code.toByte())

	private fun readLittleEndianUInt32(b: ByteArray, offset: Int): Long =
		(b[offset].toLong() and 0xFFL) or
			((b[offset + 1].toLong() and 0xFFL) shl 8) or
			((b[offset + 2].toLong() and 0xFFL) shl 16) or
			((b[offset + 3].toLong() and 0xFFL) shl 24)

	private fun readBigEndianUInt32(b: ByteArray, offset: Int): Long =
		((b[offset].toLong() and 0xFFL) shl 24) or
			((b[offset + 1].toLong() and 0xFFL) shl 16) or
			((b[offset + 2].toLong() and 0xFFL) shl 8) or
			(b[offset + 3].toLong() and 0xFFL)

	private fun readTail(raf: RandomAccessFile, length: Long, maxTail: Int): ByteArray {
		val count = minOf(length, maxTail.toLong()).toInt()
		val buf = ByteArray(count)
		raf.seek(length - count)
		raf.readFully(buf)
		return buf
	}

	private fun containsByteInTail(raf: RandomAccessFile, length: Long, maxTail: Int, target: Int): Boolean {
		val tail = readTail(raf, length, maxTail)
		val b = target.toByte()
		for (i in tail.lastIndex downTo 0) {
			if (tail[i] == b) return true
		}
		return false
	}

	private fun containsSequenceInTail(raf: RandomAccessFile, length: Long, maxTail: Int, b0: Int, b1: Int): Boolean {
		val tail = readTail(raf, length, maxTail)
		val first = b0.toByte()
		val second = b1.toByte()
		for (i in tail.lastIndex - 1 downTo 0) {
			if (tail[i] == first && tail[i + 1] == second) return true
		}
		return false
	}

	private fun containsBytesInTail(raf: RandomAccessFile, length: Long, maxTail: Int, seq: ByteArray): Boolean {
		val tail = readTail(raf, length, maxTail)
		if (tail.size < seq.size) return false
		outer@ for (i in tail.size - seq.size downTo 0) {
			for (j in seq.indices) {
				if (tail[i + j] != seq[j]) continue@outer
			}
			return true
		}
		return false
	}
}
