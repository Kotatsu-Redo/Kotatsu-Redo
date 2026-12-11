package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterLinkMatcherTest {

	private val matcher = ChapterLinkMatcher(
		listOf(
			1L to "https://novels.example/book/42/chapter-1",
			2L to "https://novels.example/book/42/chapter-2/",
			3L to "http://Novels.Example:80/read?id=7&p=3",
			4L to "https://novels.example/book/42/%E7%AC%AC%E4%B8%80%E7%AB%A0",
			5L to "/relative/is/not/an/address",
		),
	)

	@Test
	fun `the same address leads to its chapter`() {
		assertEquals(ChapterLinkMatcher.Match(1L, null), matcher.find("https://novels.example/book/42/chapter-1"))
	}

	@Test
	fun `http and https are alike`() {
		assertEquals(1L, matcher.find("http://novels.example/book/42/chapter-1")?.chapterId)
		assertEquals(3L, matcher.find("https://novels.example/read?id=7&p=3")?.chapterId)
	}

	@Test
	fun `a trailing slash does not matter, either way`() {
		assertEquals(1L, matcher.find("https://novels.example/book/42/chapter-1/")?.chapterId)
		assertEquals(2L, matcher.find("https://novels.example/book/42/chapter-2")?.chapterId)
	}

	@Test
	fun `the fragment is the place to go to, not part of the address`() {
		val match = matcher.find("https://novels.example/book/42/chapter-2/#note-3")
		assertEquals(ChapterLinkMatcher.Match(2L, "note-3"), match)
		assertNull(matcher.find("https://novels.example/book/42/chapter-2#")!!.fragment)
	}

	@Test
	fun `the name of the host is not case sensitive, the path is`() {
		assertEquals(1L, matcher.find("https://NOVELS.example/book/42/chapter-1")?.chapterId)
		assertNull(matcher.find("https://novels.example/book/42/Chapter-1"))
	}

	@Test
	fun `escapes and dots in the path are undone`() {
		assertEquals(4L, matcher.find("https://novels.example/book/42/第一章")?.chapterId)
		assertEquals(1L, matcher.find("https://novels.example/book/42/x/../chapter-1")?.chapterId)
		assertEquals(1L, matcher.find("https://novels.example/./book/42/chapter-1")?.chapterId)
	}

	@Test
	fun `the query is part of the address`() {
		assertNull(matcher.find("https://novels.example/read?id=7&p=4"))
		assertNull(matcher.find("https://novels.example/read"))
	}

	@Test
	fun `other places stay outside`() {
		assertNull(matcher.find("https://other.example/book/42/chapter-1"))
		assertNull(matcher.find("https://novels.example/book/43/chapter-1"))
		assertNull(matcher.find("mailto:me@novels.example"))
		assertNull(matcher.find("https://book.invalid/ch1.xhtml"))
		assertNull(matcher.find("#note"))
		assertNull(matcher.find(""))
		assertNull(matcher.find("ftp://novels.example/book/42/chapter-1"))
	}

	@Test
	fun `a chapter with an address that is no address is left out`() {
		assertTrue(ChapterLinkMatcher(listOf(1L to "relative", 2L to "")).isEmpty)
		assertEquals(1L, matcher.find("https://novels.example/book/42/chapter-1")?.chapterId)
	}

	@Test
	fun `of two chapters with one address the first is found`() {
		val twice = ChapterLinkMatcher(listOf(9L to "https://a.example/x", 8L to "http://a.example/x/"))
		assertEquals(9L, twice.find("https://a.example/x")?.chapterId)
	}

	@Test
	fun `a plus is a plus`() {
		val m = ChapterLinkMatcher(listOf(1L to "https://a.example/a+b", 2L to "https://a.example/a%20b"))
		assertEquals(1L, m.find("https://a.example/a+b")?.chapterId)
		assertEquals(2L, m.find("https://a.example/a b")?.chapterId)
	}
}
