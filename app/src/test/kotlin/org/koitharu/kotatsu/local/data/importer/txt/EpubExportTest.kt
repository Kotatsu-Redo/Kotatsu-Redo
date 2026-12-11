package org.koitharu.kotatsu.local.data.importer.txt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.local.data.input.epub.EpubPackage
import org.koitharu.kotatsu.local.data.input.epub.ZipFileEntries
import org.xml.sax.InputSource
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.Base64
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class EpubExportTest {

	@get:Rule
	val tmp = TemporaryFolder()

	// Real file signatures, so that the type is found from the bytes
	private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
	private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 9, 9)
	private val cover = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 7, 7, 7)

	private fun dataUrl(type: String, bytes: ByteArray) = "data:$type;base64," + Base64.getEncoder().encodeToString(bytes)

	private val chapters = listOf(
		EpubExport.Chapter(
			"Arrival",
			"<html><body><p>First &amp; <b>bold</b><br>line two&nbsp;here</p>" +
				"<img src=\"${dataUrl("image/png", png)}\" alt=\"a\"><p>Unclosed",
		),
		EpubExport.Chapter(
			"Departure <the end>",
			"<html><body><h2>Leaving</h2><p onclick=\"x()\">Bye</p><script>alert(1)</script>" +
				"<img src=\"${dataUrl("image/jpeg", jpeg)}\"><img src=\"${dataUrl("image/png", png)}\">" +
				"<img src=\"https://site.example/remote.jpg\"></body></html>",
		),
	)

	private fun export(withCover: Boolean = true): ByteArray {
		val out = ByteArrayOutputStream()
		EpubExport.write(
			out,
			title = "My Novel",
			authors = listOf("A. Writer", "B. Other"),
			description = "About things & more",
			cover = if (withCover) EpubExport.Cover(cover, "image/png") else null,
			chapters = chapters,
		)
		return out.toByteArray()
	}

	private fun parseStrictly(xml: String) {
		val factory = DocumentBuilderFactory.newInstance()
		factory.isNamespaceAware = true
		factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
	}

	@Test
	fun everyXmlPartIsWellFormed() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(export())
		ZipFile(file).use { zip ->
			for (entry in zip.entries().asSequence().filter { it.name.endsWith(".xhtml") || it.name.endsWith(".opf") }) {
				// A strict parser: unclosed tags and undeclared entities (&nbsp;) both fail here
				parseStrictly(zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8))
			}
		}
	}

	@Test
	fun parsesBackWithChaptersTitlesAndCover() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(export())
		val book = ZipFileEntries(file).use { EpubPackage.parse(it) }
		assertNotNull(book)
		book!!
		assertEquals("My Novel", book.title)
		assertEquals(listOf("A. Writer", "B. Other"), book.authors)
		assertEquals("About things & more", book.description)
		assertEquals(listOf("Arrival", "Departure <the end>"), book.chapters.map { it.title })
		assertEquals(listOf("OEBPS/chap1.xhtml", "OEBPS/chap2.xhtml"), book.chapters.map { it.path })
		assertEquals("OEBPS/images/cover.png", book.coverPath)
		ZipFile(file).use { zip ->
			assertArrayEquals(cover, zip.getInputStream(zip.getEntry("OEBPS/images/cover.png")).readBytes())
		}
	}

	@Test
	fun picturesBecomeFilesOfThePackage() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(export())
		ZipFile(file).use { zip ->
			val names = zip.entries().asSequence().map { it.name }.toSet()
			// The png shown twice is one file, the jpeg another
			assertTrue("OEBPS/images/img1.png" in names)
			assertTrue("OEBPS/images/img2.jpg" in names)
			assertFalse("OEBPS/images/img3.png" in names)
			assertArrayEquals(png, zip.getInputStream(zip.getEntry("OEBPS/images/img1.png")).readBytes())
			assertArrayEquals(jpeg, zip.getInputStream(zip.getEntry("OEBPS/images/img2.jpg")).readBytes())

			val first = zip.getInputStream(zip.getEntry("OEBPS/chap1.xhtml")).readBytes().toString(Charsets.UTF_8)
			assertTrue("src=\"images/img1.png\"" in first)
			assertFalse("data:" in first)
			val second = zip.getInputStream(zip.getEntry("OEBPS/chap2.xhtml")).readBytes().toString(Charsets.UTF_8)
			assertTrue("src=\"images/img2.jpg\"" in second)
			assertTrue("src=\"images/img1.png\"" in second)

			val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().toString(Charsets.UTF_8)
			assertTrue("href=\"images/img1.png\" media-type=\"image/png\"" in opf)
			assertTrue("href=\"images/img2.jpg\" media-type=\"image/jpeg\"" in opf)
			assertTrue("properties=\"cover-image\"" in opf)
			assertTrue("<meta name=\"cover\" content=\"cover-image\"/>" in opf)
		}
	}

	@Test
	fun scriptsAndHandlersAreDroppedAndRemotePicturesDeclared() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(export())
		ZipFile(file).use { zip ->
			val second = zip.getInputStream(zip.getEntry("OEBPS/chap2.xhtml")).readBytes().toString(Charsets.UTF_8)
			assertFalse("script" in second)
			assertFalse("onclick" in second)
			assertTrue("<h2>Leaving</h2>" in second)
			val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().toString(Charsets.UTF_8)
			assertTrue("href=\"chap2.xhtml\" media-type=\"application/xhtml+xml\" properties=\"remote-resources\"" in opf)
			assertFalse("href=\"chap1.xhtml\" media-type=\"application/xhtml+xml\" properties" in opf)
		}
	}

	@Test
	fun bookWithoutCoverHasNone() {
		val file = tmp.newFile("book.epub")
		file.writeBytes(export(withCover = false))
		val book = ZipFileEntries(file).use { EpubPackage.parse(it) }!!
		assertNull(book.coverPath)
	}

	@Test
	fun undecodablePictureIsLeftAlone() {
		val document = EpubExport.convertChapter(
			"X",
			"<p><img src=\"data:image/png;base64,@@@@\"><img src=\"data:text/plain;base64,QUJD\"></p>",
			EpubExport.ImageStore(),
		)
		assertTrue("data:image/png;base64,@@@@" in document.xhtml)
		assertTrue("data:text/plain" in document.xhtml)
	}

	@Test
	fun foreignNamespaceMarkupAndOddAttributesDoNotBreakXml() {
		val document = EpubExport.convertChapter(
			"X",
			"<p>a<o:p>word</o:p> <span @click=\"x\" xlink:href=\"y\" data-kr-b=\"3\" class=\"k\">z</span>\u0001</p>",
			EpubExport.ImageStore(),
		)
		parseStrictly(document.xhtml)
		assertTrue("aword" in document.xhtml)
		assertTrue("class=\"k\"" in document.xhtml)
		assertFalse("data-kr-b" in document.xhtml)
		assertFalse("@click" in document.xhtml)
	}

	@Test
	fun textBookCoverIsFoundByEpubPackage() {
		val out = ByteArrayOutputStream()
		EpubTextBook.write(out, "Story", TextChapters.split("Just a few words.", "Story"), cover = cover)
		val file = tmp.newFile("story.epub")
		file.writeBytes(out.toByteArray())
		val book = ZipFileEntries(file).use { EpubPackage.parse(it) }!!
		assertEquals("OEBPS/images/cover.png", book.coverPath)
		ZipFile(file).use { zip ->
			val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().toString(Charsets.UTF_8)
			assertTrue("<meta name=\"cover\" content=\"cover-image\"/>" in opf)
			parseStrictly(opf)
		}
	}

	@Test
	fun convertAddsDrawnCoverAndSkipsItWhenDrawingFails() {
		val dir = tmp.newFolder("lib")
		val bytes = "Chapter 1\n\nA\n\nChapter 2\n\nB".toByteArray()
		val withCover = TxtToEpub.convert(bytes, "A.txt", dir, drawCover = { cover })
		assertEquals("OEBPS/images/cover.png", ZipFileEntries(withCover).use { EpubPackage.parse(it) }!!.coverPath)
		val without = TxtToEpub.convert(bytes, "B.txt", dir, drawCover = { error("no canvas") })
		assertNull(ZipFileEntries(without).use { EpubPackage.parse(it) }!!.coverPath)
	}

	@Test
	fun partLabelComesFromTheCaller() {
		val paragraph = "word ".repeat(2000)
		val text = (1..30).joinToString("\n\n") { paragraph }
		val chapters = TextChapters.split(text, "Book", partLabel = { "Partie $it" })
		assertTrue(chapters.size > 1)
		assertEquals("Partie 1", chapters[0].title)
		assertEquals("Partie 2", chapters[1].title)
		assertEquals("Part 1", TextChapters.split(text, "Book")[0].title)
	}
}
