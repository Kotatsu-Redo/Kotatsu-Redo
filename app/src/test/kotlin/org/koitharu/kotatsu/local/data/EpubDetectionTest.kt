package org.koitharu.kotatsu.local.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubDetectionTest {

	@get:Rule
	val tmp = TemporaryFolder()

	@Test
	fun epubExtensionIsAnArchiveAndABook() {
		val file = zip("a.epub", "anything.txt" to "x")
		assertTrue(file.isZipArchive)
		assertTrue(file.isEpubBook)
		assertTrue(hasZipExtension("Some Book.EPUB"))
		assertTrue(hasEpubExtension("Some Book.EPUB"))
	}

	@Test
	fun zipWithEpubMimetypeIsABook() {
		assertTrue(zip("a.zip", "mimetype" to "application/epub+zip").isEpubBook)
		assertTrue(zip("b.cbz", "mimetype" to "application/epub+zip\n").isEpubBook)
	}

	@Test
	fun bookWithAnIndexIsStillABook() {
		val file = zip("c.zip", "mimetype" to "application/epub+zip", "index.json" to "{}")
		assertTrue(file.isEpubBook)
	}

	@Test
	fun ordinaryArchivesAreNotBooks() {
		assertFalse(zip("d.cbz", "001.jpg" to "x").isEpubBook)
		assertFalse(zip("e.zip", "mimetype" to "text/plain").isEpubBook)
		assertFalse(tmp.newFolder("dir.epub").isEpubBook)
		assertFalse(File(tmp.root, "missing.epub").isEpubBook)
		assertFalse(hasEpubExtension("a.cbz"))
		assertEquals(false, hasZipExtension("a.pdf"))
	}

	private fun zip(name: String, vararg entries: Pair<String, String>): File {
		val file = tmp.newFile(name)
		ZipOutputStream(file.outputStream()).use { out ->
			for ((entry, content) in entries) {
				out.putNextEntry(ZipEntry(entry))
				out.write(content.toByteArray())
				out.closeEntry()
			}
		}
		return file
	}
}
