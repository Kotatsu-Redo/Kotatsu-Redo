package org.koitharu.kotatsu.local.data.input.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfAddressTest {

	private fun File.normalized() = path.replace('\\', '/').removePrefix("/")

	@Test
	fun roundTrip() {
		for (name in listOf("book.pdf", "my book #1 (2024).pdf", "日本語 café.pdf", "100% a+b&c.pdf")) {
			val file = File("storage", name).absoluteFile
			val address = PdfAddress.build(file, 12)
			assertTrue(address, address.startsWith("pdf://"))
			assertEquals(1, address.count { it == '#' })
			val (parsed, page) = PdfAddress.parse(address)!!
			assertEquals(12, page)
			assertEquals(file.normalized(), parsed.normalized())
		}
	}

	@Test
	fun coverIsPageZero() {
		assertTrue(PdfAddress.build(File("a.pdf").absoluteFile, null).endsWith("#0"))
	}

	@Test
	fun pageAddressesDiffer() {
		val file = File("a.pdf").absoluteFile
		assertFalse(PdfAddress.build(file, 1) == PdfAddress.build(file, 2))
	}

	@Test
	fun otherAddressesAreNotPdf() {
		assertFalse(PdfAddress.isPdfAddress("file:///a/b.pdf"))
		assertFalse(PdfAddress.isPdfAddress("file+zip:///a/b.cbz#1.jpg"))
		assertFalse(PdfAddress.isPdfAddress("https://x/a.pdf"))
		assertNull(PdfAddress.parse("file:///a/b.pdf"))
		assertNull(PdfAddress.parse("pdf:///a/b.pdf"))
		assertNull(PdfAddress.parse("pdf:///a/b.pdf#x"))
		assertNull(PdfAddress.parse("pdf:///a/b.pdf#-1"))
		assertNull(PdfAddress.parse("pdf:///a/%zz.pdf#1"))
	}

	@Test
	fun renderSizeIsTwiceThePointWidth() {
		assertEquals(1190 to 1684, PdfRenderSize.compute(595, 842))
	}

	@Test
	fun renderSizeIsCappedInWidth() {
		val (w, h) = PdfRenderSize.compute(1500, 2000)
		assertEquals(PdfRenderSize.MAX_WIDTH, w)
		assertEquals(2667, h)
	}

	@Test
	fun renderSizeIsCappedInPixels() {
		val (w, h) = PdfRenderSize.compute(595, 6000)
		assertTrue(w.toLong() * h <= PdfRenderSize.MAX_PIXELS)
		// The page keeps its shape
		assertEquals(6000.0 / 595, h.toDouble() / w, 0.05)
	}

	@Test
	fun targetWidthIsUsedAndStaysInTheCap() {
		assertEquals(300 to 425, PdfRenderSize.compute(595, 842, 300))
		assertEquals(PdfRenderSize.MAX_WIDTH, PdfRenderSize.compute(595, 842, 5000).first)
	}

	@Test
	fun degeneratePagesStillGetAnImage() {
		val (w, h) = PdfRenderSize.compute(0, 0)
		assertTrue(w >= 1 && h >= 1)
		val (w2, h2) = PdfRenderSize.compute(1, 100000)
		assertTrue(w2 >= 1 && h2 >= 1)
	}
}
