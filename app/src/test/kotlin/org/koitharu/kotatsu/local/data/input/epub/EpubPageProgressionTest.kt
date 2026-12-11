package org.koitharu.kotatsu.local.data.input.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubPageProgressionTest {

	private fun book(spineAttributes: String, language: String = "ja"): EpubPackage {
		val container = """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
			<rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
		val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0">
			<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>T</dc:title><dc:language>$language</dc:language></metadata>
			<manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>
			<spine $spineAttributes><itemref idref="c1"/></spine></package>"""
		val files = mapOf(
			"META-INF/container.xml" to container.toByteArray(),
			"content.opf" to opf.toByteArray(),
			"c1.xhtml" to "<html><body><p>x</p></body></html>".toByteArray(),
		)
		val entries = object : EpubEntries {
			override fun read(path: String): ByteArray? = files[path]
			override fun paths(): List<String> = files.keys.toList()
		}
		val parsed = EpubPackage.parse(entries)
		assertNotNull(parsed)
		return parsed!!
	}

	@Test
	fun `a spine that turns from the right is read as such`() {
		assertTrue(book("page-progression-direction=\"rtl\"").pageProgressionRtl)
		assertTrue(book("page-progression-direction=\" RTL \"").pageProgressionRtl)
	}

	@Test
	fun `other spines are not`() {
		assertFalse(book("page-progression-direction=\"ltr\"").pageProgressionRtl)
		assertFalse(book("page-progression-direction=\"default\"").pageProgressionRtl)
		assertFalse(book("").pageProgressionRtl)
	}

	@Test
	fun `the language is still read`() {
		assertEquals("ja", book("page-progression-direction=\"rtl\"").language)
	}
}
