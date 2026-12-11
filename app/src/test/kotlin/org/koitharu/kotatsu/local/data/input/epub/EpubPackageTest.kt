package org.koitharu.kotatsu.local.data.input.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubPackageTest {

	@get:Rule
	val tmp = TemporaryFolder()

	@Test
	fun epub3WithNavAndCoverImage() {
		val book = parse("epub3_nav")
		assertEquals("The Test Book", book.title)
		assertEquals(listOf("Ann Author", "Bob Writer"), book.authors)
		assertEquals("A short story.", book.description)
		assertEquals("en", book.language)
		assertEquals(listOf("Fantasy", "Adventure"), book.tags)
		assertEquals("cover.jpg", book.coverPath)
		// Not the cover: the first image of the manifest, for books that name none
		assertEquals("pic.png", book.firstImagePath)
		assertEquals(listOf("ch1.xhtml", "ch2.xhtml"), book.chapters.map { it.path })
		// The landmarks nav must not be read as the table of contents; the fragment is ignored
		assertEquals(listOf("The Beginning", "The End"), book.chapters.map { it.title })
	}

	@Test
	fun epub2WithNcxAndCoverMeta() {
		val book = parse("epub2_ncx")
		assertEquals("Old Style Book", book.title)
		assertEquals(listOf("Carol Classic"), book.authors)
		assertEquals("fr", book.language)
		assertNull(book.description)
		assertEquals("images/cover.png", book.coverPath)
		assertEquals(listOf("part1.html", "part2.html"), book.chapters.map { it.path })
		assertEquals(listOf("Premier", "Second"), book.chapters.map { it.title })
	}

	@Test
	fun packageInSubfolderResolvesRelativeHrefs() {
		val book = parse("subfolder")
		assertEquals("Nested Book", book.title)
		assertEquals(
			listOf("OEBPS/text/ch1.xhtml", "OEBPS/text/ch 2.xhtml", "OEBPS/text/ch3.xhtml"),
			book.chapters.map { it.path },
		)
		// The nav is in another folder and links with ../ and a percent-encoded space
		assertEquals(listOf("Alpha", "Beta", "Gamma"), book.chapters.map { it.title })
		assertNull(book.coverPath)
		assertEquals("OEBPS/images/art.jpg", book.firstImagePath)
	}

	@Test
	fun nonLinearItemsMissingFilesAndRepeatsAreLeftOut() {
		val book = parse("spine_edge")
		// notes is linear="no", missing.xhtml is not in the book, one idref is unknown, c1 is listed twice
		assertEquals(listOf("ch1.xhtml", "chapter_three.xhtml"), book.chapters.map { it.path })
	}

	@Test
	fun itemMissingFromTocGetsItsFileName() {
		val book = parse("spine_edge")
		assertEquals(listOf("First", "chapter three"), book.chapters.map { it.title })
	}

	@Test
	fun brokenContainerFallsBackToTheOpfInTheBook() {
		val book = parse("broken_container")
		assertEquals("Found Anyway", book.title)
		assertEquals(listOf("book/one.xhtml"), book.chapters.map { it.path })
		assertEquals("one", book.chapters.single().title)
	}

	@Test
	fun noPackageFileAtAllIsNotAnError() {
		assertNull(EpubPackage.parse(MapEntries(emptyMap())))
		val onlyBrokenContainer = MapEntries(mapOf("META-INF/container.xml" to "<<<<".toByteArray()))
		assertNull(EpubPackage.parse(onlyBrokenContainer))
	}

	@Test
	fun garbageOpfIsNotAnError() {
		val entries = MapEntries(
			mapOf(
				"META-INF/container.xml" to "<container><rootfiles><rootfile full-path=\"a.opf\"/></rootfiles></container>"
					.toByteArray(),
				"a.opf" to byteArrayOf(0, 1, 2, 3, -1, -2, 60, 60),
			),
		)
		val book = EpubPackage.parse(entries)
		// Whatever it makes of it, nothing is thrown and there is nothing to read
		assertEquals(0, book?.chapters?.size ?: 0)
	}

	@Test
	fun readsAZipFileOnDisk() {
		val zip = tmp.newFile("book.epub")
		zipDirectory(resourceDir("epub3_nav"), zip)
		val book = ZipFileEntries(zip).use { EpubPackage.parse(it) }
		assertNotNull(book)
		assertEquals("The Test Book", book!!.title)
		assertEquals(2, book.chapters.size)
		assertEquals("cover.jpg", book.coverPath)
	}

	@Test
	fun resolveEntryPath() {
		assertEquals("OEBPS/a.xhtml", EpubPackage.resolveEntryPath("OEBPS", "a.xhtml#x"))
		assertEquals("a.xhtml", EpubPackage.resolveEntryPath("OEBPS", "../a.xhtml"))
		assertEquals("a.xhtml", EpubPackage.resolveEntryPath("OEBPS", "../../../a.xhtml"))
		assertEquals("a b+c.xhtml", EpubPackage.resolveEntryPath("", "a%20b+c.xhtml"))
		assertEquals("x/a.xhtml", EpubPackage.resolveEntryPath("OEBPS", "/x/a.xhtml"))
		assertEquals("a%zz.xhtml", EpubPackage.resolveEntryPath("", "a%zz.xhtml"))
		assertNull(EpubPackage.resolveEntryPath("OEBPS", "https://example.com/a.xhtml"))
		assertNull(EpubPackage.resolveEntryPath("OEBPS", "#only-fragment"))
		assertNull(EpubPackage.resolveEntryPath("OEBPS", ""))
	}

	private fun parse(name: String): EpubPackage {
		val book = EpubPackage.parse(DirectoryEntries(resourceDir(name)))
		assertNotNull("No package in $name", book)
		return book!!
	}

	private fun resourceDir(name: String): File {
		val url = checkNotNull(javaClass.getResource("/epub/$name")) { "Missing fixture $name" }
		return File(url.toURI())
	}

	private fun zipDirectory(dir: File, dest: File) {
		ZipOutputStream(dest.outputStream()).use { out ->
			for (file in dir.walkTopDown().filter { it.isFile }) {
				out.putNextEntry(ZipEntry(file.relativeTo(dir).invariantSeparatorsPath))
				out.write(file.readBytes())
				out.closeEntry()
			}
		}
	}

	private class DirectoryEntries(private val root: File) : EpubEntries {

		override fun read(path: String): ByteArray? = File(root, path).takeIf { it.isFile }?.readBytes()

		override fun paths(): List<String> = root.walkTopDown().filter { it.isFile }
			.map { it.relativeTo(root).invariantSeparatorsPath }.toList()
	}

	private class MapEntries(private val files: Map<String, ByteArray>) : EpubEntries {

		override fun read(path: String): ByteArray? = files[path]

		override fun paths(): List<String> = files.keys.toList()
	}
}
