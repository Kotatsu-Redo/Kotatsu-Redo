package org.koitharu.kotatsu.local.data.input.pdf

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/** What a hostile or broken file may not make the reader do: read without end, or fill the heap of a phone. */
class PdfLimitsTest {

	private fun farAway() = System.nanoTime() + 60_000_000_000L

	private fun deflate(data: ByteArray): ByteArray {
		val deflater = Deflater()
		deflater.setInput(data)
		deflater.finish()
		val out = ByteArrayOutputStream()
		val chunk = ByteArray(8192)
		while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
		deflater.end()
		return out.toByteArray()
	}

	/** The smallest file the reader opens: a catalog and a table of one entry for it. */
	private fun tiny(): ByteArray {
		val head = "%PDF-1.4\n"
		val obj = "1 0 obj\n<< /Type /Catalog >>\nendobj\n"
		val xref = head.length + obj.length
		val text = head + obj + "xref\n0 2\n0000000000 65535 f \n%010d 00000 n \n".format(head.length) +
			"trailer\n<< /Size 2 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n"
		return text.toByteArray(Charsets.ISO_8859_1)
	}

	private fun flate(data: ByteArray) =
		PdfStream(PdfDict(mapOf("Filter" to PdfName("FlateDecode"))), deflate(data))

	@Test
	fun streamUnderTheCapDecodesToExactlyItsBytes() {
		val file = PdfFile(PdfBytes.OfArray(tiny()), farAway())
		val original = ByteArray(300_000) { (it % 251).toByte() }
		assertArrayEquals(original, file.decode(flate(original)))
		assertEquals(0, file.decode(flate(ByteArray(0))).size)
	}

	@Test
	fun inflateBombIsRefused() {
		val file = PdfFile(PdfBytes.OfArray(tiny()), farAway())
		// 40 MB of zeros is a few dozen KB once deflated
		val bomb = flate(ByteArray(40 * 1024 * 1024))
		assertTrue(bomb.data.size < 100_000)
		try {
			file.decode(bomb)
			fail("a stream that inflates past the cap must be refused")
		} catch (e: PdfFormatException) {
			// expected
		}
	}

	@Test
	fun crossReferenceStreamDeclaringHugeCountGivesNoOutline() {
		val pdf = ByteArrayOutputStream()
		fun write(s: String) = pdf.write(s.toByteArray(Charsets.ISO_8859_1))
		write("%PDF-1.5\n")
		val at = pdf.size()
		val data = deflate(ByteArray(64))
		write("1 0 obj\n<< /Type /XRef /Size 15000000 /Index [0 15000000] /W [1 1 1] /Root 1 0 R /Filter /FlateDecode /Length ${data.size} >>\nstream\n")
		pdf.write(data)
		write("\nendstream\nendobj\nstartxref\n$at\n%%EOF\n")
		val bytes = pdf.toByteArray()
		try {
			PdfFile(PdfBytes.OfArray(bytes), farAway())
			fail("a table declaring millions of entries it does not hold must be refused")
		} catch (e: PdfLimitException) {
			// expected
		}
		assertNull(PdfOutlineReader.read(bytes))
	}

	@Test
	fun crossReferenceStreamFullOfEntriesStopsAtTheCap() {
		// 3 million one-byte rows really are in the data: the declared count is not what stops it
		val rows = ByteArray(3_000_000) { 1 }
		val pdf = ByteArrayOutputStream()
		fun write(s: String) = pdf.write(s.toByteArray(Charsets.ISO_8859_1))
		write("%PDF-1.5\n")
		val at = pdf.size()
		val data = deflate(rows)
		write("1 0 obj\n<< /Type /XRef /Size 3000000 /W [0 1 0] /Root 1 0 R /Filter /FlateDecode /Length ${data.size} >>\nstream\n")
		pdf.write(data)
		write("\nendstream\nendobj\nstartxref\n$at\n%%EOF\n")
		assertNull(PdfOutlineReader.read(pdf.toByteArray()))
	}

	@Test
	fun classicTableDeclaringHugeCountGivesNoOutline() {
		val text = "%PDF-1.4\nxref\n0 19000000\n0000000000 65535 f \ntrailer\n<< /Size 2 /Root 1 0 R >>\nstartxref\n9\n%%EOF\n"
		val bytes = text.toByteArray(Charsets.ISO_8859_1)
		try {
			PdfFile(PdfBytes.OfArray(bytes), farAway())
			fail("a table declaring millions of entries must be refused")
		} catch (e: PdfLimitException) {
			// expected
		}
		assertNull(PdfOutlineReader.read(bytes))
	}

	@Test
	fun timeIsCheckedWhileEntriesAreRead() {
		// A deadline already past: the first check inside the entry loop must end it
		val rows = ByteArray(100_000) { 1 }
		val pdf = ByteArrayOutputStream()
		fun write(s: String) = pdf.write(s.toByteArray(Charsets.ISO_8859_1))
		write("%PDF-1.5\n")
		val at = pdf.size()
		write("1 0 obj\n<< /Type /XRef /Size 100000 /W [0 1 0] /Root 1 0 R /Length ${rows.size} >>\nstream\n")
		pdf.write(rows)
		write("\nendstream\nendobj\nstartxref\n$at\n%%EOF\n")
		try {
			PdfFile(PdfBytes.OfArray(pdf.toByteArray()), System.nanoTime() - 1)
			fail("out of time must end the read")
		} catch (e: PdfFormatException) {
			// expected
		}
	}
}
