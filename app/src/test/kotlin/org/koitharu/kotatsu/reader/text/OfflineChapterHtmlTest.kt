package org.koitharu.kotatsu.reader.text

import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.io.encoding.Base64

/** What a chapter of a novel becomes when it is stored: self-contained, with its pictures inside. */
class OfflineChapterHtmlTest {

	private val base = "https://novels.example/series/one/chapter-1"
	private val png = byteArrayOf(1, 2, 3, 4)

	private fun build(
		body: String,
		fetch: suspend (String) -> OfflineChapterHtml.Image? = { null },
	): org.jsoup.nodes.Document = Jsoup.parse(
		runBlocking { OfflineChapterHtml.build("<html><head></head><body>$body</body></html>", base, fetch) },
	)

	@Test
	fun `links and pictures are made absolute`() {
		val doc = build("<p><a href=\"/series/two\">next</a><img src=\"img/a.png\"></p>")
		assertEquals("https://novels.example/series/two", doc.selectFirst("a")!!.attr("href"))
		assertEquals("https://novels.example/series/one/img/a.png", doc.selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `pictures are inlined as data addresses`() {
		val doc = build("<img src=\"/a.png\">") { OfflineChapterHtml.Image("image/png", png) }
		assertEquals("data:image/png;base64," + Base64.encode(png), doc.selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `a picture shown twice is fetched once`() {
		val fetched = ArrayList<String>()
		val doc = build("<img src=\"/a.png\"><p>x</p><img src=\"/a.png\"><img src=\"/b.png\">") { url ->
			fetched += url
			OfflineChapterHtml.Image("image/png", png)
		}
		assertEquals(listOf("https://novels.example/a.png", "https://novels.example/b.png"), fetched)
		assertTrue(doc.select("img").all { it.attr("src").startsWith("data:image/png;base64,") })
	}

	@Test
	fun `pictures past the chapter budget stay on the web`() {
		val big = ByteArray(9 * 1024 * 1024)
		val doc = build("<img src=\"/a.png\"><img src=\"/b.png\"><img src=\"/c.png\">") {
			OfflineChapterHtml.Image("image/png", big)
		}
		val sources = doc.select("img").map { it.attr("src") }
		// 9 + 9 fit in the budget of 24 MB, a third 9 would not
		assertTrue(sources[0].startsWith("data:image/png;base64,"))
		assertTrue(sources[1].startsWith("data:image/png;base64,"))
		assertEquals("https://novels.example/c.png", sources[2])
	}

	@Test
	fun `a picture that cannot be had keeps its address`() {
		val doc = build("<img src=\"/a.png\">") { null }
		assertEquals("https://novels.example/a.png", doc.selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `a file that is not a picture is not inlined`() {
		val doc = build("<img src=\"/a.png\">") { OfflineChapterHtml.Image("text/html; charset=utf-8", png) }
		assertEquals("https://novels.example/a.png", doc.selectFirst("img")!!.attr("src"))
		val missingType = build("<img src=\"/a.png\">") { OfflineChapterHtml.Image(null, png) }
		assertEquals("https://novels.example/a.png", missingType.selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `a picture over the limit is not inlined`() {
		val big = ByteArray((OfflineChapterHtml.MAX_IMAGE_BYTES + 1).toInt())
		val doc = build("<img src=\"/a.png\">") { OfflineChapterHtml.Image("image/png", big) }
		assertEquals("https://novels.example/a.png", doc.selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `a network failure is not swallowed`() {
		var thrown: IOException? = null
		try {
			build("<img src=\"/a.png\">") { throw IOException("offline") }
		} catch (e: IOException) {
			thrown = e
		}
		assertEquals("offline", thrown?.message)
	}

	@Test
	fun `srcset and picture sources are removed`() {
		val doc = build(
			"<picture><source srcset=\"/big.png 2x\" type=\"image/png\"><img src=\"/a.png\" srcset=\"/a2.png 2x\"></picture>",
		) { OfflineChapterHtml.Image("image/png", png) }
		assertTrue(doc.select("source").isEmpty())
		assertTrue(doc.select("[srcset]").isEmpty())
		assertTrue(doc.selectFirst("img")!!.attr("src").startsWith("data:image/png"))
	}

	@Test
	fun `active elements are removed`() {
		val doc = build(
			"<p>text</p><script>alert(1)</script><iframe src=\"/x\"></iframe><object data=\"/x\"></object>" +
				"<embed src=\"/x\"><form action=\"/x\"><input name=\"a\"></form>",
		)
		assertTrue(doc.select("script, iframe, object, embed, form").isEmpty())
		assertEquals("text", doc.body().text())
	}

	@Test
	fun `data pictures and anchors are left as they are`() {
		val doc = build("<img src=\"data:image/gif;base64,AAAA\"><a href=\"#note\">n</a>") { error("not fetched") }
		assertEquals("data:image/gif;base64,AAAA", doc.selectFirst("img")!!.attr("src"))
		assertEquals("#note", doc.selectFirst("a")!!.attr("href"))
	}
}
