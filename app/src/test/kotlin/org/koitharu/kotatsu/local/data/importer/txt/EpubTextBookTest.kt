package org.koitharu.kotatsu.local.data.importer.txt

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.local.data.input.epub.EpubPackage
import org.koitharu.kotatsu.local.data.input.epub.ZipFileEntries
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class EpubTextBookTest {

	@get:Rule
	val tmp = TemporaryFolder()

	private val text = "Chapter 1\n\nIt began & ended <here>.\n\nChapter 2\n\nSecond \"one\".\n\nChapter 3\n\nThe end."

	@Test
	fun escapesMarkupAndDropsIllegalCharacters() {
		assertEquals("a &amp; b &lt;c&gt; &quot;d&quot; &#39;e&#39;", EpubTextBook.escape("a & b <c> \"d\" 'e'"))
		assertEquals("ab\ncd", EpubTextBook.escape("a\u0000b\ncd\u0008"))
		assertEquals("😀", EpubTextBook.escape("😀"))
		assertEquals("x", EpubTextBook.escape("x\uD800")) // a lone surrogate cannot be written
	}

	@Test
	fun mimetypeIsFirstAndStored() {
		val bytes = write(TextChapters.split(text, "My Book"), "My Book")
		ZipInputStream(bytes.inputStream()).use { zip ->
			val first = zip.nextEntry
			assertEquals("mimetype", first.name)
			assertEquals(ZipEntry.STORED, first.method)
			assertEquals("application/epub+zip", zip.readBytes().toString(Charsets.US_ASCII))
		}
		// The name sits at a fixed place after the local header, where tools that sniff the file type look for it
		assertEquals("mimetype", String(bytes, 30, 8, Charsets.US_ASCII))
		assertEquals("application/epub+zip", String(bytes, 38, 20, Charsets.US_ASCII))
	}

	@Test
	fun everyXmlPartIsWellFormed() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(write(TextChapters.split(text, "My Book"), "My <Book> & Co"))
		ZipFile(file).use { zip ->
			for (entry in zip.entries().asSequence().filter { it.name != "mimetype" }) {
				val xml = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)
				val parser = Parser.xmlParser().setTrackErrors(10)
				Jsoup.parse(xml, "", parser)
				assertTrue("${entry.name}: ${parser.errors}", parser.errors.isEmpty())
			}
		}
	}

	@Test
	fun roundTripThroughEpubPackage() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(write(TextChapters.split(text, "My Book"), "My Book"))
		val book = ZipFileEntries(file).use { EpubPackage.parse(it) }
		assertNotNull(book)
		book!!
		assertEquals("My Book", book.title)
		assertEquals("und", book.language)
		assertEquals(3, book.chapters.size)
		assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), book.chapters.map { it.title })
		assertEquals(
			listOf("OEBPS/chap1.xhtml", "OEBPS/chap2.xhtml", "OEBPS/chap3.xhtml"),
			book.chapters.map { it.path },
		)
		ZipFile(file).use { zip ->
			val html = zip.getInputStream(zip.getEntry("OEBPS/chap1.xhtml")).use { it.readBytes() }
				.toString(Charsets.UTF_8)
			val doc = Jsoup.parse(html, "", Parser.xmlParser())
			assertEquals("Chapter 1", doc.select("h2").text())
			assertEquals("It began & ended <here>.", doc.select("p").text())
		}
	}

	@Test
	fun singleChapterBookWithoutHeading() {
		val file = tmp.newFile("short.epub")
		file.writeBytes(write(TextChapters.split("Just a few words.", "Short"), "Short"))
		val book = ZipFileEntries(file).use { EpubPackage.parse(it) }!!
		assertEquals(listOf("Short"), book.chapters.map { it.title })
		ZipFile(file).use { zip ->
			val html = zip.getInputStream(zip.getEntry("OEBPS/chap1.xhtml")).use { it.readBytes() }
				.toString(Charsets.UTF_8)
			assertFalse("<h2>" in html)
		}
	}

	@Test
	fun convertWritesNextToExistingFilesWithoutReplacingThem() {
		val dir = tmp.newFolder("lib")
		val bytes = text.toByteArray(Charsets.UTF_8)
		val first = TxtToEpub.convert(bytes, "My Story.txt", dir)
		val second = TxtToEpub.convert(bytes, "My Story.txt", dir)
		assertEquals("My Story.epub", first.name)
		assertEquals("My Story_1.epub", second.name)
		// No temporary file is left
		assertEquals(setOf("My Story.epub", "My Story_1.epub"), dir.list()!!.toSet())
		assertEquals(3, ZipFileEntries(second).use { EpubPackage.parse(it) }!!.chapters.size)
	}

	@Test
	fun emptyTextLeavesNothingBehind() {
		val dir = tmp.newFolder("empty")
		val failed = runCatching { TxtToEpub.convert("  \n \n".toByteArray(), "x.txt", dir) }.isFailure
		assertTrue(failed)
		assertEquals(0, dir.list()!!.size)
	}

	@Test
	fun titleIsTheFileNameWithoutExtension() {
		assertEquals("My Story", TxtToEpub.bookTitle("My Story.txt"))
		assertEquals("a.b", TxtToEpub.bookTitle("a.b.TXT"))
		assertEquals("noext", TxtToEpub.bookTitle("noext"))
	}

	private fun write(chapters: List<TextChapter>, title: String): ByteArray {
		val out = ByteArrayOutputStream()
		EpubTextBook.write(out, title, chapters)
		return out.toByteArray()
	}
}
