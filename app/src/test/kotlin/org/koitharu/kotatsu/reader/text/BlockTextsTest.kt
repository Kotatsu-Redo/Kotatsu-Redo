package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The texts search works on must be those of the blocks the page numbers, or a result would open at the wrong place. */
class BlockTextsTest {

	private fun page(body: String) =
		"<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>$body</body></html>"

	/** The block texts as the prepared page has them: the text of each numbered element, in number order. */
	private fun fromPrepared(html: String): List<String> {
		val prepared = ChapterHtml.prepare(html, nonce = "n")
		val doc = Jsoup.parse(prepared.html)
		doc.select("script").remove()
		val numbered = doc.select("[data-kr-b]").sortedBy { it.attr("data-kr-b").toInt() }
		assertEquals(prepared.blockCount, numbered.size)
		return numbered.map { it.wholeText() }
	}

	@Test
	fun `texts are those of the numbered blocks`() {
		val html = page(
			"<h1>Title &amp; more</h1><p>One <em>two</em> <a href=\"#x\">three</a>.</p><div>Loose <b>text</b></div>" +
				"<ul><li>a</li><li>b <span>c</span></li></ul><script>var a = 1;</script><p>caf&eacute; end</p>",
		)
		assertEquals(fromPrepared(html), ChapterHtml.blockTexts(html))
	}

	@Test
	fun `block numbers agree with the numbering of the page`() {
		val html = page("<p>a</p><div><p>b</p></div><section>c</section><hr/><table><tr><td>d</td></tr></table>")
		val texts = ChapterHtml.blockTexts(html)
		assertEquals(ChapterHtml.prepare(html, nonce = "n").blockCount, texts.size)
		assertEquals(listOf("a", "b", "c", "", "d"), texts)
	}

	@Test
	fun `a line break adds no character`() {
		val html = page("<p>one<br/>two</p>")
		assertEquals(listOf("onetwo"), ChapterHtml.blockTexts(html))
	}

	@Test
	fun `what the cleaning removes is not in the text`() {
		val html = page("<p>safe<script>alert(1)</script><button>go</button><input/> text</p>")
		assertEquals(listOf("safe text"), ChapterHtml.blockTexts(html))
	}

	@Test
	fun `a page without blocks is one block holding the body`() {
		val html = page("just words<br/>and more")
		val texts = ChapterHtml.blockTexts(html)
		assertEquals(1, texts.size)
		assertTrue(texts[0].contains("just words"))
		assertEquals(1, ChapterHtml.prepare(html, nonce = "n").blockCount)
	}

	@Test
	fun `a noscript is no block and hides nothing`() {
		val html = page(
			"<p>a</p><noscript><p>only without scripts</p></noscript><p>b</p>" +
				"<noscript><style></noscript><meta http-equiv=\"refresh\" content=\"0;url=https://evil.example\"/><p>c</p>",
		)
		val texts = ChapterHtml.blockTexts(html)
		val prepared = ChapterHtml.prepare(html, nonce = "n")
		assertEquals(prepared.blockCount, texts.size)
		assertEquals(fromPrepared(html), texts)
		assertTrue(texts.none { it.contains("only without scripts") })
		assertFalse(prepared.html.contains("noscript"))
		assertFalse(prepared.html.contains("evil.example"))
	}

	@Test
	fun `line breaks are single characters as in the browser`() {
		val html = "<html><head></head><body><p>one\r\ntwo\rthree\nfour</p><p>five</p></body></html>"
		val texts = ChapterHtml.blockTexts(html)
		assertEquals(listOf("one\ntwo\nthree\nfour", "five"), texts)
		assertEquals(fromPrepared(html), texts)
	}
}
