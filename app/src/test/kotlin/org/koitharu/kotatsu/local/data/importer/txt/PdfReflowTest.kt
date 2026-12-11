package org.koitharu.kotatsu.local.data.importer.txt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.local.data.importer.txt.PdfReflow.Line
import org.koitharu.kotatsu.local.data.input.epub.EpubPackage
import org.koitharu.kotatsu.local.data.input.epub.ZipFileEntries
import org.koitharu.kotatsu.local.data.input.pdf.PdfChapterRange

class PdfReflowTest {

	@get:Rule
	val tmp = TemporaryFolder()

	private fun page(vararg lines: String) = lines.map { Line(it) }

	private fun reflow(vararg pages: List<Line>) = PdfReflow.paragraphs(pages.toList())

	@Test
	fun linesOfAParagraphAreJoinedWithASpace() {
		val result = reflow(page("The quick brown fox jumps", "over the lazy dog and", "keeps running."))
		assertEquals(listOf(listOf("The quick brown fox jumps over the lazy dog and keeps running.")), result)
	}

	@Test
	fun blankLineStartsAParagraph() {
		val result = reflow(page("One line", "continues here.", "", "Second one."))
		assertEquals(listOf(listOf("One line continues here.", "Second one.")), result)
	}

	@Test
	fun wordCutByAHyphenIsMadeWhole() {
		val result = reflow(page("This is some informa-", "tion about it,", "and a soft hy­", "phen too."))
		assertEquals(listOf(listOf("This is some information about it, and a soft hyphen too.")), result)
	}

	@Test
	fun hyphenBeforeACapitalOrADashIsKept() {
		val result = reflow(page("Say hello to Jean-", "Paul and then -", "leave quickly -", "now"))
		assertEquals(listOf(listOf("Say hello to Jean-Paul and then - leave quickly - now")), result)
	}

	@Test
	fun shortLineEndingAStatementEndsTheParagraph() {
		val long = "x".repeat(60)
		val lines = page(
			"$long one", "$long two", "$long three", "$long four.",
			"Short end.", "Next paragraph starts " + "x".repeat(40), "$long more", "$long and so on",
		)
		val result = reflow(lines)[0]
		assertEquals(2, result.size)
		assertTrue(result[0].endsWith("Short end."))
		assertTrue(result[1].startsWith("Next paragraph"))
	}

	@Test
	fun shortLineWithoutTerminalPunctuationDoesNotEndIt() {
		val long = "x".repeat(60)
		val result = reflow(page("$long a", "$long b", "$long c", "$long d", "$long e", "short", "tail of it", "$long f"))[0]
		assertEquals(1, result.size)
	}

	@Test
	fun largeVerticalGapStartsAParagraph() {
		val lines = listOf(
			Line("A line of text", 0f, 10f),
			Line("another line", 12f, 22f),
			Line("after a gap", 40f, 50f),
			Line("and more", 52f, 62f),
		)
		assertEquals(
			listOf(listOf("A line of text another line", "after a gap and more")),
			PdfReflow.paragraphs(listOf(lines)),
		)
	}

	@Test
	fun paragraphGoesOnOverAPageBreak() {
		val result = reflow(page("A sentence that is not", "finished"), page("on this page.", "", "Next."))
		assertEquals(listOf(listOf("A sentence that is not finished on this page."), listOf("Next.")), result)
	}

	@Test
	fun pageNumbersAreDropped() {
		val result = reflow(page("12", "Some text here.", "More text there."), page("Words on two.", "13"))
		assertEquals(listOf("Some text here. More text there. Words on two."), result.flatten())
	}

	@Test
	fun emptyPagesGiveNoParagraphs() {
		assertEquals(listOf(emptyList<String>(), listOf("x")), reflow(page("", " "), page("x")))
	}

	@Test
	fun chaptersGroupPagesInTens() {
		val paragraphs = (1..23).map { listOf("p$it") }
		val chapters = PdfTextBook.chapters(paragraphs, { a, b -> "Pages $a-$b" }, { "Page $it" })
		assertEquals(listOf("Pages 1-10", "Pages 11-20", "Pages 21-23"), chapters.map { it.title })
		val single = PdfTextBook.chapters((1..11).map { listOf("p$it") }, { a, b -> "Pages $a-$b" }, { "Page $it" })
		assertEquals(listOf("Pages 1-10", "Page 11"), single.map { it.title })
		// A stretch without text is not a chapter
		val gap = PdfTextBook.chapters(
			List(10) { emptyList<String>() } + listOf(listOf("x")),
			{ a, b -> "$a-$b" },
			{ "P$it" },
		)
		assertEquals(listOf("P11"), gap.map { it.title })
	}

	// What a device gave for a real PDF: one piece per page, lines joined by CRLF, no bounds and no blank line between paragraphs
	private val devicePage = listOf(
		"Page 1",
		"This is the first line of a paragraph on page 1 that goes on",
		"and continues on the next line until it ends here.",
		"A second paragraph with a hyphen-",
		"ated word across two lines.",
	)

	@Test
	fun headingAndParagraphsOfTextOnlyPage() {
		// Split the way the extractor does: on the CRLF the system puts between lines
		val pageText = devicePage.joinToString("\r\n")
		val lines = pageText.split("\r\n").map { Line(it) }
		assertEquals(
			listOf(
				"Page 1",
				"This is the first line of a paragraph on page 1 that goes on and continues on the next line until it ends here.",
				"A second paragraph with a hyphenated word across two lines.",
			),
			PdfReflow.paragraphs(listOf(lines))[0],
		)
	}

	@Test
	fun usualLengthIsOfTheWholeDocumentNotOfThePage() {
		// The second page alone is all short lines, but the book's lines are long
		val long = "word ".repeat(14).trim()
		val first = (1..8).map { Line("$long $it") }
		val second = listOf(Line("Heading"), Line("Text that starts here and goes on"), Line("to its end."))
		val result = PdfReflow.paragraphs(listOf(first, second))
		assertEquals("Heading", result[1][0])
		assertEquals("Text that starts here and goes on to its end.", result[1][1])
	}

	@Test
	fun shortLineWithoutPunctuationBeforeLowercaseIsNotAHeading() {
		val pageLines = listOf("x".repeat(50) + " a", "x".repeat(50) + " b", "short bit", "continues here.", "Next")
		val result = PdfReflow.paragraphs(listOf(pageLines.map { Line(it) }))[0]
		assertTrue(result[0].contains("short bit continues here."))
	}

	@Test
	fun chaptersFollowTheOutlineWhenThereIsOne() {
		val paragraphs = (1..6).map { listOf("p$it") }
		val ranges = listOf(PdfChapterRange("Start", 0, 1), PdfChapterRange("One", 2, 2), PdfChapterRange(null, 3, 5))
		val chapters = PdfTextBook.chapters(paragraphs, { a, b -> "Pages $a-$b" }, { "Page $it" }, ranges)
		assertEquals(listOf("Start", "One", "Pages 4-6"), chapters.map { it.title })
		assertEquals(listOf("p4", "p5", "p6"), chapters[2].paragraphs)
	}

	@Test
	fun copyTitleCarriesTheSuffix() {
		assertEquals("My Book (texte)", PdfTextBook.copyTitle("My Book.pdf", "texte"))
	}

	@Test
	fun copyIsWrittenNextToThePdfAndNeverReplacesOne() {
		val dir = tmp.newFolder("lib")
		val pages = listOf(page("Hello there."), page("Second page."))
		val first = PdfTextBook.write("My Book.pdf", pages, dir, { a, b -> "Pages $a-$b" }, { "Page $it" })
		val second = PdfTextBook.write("My Book.pdf", pages, dir, { a, b -> "Pages $a-$b" }, { "Page $it" })
		assertEquals("My Book (text).epub", first.name)
		assertEquals("My Book (text)_1.epub", second.name)
		assertEquals(setOf("My Book (text).epub", "My Book (text)_1.epub"), dir.list()!!.toSet())
		val book = ZipFileEntries(first).use { EpubPackage.parse(it) }!!
		assertEquals("My Book (text)", book.title)
		assertEquals(listOf("Pages 1-2"), book.chapters.map { it.title })
	}

	@Test
	fun scannedPdfWritesNothing() {
		val dir = tmp.newFolder("scan")
		val failed = runCatching {
			PdfTextBook.write("scan.pdf", listOf(page(""), page("  ")), dir, { a, b -> "$a-$b" }, { "$it" })
		}.exceptionOrNull()
		assertTrue(failed is NoTextLayerException)
		assertEquals(0, dir.list()!!.size)
	}
}
