package org.koitharu.kotatsu.opds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.opds.data.OpdsCatalogue
import org.koitharu.kotatsu.opds.data.OpdsFeed
import org.koitharu.kotatsu.opds.data.OpdsFeedParser
import org.koitharu.kotatsu.opds.data.OpdsFormat
import org.koitharu.kotatsu.opds.data.OpdsParseResult
import org.koitharu.kotatsu.opds.data.bookFileBaseName
import org.koitharu.kotatsu.opds.data.chooseAcquisition
import org.koitharu.kotatsu.opds.data.isInsecureWithPassword
import org.koitharu.kotatsu.opds.data.isValidDownload
import org.koitharu.kotatsu.opds.data.resolveUrl
import org.koitharu.kotatsu.opds.data.uniqueFile
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OpdsFeedParserTest {

	@get:Rule
	val tmp = TemporaryFolder()

	private fun resource(name: String): String {
		return javaClass.classLoader!!.getResourceAsStream("opds/$name")!!.readBytes().toString(Charsets.UTF_8)
	}

	private fun parse(name: String, url: String): OpdsFeed {
		val result = OpdsFeedParser.parseFeed(resource(name), url)
		return (result as OpdsParseResult.Success).feed
	}

	@Test
	fun calibreNavigationFeed() {
		val feed = parse("calibre_nav.xml", "http://127.0.0.1:8080/opds")
		assertEquals("Calibre Library", feed.title)
		assertEquals("http://127.0.0.1:8080/opds/opensearch.xml", feed.searchUrl)
		assertFalse(feed.isSearchTemplate)
		assertNull(feed.nextUrl)
		// The entry that only points at its own document and the mailto one are dropped
		assertEquals(listOf("By Title", "Newest"), feed.entries.map { it.title })
		val byTitle = feed.entries[0]
		assertFalse(byTitle.isBook)
		assertEquals("http://127.0.0.1:8080/opds/navcatalog/title", byTitle.navigationUrl)
		assertEquals("Books sorted by title", byTitle.summary)
		assertEquals("http://127.0.0.1:8080/new?sort=date", feed.entries[1].navigationUrl)
	}

	@Test
	fun calibreAcquisitionFeed() {
		val feed = parse("calibre_acq.xml", "http://127.0.0.1:8080/opds/new")
		assertEquals("http://127.0.0.1:8080/opds/new?offset=25", feed.nextUrl)
		assertTrue(feed.isSearchTemplate)
		assertEquals("http://127.0.0.1:8080/opds/search/{searchTerms}", feed.searchUrl)
		// The paid-only book has no usable acquisition and no folder link, so it is not listed
		assertEquals(2, feed.entries.size)

		val book = feed.entries[0]
		assertTrue(book.isBook)
		assertEquals("Two Authors & a Book", book.title)
		assertEquals(listOf("Ann Writer", "Bob Writer"), book.authors)
		assertEquals("A great story. Second paragraph.", book.summary)
		assertEquals("http://127.0.0.1:8080/get/cover/1", book.coverUrl)
		assertEquals("http://127.0.0.1:8080/get/thumb/1", book.thumbnailUrl)
		assertEquals(3, book.acquisitions.size)
		assertEquals(
			listOf(OpdsFormat.EPUB, OpdsFormat.CBZ, OpdsFormat.PDF),
			book.sortedAcquisitions.map { it.format },
		)
		val epub = chooseAcquisition(book.acquisitions)!!
		assertEquals("http://127.0.0.1:8080/get/EPUB/1.epub", epub.url)
		assertEquals(2048L, epub.length)
		// "../get/..." against /opds/new
		assertEquals(
			"http://127.0.0.1:8080/get/CBZ/1.cbz",
			book.acquisitions.first { it.format == OpdsFormat.CBZ }.url,
		)

		val pdfOnly = feed.entries[1]
		assertEquals("Plain summary", pdfOnly.summary)
		assertNull(chooseAcquisition(pdfOnly.acquisitions))
	}

	@Test
	fun gutenbergFeed() {
		val feed = parse("gutenberg.xml", "https://www.gutenberg.example/ebooks/search.opds/")
		assertEquals("https://www.gutenberg.example/ebooks/search.opds/?start_index=26", feed.nextUrl)
		assertEquals("https://www.gutenberg.example/ebooks.opensearch", feed.searchUrl)
		val book = feed.entries[0]
		assertEquals("Pride and Prejudice", book.title)
		assertEquals(listOf("Austen, Jane"), book.authors)
		assertEquals("https://www.gutenberg.example/cache/epub/1342/pg1342.cover.small.jpg", book.thumbnailUrl)
		assertEquals("https://www.gutenberg.example/cache/epub/1342/pg1342.cover.medium.jpg", book.coverUrl)
		// Open-access links count, and a format the app does not know is kept but never chosen
		assertEquals(2, book.acquisitions.size)
		assertEquals(OpdsFormat.OTHER, book.acquisitions[1].format)
		assertEquals("https://www.gutenberg.example/ebooks/1342.epub3.images", chooseAcquisition(book.acquisitions)?.url)
		val folder = feed.entries[1]
		assertFalse(folder.isBook)
		assertEquals("https://www.gutenberg.example/ebooks/authors/", folder.navigationUrl)
	}

	@Test
	fun openSearchDescriptionAndSearchUrl() {
		val template = OpdsFeedParser.parseOpenSearchTemplate(
			resource("opensearch.xml"),
			"http://127.0.0.1:8080/opds/opensearch.xml",
		)
		assertEquals(
			"http://127.0.0.1:8080/opds/search?query={searchTerms}&start={startIndex?}&count={count?}",
			template,
		)
		val url = OpdsFeedParser.buildSearchUrl(template!!, "war & peace/é")
		assertEquals("http://127.0.0.1:8080/opds/search?query=war%20%26%20peace%2F%C3%A9&start=&count=", url)
	}

	@Test
	fun searchTemplateWithoutOptionalParts() {
		assertEquals(
			"http://h/opds/search/a%20b",
			OpdsFeedParser.buildSearchUrl("http://h/opds/search/{searchTerms}", "a b"),
		)
		assertNull(OpdsFeedParser.parseOpenSearchTemplate("<OpenSearchDescription><Url type=\"text/html\" template=\"/x\"/></OpenSearchDescription>", "http://h/"))
		assertNull(OpdsFeedParser.parseOpenSearchTemplate("not xml at all", "http://h/"))
	}

	@Test
	fun notAFeedGivesAnErrorResult() {
		val html = OpdsFeedParser.parseFeed("<html><body><h1>Login</h1></body></html>", "http://h/opds")
		assertTrue(html is OpdsParseResult.Failure)
		assertEquals(OpdsParseResult.Reason.NOT_A_FEED, (html as OpdsParseResult.Failure).reason)
		assertTrue(OpdsFeedParser.parseFeed("", "http://h/opds") is OpdsParseResult.Failure)
		assertTrue(OpdsFeedParser.parseFeed("{\"metadata\":{}}", "http://h/opds") is OpdsParseResult.Failure)
		assertTrue(OpdsFeedParser.parseFeed("<<<>>> &&& <feed", "http://h/opds") is OpdsParseResult.Failure)
	}

	@Test
	fun truncatedFeedDoesNotThrow() {
		val cut = resource("calibre_acq.xml").substring(0, 900)
		// Whatever it returns, it returns instead of throwing
		assertNotNull(OpdsFeedParser.parseFeed(cut, "http://h/opds"))
		assertNotNull(OpdsFeedParser.parseFeed("\u0000\u0001<feed><entry><title>", "http://h/opds"))
	}

	@Test
	fun externalEntitiesAreNotLoaded() {
		val xml = "<?xml version=\"1.0\"?><!DOCTYPE feed [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" +
			"<feed><title>&x;</title></feed>"
		val result = OpdsFeedParser.parseFeed(xml, "http://h/opds") as OpdsParseResult.Success
		assertFalse(result.feed.title.contains("root:"))
	}

	@Test
	fun urlResolution() {
		val base = "http://127.0.0.1:8080/opds/new?x=1"
		assertEquals("http://127.0.0.1:8080/opds/page2", resolveUrl(base, "page2"))
		assertEquals("http://127.0.0.1:8080/abs", resolveUrl(base, "/abs"))
		assertEquals("http://127.0.0.1:8080/opds/new?offset=2", resolveUrl(base, "?offset=2"))
		assertEquals("https://other.example/a", resolveUrl(base, "https://other.example/a"))
		assertEquals("http://other.example/a", resolveUrl(base, "//other.example/a"))
		assertEquals("http://h/s/{searchTerms}", resolveUrl("http://h/opds", "/s/{searchTerms}"))
		assertNull(resolveUrl(base, "mailto:a@b.c"))
		assertNull(resolveUrl(base, "javascript:alert(1)"))
		assertNull(resolveUrl(base, "file:///etc/passwd"))
		assertNull(resolveUrl(base, ""))
		assertNull(resolveUrl("not a url", "page"))
	}

	@Test
	fun credentialsStayOnTheCataloguesHost() {
		val c = OpdsCatalogue("1", "n", "http://127.0.0.1:8080/opds", "user", "pass")
		assertNotNull(c.authHeaderFor("http://127.0.0.1:8080/get/1.epub"))
		assertNotNull(c.authHeaderFor("http://127.0.0.1:8080/get/1.epub")?.startsWith("Basic "))
		assertNull(c.authHeaderFor("http://127.0.0.1:9090/get/1.epub"))
		assertNull(c.authHeaderFor("https://127.0.0.1:8080/get/1.epub"))
		assertNull(c.authHeaderFor("http://evil.example/get/1.epub"))
		assertNull(c.authHeaderFor("http://127.0.0.1.evil.example:8080/x"))
		assertNull(OpdsCatalogue("2", "n", "http://h/", "", "").authHeaderFor("http://h/x"))
	}

	@Test
	fun plainHttpPasswordIsWarnedAbout() {
		assertTrue(isInsecureWithPassword("http://h/opds", "secret"))
		assertFalse(isInsecureWithPassword("http://h/opds", ""))
		assertFalse(isInsecureWithPassword("https://h/opds", "secret"))
	}

	@Test
	fun fileNames() {
		assertEquals("Moby_Dick_Herman_Melville", bookFileBaseName("Moby Dick", listOf("Herman Melville", "X")))
		assertEquals("Title_only", bookFileBaseName("Title only", emptyList()))
		assertEquals("book", bookFileBaseName("///", emptyList()))
		assertTrue(bookFileBaseName("a".repeat(500), listOf("b")).length <= 100)
		assertFalse(bookFileBaseName("../../etc/passwd", emptyList()).contains("/"))
	}

	@Test
	fun uniqueFileNeverOverwrites() {
		val dir = tmp.newFolder()
		val first = uniqueFile(dir, "Book", "epub")
		assertEquals("Book.epub", first.name)
		first.writeText("x")
		val second = uniqueFile(dir, "Book", "epub")
		assertEquals("Book_2.epub", second.name)
		second.writeText("y")
		assertEquals("Book_3.epub", uniqueFile(dir, "Book", "epub").name)
	}

	@Test
	fun downloadValidation() {
		val epub = zip("a.part", "mimetype" to "application/epub+zip", "META-INF/container.xml" to "<x/>")
		assertTrue(isValidDownload(epub, OpdsFormat.EPUB))
		assertFalse(isValidDownload(zip("b.part", "readme.txt" to "hi"), OpdsFormat.EPUB))
		assertTrue(isValidDownload(zip("c.part", "01.jpg" to "x", "02.PNG" to "y"), OpdsFormat.CBZ))
		assertFalse(isValidDownload(zip("d.part", "readme.txt" to "hi"), OpdsFormat.CBZ))
		val html = tmp.newFile("e.part").apply { writeText("<html>Login</html>") }
		assertFalse(isValidDownload(html, OpdsFormat.EPUB))
		assertFalse(isValidDownload(html, OpdsFormat.CBZ))
		assertFalse(isValidDownload(epub, OpdsFormat.PDF))
	}

	private fun zip(name: String, vararg entries: Pair<String, String>): File {
		val file = File(tmp.root, name)
		ZipOutputStream(file.outputStream()).use { out ->
			for ((entryName, content) in entries) {
				out.putNextEntry(ZipEntry(entryName))
				out.write(content.toByteArray())
				out.closeEntry()
			}
		}
		return file
	}
}
