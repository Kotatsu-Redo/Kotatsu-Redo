package org.koitharu.kotatsu.local.data.importer.txt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChaptersTest {

	@Test
	fun headingsInSeveralLanguages() {
		val headings = listOf(
			"Chapter 12", "CHAPTER XII: The Title", "chapter one", "Chapitre 3", "Capítulo 4", "Kapitel 5", "Глава 6",
			"Part 2", "Prologue", "Epilogue", "Épilogue", "第十二章 归来", "第3回", "  Chapter 7 - Return  ",
		)
		for (h in headings) {
			assertTrue("expected a heading: $h", TextChapters.isHeading(h))
		}
	}

	@Test
	fun ordinaryLinesAreNotHeadings() {
		val lines = listOf(
			"", "   ", "He read the chapter again.", "Part of the problem was that", "Part i think so",
			"Chapter 3, which she had loved,", "The prologue was long.", "x".repeat(81), "Chapter 1 " + "x".repeat(80),
		)
		for (l in lines) {
			assertFalse("not a heading: $l", TextChapters.isHeading(l))
		}
	}

	@Test
	fun splitsAtHeadings() {
		val text = "Chapter 1\n\nIt began.\n\nIt went on.\n\nChapter 2\n\nIt ended.\n"
		val chapters = TextChapters.split(text, "Book")
		assertEquals(listOf("Chapter 1", "Chapter 2"), chapters.map { it.title })
		assertEquals(listOf("It began.", "It went on."), chapters[0].paragraphs)
		assertEquals(listOf("It ended."), chapters[1].paragraphs)
		assertTrue(chapters.all { it.showHeading })
	}

	@Test
	fun textBeforeTheFirstHeadingIsAChapterOnlyIfNotBlank() {
		val with = TextChapters.split("A note.\n\nChapter 1\n\nA\n\nChapter 2\n\nB", "Book")
		assertEquals(listOf("Book", "Chapter 1", "Chapter 2"), with.map { it.title })
		assertFalse(with[0].showHeading)
		val without = TextChapters.split("\n\n  \nChapter 1\n\nA\n\nChapter 2\n\nB", "Book")
		assertEquals(listOf("Chapter 1", "Chapter 2"), without.map { it.title })
	}

	@Test
	fun nonEnglishHeadingsSplit() {
		val text = "第一章 开始\n\n他来了。\n\n第二章 结束\n\n他走了。"
		val chapters = TextChapters.split(text, "Book")
		assertEquals(listOf("第一章 开始", "第二章 结束"), chapters.map { it.title })
	}

	@Test
	fun oneHeadingIsNotEnoughToSplit() {
		val chapters = TextChapters.split("Chapter 1\n\nOnly one.\n\nMore text.", "Book")
		assertEquals(1, chapters.size)
		assertEquals("Book", chapters[0].title)
		// The lone heading stays in the text
		assertEquals(listOf("Chapter 1", "Only one.", "More text."), chapters[0].paragraphs)
	}

	@Test
	fun longTextWithoutHeadingsIsCutIntoParts() {
		val paragraph = "word ".repeat(200).trim() // about 1000 characters
		val text = List(120) { paragraph }.joinToString("\n\n")
		val chapters = TextChapters.split(text, "Book")
		assertTrue(chapters.size >= 2)
		assertEquals((1..chapters.size).map { "Part $it" }, chapters.map { it.title })
		assertEquals(120, chapters.sumOf { it.paragraphs.size })
		for (c in chapters.dropLast(1)) {
			val size = c.paragraphs.sumOf { it.length }
			assertTrue(size <= TextChapters.PART_SIZE && size > TextChapters.PART_SIZE - 2000)
		}
	}

	@Test
	fun withoutBlankLinesEveryLineIsAParagraph() {
		val chapters = TextChapters.split("one\ntwo\r\nthree", "Book")
		assertEquals(listOf("one", "two", "three"), chapters.single().paragraphs)
	}

	@Test
	fun withBlankLinesWrappedLinesJoinIntoOneParagraph() {
		val chapters = TextChapters.split("first line\nsecond line\n\nnext", "Book")
		assertEquals(listOf("first line second line", "next"), chapters.single().paragraphs)
	}

	@Test
	fun headingsInAFileWithoutBlankLines() {
		val chapters = TextChapters.split("Chapter 1\nA\nB\nChapter 2\nC", "Book")
		assertEquals(listOf("Chapter 1", "Chapter 2"), chapters.map { it.title })
		assertEquals(listOf("A", "B"), chapters[0].paragraphs)
	}
}
