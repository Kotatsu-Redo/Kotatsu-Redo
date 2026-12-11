package org.koitharu.kotatsu.local.data.input.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/** Documents built here, byte by byte, so that every construct the reader handles has one that is known to be right. */
class PdfOutlineTest {

	// --- the documents -------------------------------------------------------------------------------------------

	/** Writes objects and then the table that finds them. [prefix] is an earlier version of the file, to be updated. */
	private class Pdf(prefix: ByteArray? = null) {

		val buf = ByteArrayOutputStream()
		val offsets = LinkedHashMap<Int, Int>()

		init {
			if (prefix != null) buf.write(prefix) else write("%PDF-1.7\n%âãÏÓ\n")
		}

		fun write(s: String) = buf.write(s.toByteArray(Charsets.ISO_8859_1))

		fun obj(num: Int, body: String) {
			offsets[num] = buf.size()
			write("$num 0 obj\n$body\nendobj\n")
		}

		fun stream(num: Int, dict: String, data: ByteArray) {
			offsets[num] = buf.size()
			write("$num 0 obj\n<< $dict /Length ${data.size} >>\nstream\n")
			buf.write(data)
			write("\nendstream\nendobj\n")
		}

		/** The whole table in one subsection, then the trailer. */
		fun finish(size: Int, trailer: String = "/Root 1 0 R"): ByteArray {
			val xref = buf.size()
			write("xref\n0 $size\n")
			for (i in 0 until size) {
				val offset = offsets[i]
				write(if (offset == null) "0000000000 65535 f \n" else "%010d 00000 n \n".format(offset))
			}
			write("trailer\n<< /Size $size $trailer >>\nstartxref\n$xref\n%%EOF\n")
			lastXref = xref
			return buf.toByteArray()
		}

		/** A table of only what was written since, pointing back at the one of the file it extends. */
		fun finishUpdate(size: Int, previous: Int): ByteArray {
			val xref = buf.size()
			write("xref\n")
			for ((num, offset) in offsets) write("$num 1\n" + "%010d 00000 n \n".format(offset))
			write("trailer\n<< /Size $size /Root 1 0 R /Prev $previous >>\nstartxref\n$xref\n%%EOF\n")
			return buf.toByteArray()
		}

		var lastXref = 0
	}

	private val pages = listOf(4, 5, 6, 7)

	/** Catalog, outline root, a page tree of four pages (objects 4 to 7) and the given items, from object 8 on. */
	private fun classic(items: List<String>, catalogExtra: String = "", extra: Pdf.() -> Unit = {}): ByteArray {
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R $catalogExtra >>")
		pdf.obj(2, "<< /Type /Outlines /First 8 0 R /Last ${7 + items.size} 0 R /Count ${items.size} >>")
		pdf.obj(3, "<< /Type /Pages /Kids [${pages.joinToString(" ") { "$it 0 R" }}] /Count 4 >>")
		for (p in pages) pdf.obj(p, "<< /Type /Page /Parent 3 0 R >>")
		items.forEachIndexed { i, body -> pdf.obj(8 + i, body) }
		pdf.extra()
		return pdf.finish(30)
	}

	private fun titles(outline: PdfOutline?) = outline?.entries?.map { it.title to it.page }

	// --- classic tables --------------------------------------------------------------------------------------------

	@Test
	fun classicTableWithExplicitAndActionDestinationsAndNestedEntries() {
		val bytes = classic(
			listOf(
				"<< /Title (Intro) /Next 9 0 R /Dest [5 0 R /XYZ 0 800 0] /First 11 0 R /Last 11 0 R /Count 1 >>",
				"<< /Title (Part Two) /Next 10 0 R /A << /S /GoTo /D [7 0 R /Fit] >> >>",
				"<< /Title <FEFF00430061006600E9> /Dest [6 0 R /Fit] >>",
				"<< /Title (Nested) /Parent 8 0 R /Dest [7 0 R /Fit] >>",
			),
		)
		// Only the first level, in the order of the file; a page is where its object is in the tree
		assertEquals(listOf("Intro" to 1, "Part Two" to 3, "Café" to 2), titles(PdfOutlineReader.read(bytes)))
	}

	@Test
	fun pagesAreNumberedInTreeOrderThroughNestedNodes() {
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R >>")
		pdf.obj(2, "<< /First 8 0 R >>")
		pdf.obj(3, "<< /Type /Pages /Kids [12 0 R 13 0 R] /Count 4 >>")
		pdf.obj(12, "<< /Type /Pages /Parent 3 0 R /Kids [4 0 R 5 0 R] /Count 2 >>")
		pdf.obj(13, "<< /Type /Pages /Parent 3 0 R /Kids [6 0 R 7 0 R] /Count 2 >>")
		for (p in pages) pdf.obj(p, "<< /Type /Page >>")
		pdf.obj(8, "<< /Title (Last) /Next 9 0 R /Dest [7 0 R /Fit] >>")
		pdf.obj(9, "<< /Title (Third) /Dest [6 0 R /Fit] >>")
		assertEquals(listOf("Last" to 3, "Third" to 2), titles(PdfOutlineReader.read(pdf.finish(14))))
	}

	@Test
	fun titlesInPdfDocEncodingAndUtf16() {
		val bytes = classic(
			listOf(
				"""<< /Title (Caf\351 \200 \(x\) \\ \101\
B) /Next 9 0 R /Dest [4 0 R /Fit] >>""",
				"<< /Title <FEFF65E5672C8A9E> /Next 10 0 R /Dest [5 0 R /Fit] >>",
				"<< /Title <EFBBBF4DC3BC6E7A> /Dest [6 0 R /Fit] >>",
			),
		)
		assertEquals(
			listOf("Café • (x) \\ AB" to 0, "日本語" to 1, "Münz" to 2),
			titles(PdfOutlineReader.read(bytes)),
		)
	}

	@Test
	fun documentTitleFromTheInfoDictionary() {
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R >>")
		pdf.obj(2, "<< /First 8 0 R >>")
		pdf.obj(3, "<< /Type /Pages /Kids [4 0 R] >>")
		pdf.obj(4, "<< /Type /Page >>")
		pdf.obj(8, "<< /Title (One) /Dest [4 0 R /Fit] >>")
		pdf.obj(9, "<< /Title <FEFF004D0079002000620075006B> >>")
		val outline = PdfOutlineReader.read(pdf.finish(10, "/Root 1 0 R /Info 9 0 R"))
		assertEquals("My buk", outline?.title)
	}

	@Test
	fun namedDestinationsInTheCatalogAndInANameTree() {
		val bytes = classic(
			listOf(
				"<< /Title (Old) /Next 9 0 R /Dest /Old >>",
				"<< /Title (Alpha) /Next 10 0 R /Dest (alpha) >>",
				"<< /Title (Zeta) /Next 11 0 R /A << /S /GoTo /D (zeta) >> >>",
				"<< /Title (Beta) /Next 12 0 R /Dest (beta) >>",
				"<< /Title (Missing) /Next 13 0 R /Dest (nowhere) >>",
				"<< /Title (Web) /A << /S /URI /URI (http://example.org) >> >>",
			),
			catalogExtra = "/Dests 20 0 R /Names << /Dests 21 0 R >>",
		) {
			obj(20, "<< /Old [5 0 R /Fit] >>")
			obj(21, "<< /Kids [22 0 R 23 0 R] >>")
			obj(22, "<< /Limits [(a) (m)] /Names [(alpha) [6 0 R /Fit] (beta) 24 0 R] >>")
			obj(23, "<< /Limits [(n) (zz)] /Names [(zeta) << /D [7 0 R /Fit] >>] >>")
			obj(24, "[4 0 R /Fit]")
		}
		// Whatever leads nowhere in the file, a missing name or a web address, is not a chapter
		assertEquals(
			listOf("Old" to 1, "Alpha" to 2, "Zeta" to 3, "Beta" to 0),
			titles(PdfOutlineReader.read(bytes)),
		)
	}

	@Test
	fun newerUpdateWinsOverTheOlderOne() {
		val base = classic(listOf("<< /Title (Before) /Next 9 0 R /Dest [4 0 R /Fit] >>", "<< /Title (Kept) /Dest [6 0 R /Fit] >>"))
		val baseXref = String(base, Charsets.ISO_8859_1).substringAfterLast("startxref\n").substringBefore('\n').toInt()
		val update = Pdf(base)
		update.obj(8, "<< /Title (After) /Next 9 0 R /Dest [5 0 R /Fit] >>")
		val bytes = update.finishUpdate(30, baseXref)
		assertEquals(listOf("After" to 1, "Kept" to 2), titles(PdfOutlineReader.read(bytes)))
	}

	// --- cross-reference and object streams ------------------------------------------------------------------------

	private fun deflate(data: ByteArray): ByteArray {
		val deflater = Deflater()
		deflater.setInput(data)
		deflater.finish()
		val out = ByteArrayOutputStream()
		val chunk = ByteArray(1024)
		while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
		deflater.end()
		return out.toByteArray()
	}

	/** The rows of a table, each row's bytes as the difference from the one above: PNG filter 2, which is predictor 12. */
	private fun predictUp(rows: List<ByteArray>): ByteArray {
		val out = ByteArrayOutputStream()
		var previous = ByteArray(rows.first().size)
		for (row in rows) {
			out.write(2)
			for (i in row.indices) out.write(row[i].toInt() - previous[i].toInt())
			previous = row
		}
		return out.toByteArray()
	}

	/**
	 * Everything but the object stream and the table is packed in the object stream (object 11): the catalog, the pages
	 * and the outline. The table (object 12) is a stream too, with a predictor if [predictor] is set.
	 */
	private fun withStreams(predictor: Boolean, xrefFilter: String = "/Filter /FlateDecode"): ByteArray {
		val packed = linkedMapOf(
			1 to "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R >>",
			2 to "<< /Type /Outlines /First 8 0 R /Last 9 0 R >>",
			3 to "<< /Type /Pages /Kids [4 0 R 5 0 R 6 0 R 7 0 R] /Count 4 >>",
			4 to "<< /Type /Page >>",
			5 to "<< /Type /Page >>",
			6 to "<< /Type /Page >>",
			7 to "<< /Type /Page >>",
			8 to "<< /Title (Chapter A) /Next 9 0 R /Dest [6 0 R /Fit] >>",
			9 to "<< /Title (Chapter B) /Dest [7 0 R /Fit] >>",
		)
		var position = 0
		val header = StringBuilder()
		val bodies = StringBuilder()
		for ((num, body) in packed) {
			header.append("$num $position ")
			bodies.append(body).append('\n')
			position += body.length + 1
		}
		val first = header.length
		val pdf = Pdf()
		pdf.stream(
			11,
			"/Type /ObjStm /N ${packed.size} /First $first /Filter /FlateDecode",
			deflate((header.toString() + bodies).toByteArray(Charsets.ISO_8859_1)),
		)
		val xrefOffset = pdf.buf.size()
		fun row(type: Int, f2: Int, f3: Int) = byteArrayOf(
			type.toByte(), (f2 ushr 24).toByte(), (f2 ushr 16).toByte(), (f2 ushr 8).toByte(), f2.toByte(),
			(f3 ushr 8).toByte(), f3.toByte(),
		)
		// Objects 1 to 9 are in the stream, in the order they were packed; 10 is free
		val rows = (0..12).map { num ->
			when (num) {
				0, 10 -> row(0, 0, 0)
				in 1..9 -> row(2, 11, num - 1)
				11 -> row(1, pdf.offsets.getValue(11), 0)
				else -> row(1, xrefOffset, 0)
			}
		}
		val table = if (predictor) {
			predictUp(rows)
		} else {
			rows.fold(ByteArray(0)) { a, b -> a + b }
		}
		val parms = if (predictor) "/DecodeParms << /Predictor 12 /Columns 7 >>" else ""
		val data = if (xrefFilter.isEmpty()) table else deflate(table)
		pdf.offsets[12] = xrefOffset
		pdf.write("12 0 obj\n<< /Type /XRef /Size 13 /W [1 4 2] /Root 1 0 R $xrefFilter $parms /Length ${data.size} >>\nstream\n")
		pdf.buf.write(data)
		pdf.write("\nendstream\nendobj\nstartxref\n$xrefOffset\n%%EOF\n")
		return pdf.buf.toByteArray()
	}

	@Test
	fun crossReferenceStreamAndObjectStream() {
		assertEquals(listOf("Chapter A" to 2, "Chapter B" to 3), titles(PdfOutlineReader.read(withStreams(predictor = false))))
	}

	@Test
	fun crossReferenceStreamWithAPredictor() {
		assertEquals(listOf("Chapter A" to 2, "Chapter B" to 3), titles(PdfOutlineReader.read(withStreams(predictor = true))))
	}

	@Test
	fun otherFiltersMeanNoOutline() {
		assertNull(PdfOutlineReader.read(withStreams(predictor = false, xrefFilter = "/Filter /LZWDecode")))
		assertNull(PdfOutlineReader.read(withStreams(predictor = false, xrefFilter = "/Filter [/ASCII85Decode /FlateDecode]")))
	}

	// --- what is not read ---------------------------------------------------------------------------------------------

	@Test
	fun encryptedDocumentHasNoOutline() {
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R >>")
		pdf.obj(2, "<< /First 8 0 R >>")
		pdf.obj(3, "<< /Type /Pages /Kids [4 0 R] >>")
		pdf.obj(4, "<< /Type /Page >>")
		pdf.obj(8, "<< /Title (One) /Dest [4 0 R /Fit] >>")
		pdf.obj(9, "<< /Filter /Standard /V 1 /R 2 >>")
		assertNull(PdfOutlineReader.read(pdf.finish(10, "/Root 1 0 R /Encrypt 9 0 R")))
	}

	@Test
	fun brokenFilesGiveNothingAndNeverThrow() {
		assertNull(PdfOutlineReader.read(ByteArray(0)))
		assertNull(PdfOutlineReader.read("%PDF-1.4\n".toByteArray()))
		assertNull(PdfOutlineReader.read(ByteArray(5000) { (it * 31).toByte() }))
		val good = classic(listOf("<< /Title (A) /Dest [4 0 R /Fit] >>"))
		assertNotNull(PdfOutlineReader.read(good))
		// Cut anywhere: whatever is left either still reads or does not, but nothing throws
		for (cut in 0 until good.size step 7) PdfOutlineReader.read(good.copyOf(cut))
		// The table points to nowhere
		val text = String(good, Charsets.ISO_8859_1)
		val moved = text.replace(Regex("startxref\\n\\d+"), "startxref\n999999")
		assertNull(PdfOutlineReader.read(moved.toByteArray(Charsets.ISO_8859_1)))
		// And into the middle of an object
		val middle = text.replace(Regex("startxref\\n\\d+"), "startxref\n40")
		assertNull(PdfOutlineReader.read(middle.toByteArray(Charsets.ISO_8859_1)))
	}

	@Test
	fun damagedObjectsInsideAGoodFileAreSkippedOrGiveNothing() {
		val bytes = classic(
			listOf(
				"<< /Title (Bad /Dest [4 0 R /Fit] >>", // never closes
			),
		)
		assertNull(PdfOutlineReader.read(bytes))
	}

	@Test
	fun loopsEndInsteadOfHanging() {
		// Siblings that point to themselves
		val siblings = classic(listOf("<< /Title (Loop) /Next 8 0 R /Dest [4 0 R /Fit] >>"))
		assertEquals(listOf("Loop" to 0), titles(PdfOutlineReader.read(siblings)))
		// A page tree that contains itself finds no page
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R >>")
		pdf.obj(2, "<< /First 8 0 R >>")
		pdf.obj(3, "<< /Type /Pages /Kids [3 0 R] >>")
		pdf.obj(8, "<< /Title (Gone) /Dest [4 0 R /Fit] >>")
		assertNull(PdfOutlineReader.read(pdf.finish(9)))
		// Tables that continue in themselves
		val table = Pdf()
		table.obj(1, "<< /Type /Catalog >>")
		val bytes = table.finish(2).toString(Charsets.ISO_8859_1).replace("/Root 1 0 R >>", "/Root 1 0 R /Prev ${table.lastXref} >>")
		assertNull(PdfOutlineReader.read(bytes.toByteArray(Charsets.ISO_8859_1)))
		// A destination name that leads to a dictionary that leads back to the name
		val names = classic(
			listOf("<< /Title (Round) /Dest /a >>"),
			catalogExtra = "/Dests 20 0 R",
		) {
			obj(20, "<< /a << /D /a >> >>")
		}
		assertNull(PdfOutlineReader.read(names))
	}

	@Test
	fun aStreamWhoseLengthIsItselfDoesNotRecurse() {
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R /Outlines 2 0 R >>")
		pdf.obj(2, "<< /First 8 0 R >>")
		pdf.offsets[3] = pdf.buf.size()
		pdf.write("3 0 obj\n<< /Type /Pages /Length 3 0 R >>\nstream\nabc\nendstream\nendobj\n")
		pdf.obj(8, "<< /Title (X) /Dest [4 0 R /Fit] >>")
		assertNull(PdfOutlineReader.read(pdf.finish(9)))
	}

	@Test
	fun noOutlineAtAll() {
		val pdf = Pdf()
		pdf.obj(1, "<< /Type /Catalog /Pages 3 0 R >>")
		pdf.obj(3, "<< /Type /Pages /Kids [4 0 R] >>")
		pdf.obj(4, "<< /Type /Page >>")
		assertNull(PdfOutlineReader.read(pdf.finish(5)))
	}

	// --- chapters ---------------------------------------------------------------------------------------------------

	private fun entry(title: String, page: Int) = PdfOutlineEntry(title, page)

	@Test
	fun chaptersRunFromTheirPageToTheOneBeforeTheNext() {
		val chapters = PdfChapters.of(listOf(entry("A", 2), entry("B", 5), entry("C", 8)), 10, "Start")
		assertEquals(
			listOf(
				PdfChapterRange("Start", 0, 1),
				PdfChapterRange("A", 2, 4),
				PdfChapterRange("B", 5, 7),
				PdfChapterRange("C", 8, 9),
			),
			chapters,
		)
	}

	@Test
	fun noChapterBeforeAnEntryOnTheFirstPage() {
		val chapters = PdfChapters.of(listOf(entry("A", 0), entry("B", 3)), 6, "Start")
		assertEquals(listOf(PdfChapterRange("A", 0, 2), PdfChapterRange("B", 3, 5)), chapters)
	}

	@Test
	fun entriesAreSortedAndOnesOnTheSamePageMerged() {
		val chapters = PdfChapters.of(
			listOf(entry("Late", 7), entry("First", 3), entry("Same page", 3), entry("Off the end", 40), entry("Before", -1)),
			9,
			"Start",
		)
		assertEquals(
			listOf(PdfChapterRange("Start", 0, 2), PdfChapterRange("First", 3, 6), PdfChapterRange("Late", 7, 8)),
			chapters,
		)
	}

	@Test
	fun anOutlineThatDoesNotSplitTheDocumentChangesNothing() {
		// One chapter is what it always was, and keeps its place in the reader's history
		assertNull(PdfChapters.of(listOf(entry("Only", 0)), 12, "Start"))
		assertNull(PdfChapters.of(emptyList(), 12, "Start"))
		assertNull(PdfChapters.of(listOf(entry("A", 2)), 0, "Start"))
		assertNull(PdfChapters.of(listOf(entry("Gone", 30)), 12, "Start"))
	}

	@Test
	fun aChapterWithoutATitleHasNone() {
		val chapters = PdfChapters.of(listOf(entry("", 0), entry("B", 2)), 4, "Start")!!
		assertNull(chapters[0].title)
	}

	@Test
	fun chapterAddressesHoldTheirPages() {
		assertEquals("4-9", PdfChapters.formatRange(4, 9))
		assertEquals(4..9, PdfChapters.parseRange("4-9", 20))
		assertEquals(4..9, PdfChapters.parseRange("4-9", 10))
		assertEquals(4..9, PdfChapters.parseRange("4-90", 10)) // the file got shorter
		assertNull(PdfChapters.parseRange(null, 10))
		assertNull(PdfChapters.parseRange("", 10))
		assertNull(PdfChapters.parseRange("12-14", 10))
		assertNull(PdfChapters.parseRange("9-4", 10))
		assertNull(PdfChapters.parseRange("x-4", 10))
		assertNull(PdfChapters.parseRange("3", 10))
	}

	// --- text -------------------------------------------------------------------------------------------------------

	@Test
	fun textStrings() {
		assertEquals("Café", PdfText.decode(byteArrayOf(0x43, 0x61, 0x66, 0xE9.toByte())))
		assertEquals("€5", PdfText.decode(byteArrayOf(0xA0.toByte(), 0x35)))
		assertEquals("a–b", PdfText.decode(byteArrayOf(0x61, 0x85.toByte(), 0x62)))
		assertEquals("日", PdfText.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x65, 0xE5.toByte())))
		assertEquals("日", PdfText.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xE5.toByte(), 0x65)))
		assertEquals("a b", PdfText.decode("a\r\n  b".toByteArray()))
		assertEquals("", PdfText.decode(ByteArray(0)))
	}

	// --- cache ------------------------------------------------------------------------------------------------------

	@Test
	fun cacheParsesOncePerVersionOfAFile() {
		val file = java.io.File.createTempFile("outline", ".pdf")
		try {
			file.writeBytes(ByteArray(10))
			var parsed = 0
			val parse = { _: java.io.File ->
				parsed++
				PdfOutline("t", listOf(PdfOutlineEntry("x", 1)))
			}
			val first = PdfOutlineCache.get(file, parse)
			val second = PdfOutlineCache.get(file, parse)
			assertEquals(1, parsed)
			assertEquals(first, second)
			// Another version of the same file is parsed again
			file.writeBytes(ByteArray(20))
			PdfOutlineCache.get(file, parse)
			assertEquals(2, parsed)
			// A file found to have no outline is not read again either
			val empty = java.io.File.createTempFile("outline", ".pdf")
			try {
				var attempts = 0
				val none = { _: java.io.File ->
					attempts++
					null
				}
				PdfOutlineCache.get(empty, none)
				PdfOutlineCache.get(empty, none)
				assertEquals(1, attempts)
			} finally {
				empty.delete()
			}
		} finally {
			file.delete()
		}
	}
}
