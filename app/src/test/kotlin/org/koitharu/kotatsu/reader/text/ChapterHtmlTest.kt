package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a book's chapter becomes before it reaches the WebView: safe, numbered into blocks, and ready for the script. */
class ChapterHtmlTest {

	private fun page(body: String, head: String = "") =
		"<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title>$head</head>" +
			"<body>$body</body></html>"

	private fun prepare(body: String, head: String = "") = ChapterHtml.prepare(page(body, head), nonce = "abc123")

	private fun blocks(html: String) = Jsoup.parse(html).select("[data-kr-b]")

	@Test
	fun `scripts and other active elements are removed`() {
		val result = prepare(
			"<p>Hello</p><script>alert(1)</script><iframe src=\"x\"></iframe><object data=\"x\"></object>" +
				"<embed src=\"x\"/><form action=\"x\"><input name=\"a\"/><button>go</button></form>",
			head = "<meta http-equiv=\"refresh\" content=\"0;url=http://evil.example\"/>",
		)
		val doc = Jsoup.parse(result.html)
		// Only our own script is left, the one that carries the nonce
		val scripts = doc.select("script")
		assertEquals(1, scripts.size)
		assertEquals("abc123", scripts[0].attr("nonce"))
		assertFalse(result.html.contains("alert(1)"))
		assertTrue(doc.select("iframe, object, embed, form, input, button").isEmpty())
		assertTrue(doc.select("meta[http-equiv=refresh]").isEmpty())
	}

	@Test
	fun `a noscript is removed with what could hide in it`() {
		val result = prepare(
			"<p>Hello</p><noscript><style></noscript><meta http-equiv=\"refresh\" content=\"0;url=https://evil.example\"/>",
		)
		val doc = Jsoup.parse(result.html)
		assertTrue(doc.select("noscript").isEmpty())
		assertFalse(result.html.contains("evil.example"))
		assertEquals(1, result.blockCount)
	}

	@Test
	fun `a lazy picture is taken from its noscript before it goes`() {
		val result = ChapterHtml.prepare(
			page("<p>x</p><img class=\"lazy\" data-src=\"/a.jpg\"/><noscript><img src=\"/a.jpg\"/></noscript>"),
			nonce = "n",
			remotePageUrl = "https://site.example/c/1",
		)
		val doc = Jsoup.parse(result.html)
		assertTrue(doc.select("noscript").isEmpty())
		assertEquals("https://site.example/a.jpg", doc.select("img").first()?.attr("src"))
	}

	@Test
	fun `event handler attributes are removed`() {
		val result = prepare("<p onclick=\"steal()\" ONMOUSEOVER=\"x()\" class=\"keep\">Text</p><img src=\"a.png\" onerror=\"x()\"/>")
		val doc = Jsoup.parse(result.html)
		val p = doc.selectFirst("p")!!
		assertEquals("keep", p.attr("class"))
		assertFalse(p.hasAttr("onclick"))
		assertFalse(p.hasAttr("onmouseover"))
		assertFalse(doc.selectFirst("img")!!.hasAttr("onerror"))
	}

	@Test
	fun `javascript links are neutralised however they are disguised`() {
		val result = prepare(
			"<p><a href=\"javascript:alert(1)\">a</a><a href=\" JaVa&#x09;Script:alert(1)\">b</a>" +
				"<a href=\"chapter2.xhtml#x\">c</a></p>",
		)
		val links = Jsoup.parse(result.html).select("a")
		assertFalse(links[0].hasAttr("href"))
		assertFalse(links[1].hasAttr("href"))
		assertEquals("chapter2.xhtml#x", links[2].attr("href"))
	}

	@Test
	fun `the book's own stylesheet and style are kept`() {
		val result = prepare(
			"<p>Text</p>",
			head = "<link rel=\"stylesheet\" href=\"../css/book.css\"/><style>p { color: red }</style>",
		)
		val doc = Jsoup.parse(result.html)
		assertEquals("../css/book.css", doc.selectFirst("link[rel=stylesheet]")!!.attr("href"))
		assertTrue(doc.select("style").any { it.data().contains("color: red") })
	}

	@Test
	fun `blocks are numbered in document order`() {
		val result = prepare("<h1>T</h1><p>one</p><p>two</p><ul><li>a</li><li>b</li></ul><hr/>")
		val numbered = blocks(result.html)
		assertEquals(listOf("h1", "p", "p", "li", "li", "hr"), numbered.map { it.tagName() })
		assertEquals((0..5).map { it.toString() }, numbered.map { it.attr("data-kr-b") })
		assertEquals(6, result.blockCount)
	}

	@Test
	fun `nothing inside a numbered block is numbered again`() {
		val result = prepare("<blockquote><p>quoted</p><p>more</p></blockquote><p>after</p>")
		val numbered = blocks(result.html)
		assertEquals(listOf("blockquote", "p"), numbered.map { it.tagName() })
		assertEquals(2, result.blockCount)
		assertEquals("after", numbered[1].text())
	}

	@Test
	fun `a div with its own text counts as a block`() {
		val result = prepare("<div>Just text in a div</div><div><div>nested text</div></div><p>real</p>")
		val numbered = blocks(result.html)
		assertEquals(listOf("div", "div", "p"), numbered.map { it.tagName() })
		// The outer div only wraps another one, so the inner one is the block
		assertEquals("nested text", numbered[1].text())
		assertEquals(3, result.blockCount)
	}

	@Test
	fun `a div that holds blocks is not one itself`() {
		val result = prepare("<section><div>intro text<p>para</p></div></section>")
		val numbered = blocks(result.html)
		assertEquals(listOf("p"), numbered.map { it.tagName() })
	}

	@Test
	fun `an empty body is one block`() {
		val result = prepare("")
		assertEquals(1, result.blockCount)
		val numbered = blocks(result.html)
		assertEquals(1, numbered.size)
		assertEquals("body", numbered[0].tagName())
		assertEquals("0", numbered[0].attr("data-kr-b"))
	}

	@Test
	fun `a body of only pictures is one block`() {
		val result = prepare("<div><img src=\"cover.jpg\"/></div>")
		assertEquals(1, result.blockCount)
		assertEquals("body", blocks(result.html)[0].tagName())
	}

	@Test
	fun `the content security policy and the placeholders are present`() {
		val result = prepare("<p>Hello</p>")
		val doc = Jsoup.parse(result.html)
		val csp = doc.selectFirst("meta[http-equiv=Content-Security-Policy]")
		assertNotNull(csp)
		val policy = csp!!.attr("content")
		assertTrue(policy.contains("default-src 'none'"))
		assertTrue(policy.contains("script-src 'nonce-abc123'"))
		assertTrue(policy.contains("img-src https://book.invalid data:"))
		assertTrue(policy.contains("font-src https://book.invalid data:"))
		assertTrue(policy.contains("style-src https://book.invalid"))
		assertNotNull(doc.selectFirst("style#kr-user"))
		assertTrue(doc.selectFirst("script[nonce=abc123]")!!.data().contains("window.KR"))
		// Ours comes first in the document, so that a book's own policy cannot loosen it
		assertEquals("Content-Security-Policy", doc.head().child(0).attr("http-equiv"))
	}

	@Test
	fun `a book cannot move the base address`() {
		val result = prepare("<p>x</p>", head = "<base href=\"http://evil.example/\"/>")
		assertNull(Jsoup.parse(result.html).selectFirst("base"))
	}

	@Test
	fun `the characters of each block are counted for the time left`() {
		val result = prepare("<p>Hello</p><p>Hi <b>there</b></p><div>Loose text</div>")
		assertEquals(3, result.blockCount)
		assertEquals(listOf(5, 8, 10), result.blockLengths.toList())
		assertEquals(23, result.length)
	}

	@Test
	fun `our own script is no text of the book`() {
		val result = prepare("<p>abc</p>")
		assertEquals(3, result.length)
	}

	@Test
	fun `the lengths agree with what the search sees`() {
		val raw = page("<p>One two</p><h2>Three</h2><ul><li>four</li><li>five</li></ul>")
		val counted = ChapterHtml.prepare(raw, nonce = "n").blockLengths.toList()
		assertEquals(ChapterHtml.blockTexts(raw).map { it.length }, counted)
	}

	@Test
	fun `deeply nested containers with many paragraphs are numbered in linear time`() {
		val sb = StringBuilder("<section><div class=\"book\">")
		repeat(200) { ch ->
			sb.append("<div class=\"ch\"><h2>Chapter $ch</h2>")
			repeat(10) { p -> sb.append("<p>Paragraph $ch-$p text.</p>") }
			sb.append("</div>")
		}
		sb.append("<div>Trailing standalone div</div></div></section>")
		val prepared = prepare(sb.toString())
		// 200 * (1 h2 + 10 p) + 1 trailing leaf div = 2201 blocks
		assertEquals(2201, prepared.blockCount)
		assertEquals(2201, prepared.blockLengths.size)
	}

	@Test
	fun `injectInitialState embeds user css and script-safe init config`() {
		val prepared = prepare("<p>Hello</p>")
		val injected = ChapterHtml.injectInitialState(
			preparedHtml = prepared.html,
			initialCss = "html{background:#1E1E1E !important}",
			inlineInitConfigJson = """{"prevLabel":"Prev</script>","block":12}""",
		)
		val doc = Jsoup.parse(injected)
		assertEquals("html{background:#1E1E1E !important}", doc.selectFirst("style#kr-user")!!.data())
		val scriptData = doc.selectFirst("script[nonce=abc123]")!!.data()
		assertTrue(scriptData.contains("window.KR&&window.KR.init("))
		assertFalse(scriptData.contains("</script>"))
		assertTrue(scriptData.contains("<\\/script>"))
	}
}
