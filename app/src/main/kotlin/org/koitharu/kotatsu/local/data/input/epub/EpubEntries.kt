package org.koitharu.kotatsu.local.data.input.epub

import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile

/**
 * What the EPUB reader needs from a book: its entries by path. A zip file on disk is one source; tests use a map.
 * Paths are as written in the zip, with `/` and no leading slash.
 */
interface EpubEntries {

	/** The bytes of an entry, or null when it is missing, unreadable or too large to be a metadata file. */
	fun read(path: String): ByteArray?

	/** Every file in the book. */
	fun paths(): List<String>
}

class ZipFileEntries(file: File) : EpubEntries, Closeable {

	private val zip = ZipFile(file)

	override fun read(path: String): ByteArray? = try {
		val entry = zip.getEntry(path)
		if (entry == null || entry.isDirectory || entry.size > MAX_ENTRY_SIZE) {
			null
		} else {
			zip.getInputStream(entry).use { it.readBytes() }
		}
	} catch (e: Exception) {
		null
	}

	override fun paths(): List<String> = try {
		zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
	} catch (e: Exception) {
		emptyList()
	}

	override fun close() = zip.close()

	private companion object {

		/** The OPF, the container and the table of contents are small; nothing bigger is one of them. */
		const val MAX_ENTRY_SIZE = 16L * 1024 * 1024
	}
}
