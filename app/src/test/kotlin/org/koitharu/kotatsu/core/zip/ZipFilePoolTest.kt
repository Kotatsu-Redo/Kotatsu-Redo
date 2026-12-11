package org.koitharu.kotatsu.core.zip

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipFilePoolTest {

	@get:Rule
	val tempFolder = TemporaryFolder()

	@After
	fun tearDown() {
		ZipFilePool.clear()
	}

	private fun createZip(name: String, entries: Map<String, ByteArray>): File {
		val file = File(tempFolder.root, name)
		ZipOutputStream(FileOutputStream(file)).use { zos ->
			for ((entryName, bytes) in entries) {
				zos.putNextEntry(ZipEntry(entryName))
				zos.write(bytes)
				zos.closeEntry()
			}
		}
		return file
	}

	@Test
	fun reusesOpenZipHandleAcrossRepeatedReads() {
		val zipFile = createZip(
			"manga.cbz",
			mapOf(
				"001.webp" to "first-page".encodeToByteArray(),
				"002.webp" to "second-page".encodeToByteArray(),
			),
		)

		val first = ZipFilePool.openEntryStream(zipFile.absolutePath, "001.webp")!!.use { it.readBytes().decodeToString() }
		val second = ZipFilePool.openEntryStream(zipFile.absolutePath, "002.webp")!!.use { it.readBytes().decodeToString() }

		assertEquals("first-page", first)
		assertEquals("second-page", second)
		assertEquals(1, ZipFilePool.cachedCount())
		assertEquals("first-page".length.toLong(), ZipFilePool.entrySize(zipFile.absolutePath, "001.webp"))
		assertEquals(-1L, ZipFilePool.entrySize(zipFile.absolutePath, "missing.webp"))
		assertNull(ZipFilePool.openEntryStream(zipFile.absolutePath, "missing.webp"))
	}

	@Test
	fun evictedArchiveRemainsReadableUntilActiveStreamCloses() {
		val zips = (1..6).map { i ->
			createZip("book_$i.cbz", mapOf("page.txt" to "content-$i".encodeToByteArray()))
		}

		// Hold an active stream open on book_1 while opening 5 more archives (forcing LRU eviction)
		val activeStream = ZipFilePool.openEntryStream(zips[0].absolutePath, "page.txt")
		assertNotNull(activeStream)

		for (i in 1 until zips.size) {
			val text = ZipFilePool.openEntryStream(zips[i].absolutePath, "page.txt")!!.use {
				it.readBytes().decodeToString()
			}
			assertEquals("content-${i + 1}", text)
		}

		// Cache must stay bounded at MAX_OPEN_FILES (4), yet activeStream must still read cleanly
		assertEquals(4, ZipFilePool.cachedCount())
		val firstText = activeStream!!.use { it.readBytes().decodeToString() }
		assertEquals("content-1", firstText)
	}

	@Test
	fun detectsModifiedArchiveOnDisk() {
		val file = createZip("changing.cbz", mapOf("p.txt" to "v1".encodeToByteArray()))
		assertEquals("v1", ZipFilePool.openEntryStream(file.absolutePath, "p.txt")!!.use { it.readBytes().decodeToString() })

		// Overwrite with different length and newer timestamp
		val updated = createZip("changing.cbz", mapOf("p.txt" to "version-two".encodeToByteArray()))
		updated.setLastModified(System.currentTimeMillis() + 5_000L)

		assertEquals("version-two", ZipFilePool.openEntryStream(updated.absolutePath, "p.txt")!!.use { it.readBytes().decodeToString() })
	}
}
