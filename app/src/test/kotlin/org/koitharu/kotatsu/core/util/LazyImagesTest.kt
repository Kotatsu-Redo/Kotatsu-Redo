package org.koitharu.kotatsu.core.util

import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.reader.text.ChapterHtml
import org.koitharu.kotatsu.reader.text.OfflineChapterHtml

class LazyImagesTest {

	private val gif = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"

	private fun normalized(body: String) = Jsoup.parse("<html><body>$body</body></html>").also { LazyImages.normalize(it) }

	@Test
	fun `placeholders are recognised`() {
		assertTrue(LazyImages.isPlaceholder(null))
		assertTrue(LazyImages.isPlaceholder("  "))
		assertTrue(LazyImages.isPlaceholder(gif))
		assertTrue(LazyImages.isPlaceholder("data:image/svg+xml;base64," + "A".repeat(600)))
		assertTrue(LazyImages.isPlaceholder("data:image/png;base64,iVBORw0KGgo="))
		assertTrue(LazyImages.isPlaceholder("https://x.example/img/Blank.gif?v=2"))
		assertTrue(LazyImages.isPlaceholder("/static/placeholder.png"))
		assertTrue(LazyImages.isPlaceholder("/a/lazy.jpg"))
		assertTrue(LazyImages.isPlaceholder("/a/loading.svg"))
		assertTrue(LazyImages.isPlaceholder("/a/spacer.gif"))
		assertFalse(LazyImages.isPlaceholder("https://x.example/ch1/page1.jpg"))
		assertFalse(LazyImages.isPlaceholder("data:image/png;base64," + "A".repeat(600)))
		// Only the file name counts, not the folders
		assertFalse(LazyImages.isPlaceholder("https://x.example/lazy/page1.jpg"))
	}

	@Test
	fun `srcset is parsed and the largest picked`() {
		assertEquals("c.jpg", LazyImages.largestFromSrcSet("a.jpg 320w, b.jpg 640w, c.jpg 1280w"))
		assertEquals("a.jpg", LazyImages.largestFromSrcSet("c.jpg 480w, a.jpg 1080w"))
		assertEquals("b.jpg", LazyImages.largestFromSrcSet("a.jpg 1x, b.jpg 2x"))
		assertEquals("only.jpg", LazyImages.largestFromSrcSet("only.jpg"))
		assertNull(LazyImages.largestFromSrcSet(""))
		assertNull(LazyImages.largestFromSrcSet("/x/blank.gif 1x"))
		assertEquals(listOf("a.jpg", "b.jpg"), LazyImages.parseSrcSet("a.jpg 1x,\n b.jpg 2x").map { it.url })
	}

	@Test
	fun `data-src replaces an empty or placeholder src`() {
		val doc = normalized(
			"<img src=\"\" data-src=\"/a.jpg\"><img src=\"$gif\" data-original=\"/b.jpg\">" +
				"<img src=\"/blank.png\" data-lazy-src=\"/c.jpg\"><img data-url=\"/d.jpg\"><img data-lazy=\"/e.jpg\">",
		)
		assertEquals(listOf("/a.jpg", "/b.jpg", "/c.jpg", "/d.jpg", "/e.jpg"), doc.select("img").map { it.attr("src") })
		assertTrue(doc.select("img").none { it.attributes().any { a -> a.key.startsWith("data-") } })
	}

	@Test
	fun `a real src is kept`() {
		val doc = normalized("<img src=\"/real.jpg\" data-src=\"/other.jpg\">")
		assertEquals("/real.jpg", doc.selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `data-srcset becomes srcset and feeds src`() {
		val doc = normalized("<img src=\"$gif\" data-srcset=\"/s.jpg 400w, /l.jpg 900w\">")
		val img = doc.selectFirst("img")!!
		assertEquals("/l.jpg", img.attr("src"))
		assertEquals("/s.jpg 400w, /l.jpg 900w", img.attr("srcset"))
	}

	@Test
	fun `a picture element gives the address when the img has none`() {
		val doc = normalized(
			"<picture><source data-srcset=\"/s.webp 400w, /l.webp 800w\"><img src=\"$gif\"></picture>",
		)
		assertEquals("/l.webp", doc.selectFirst("img")!!.attr("src"))
		assertEquals("/s.webp 400w, /l.webp 800w", doc.selectFirst("source")!!.attr("srcset"))
	}

	@Test
	fun `a noscript picture next to a lazy one is dropped`() {
		val doc = normalized("<img class=\"lazy\" src=\"$gif\" data-src=\"/a.jpg\"><noscript><img src=\"/a.jpg\"></noscript>")
		assertEquals(1, doc.select("img").size)
		assertEquals("/a.jpg", doc.selectFirst("img")!!.attr("src"))
		assertTrue(doc.select("noscript").isEmpty())
	}

	@Test
	fun `a lone noscript picture takes the place of the noscript`() {
		val doc = normalized("<div><noscript><img src=\"/a.jpg\" alt=\"x\"></noscript></div>")
		assertEquals("/a.jpg", doc.selectFirst("div > img")!!.attr("src"))
		assertTrue(doc.select("noscript").isEmpty())
	}

	@Test
	fun `a noscript without pictures is left alone`() {
		val doc = normalized("<noscript><p>Enable scripts</p></noscript>")
		assertEquals(1, doc.select("noscript").size)
	}

	@Test
	fun `a remote chapter is read with the real picture`() {
		val prepared = ChapterHtml.prepare(
			"<html><body><p>x</p><img src=\"$gif\" data-src=\"/imgs/1.jpg\"></body></html>",
			nonce = "n",
			remotePageUrl = "https://site.example/novel/1/",
		)
		val img = Jsoup.parse(prepared.html).selectFirst("img")!!
		assertEquals("https://site.example/imgs/1.jpg", img.attr("src"))
	}

	@Test
	fun `a book chapter is not touched`() {
		val prepared = ChapterHtml.prepare("<html><body><p>x</p><img src=\"$gif\" data-src=\"a.jpg\"></body></html>", nonce = "n")
		assertEquals(gif, Jsoup.parse(prepared.html).selectFirst("img")!!.attr("src"))
	}

	@Test
	fun `a javascript address moved into src is still removed`() {
		val prepared = ChapterHtml.prepare(
			"<html><body><p>x</p><img data-src=\"javascript:alert(1)\"></body></html>",
			nonce = "n",
			remotePageUrl = "https://site.example/",
		)
		assertFalse(Jsoup.parse(prepared.html).selectFirst("img")!!.hasAttr("src"))
	}

	@Test
	fun `a download fetches the real picture`() {
		val fetched = ArrayList<String>()
		val html = runBlocking {
			OfflineChapterHtml.build(
				"<html><body><img src=\"$gif\" data-srcset=\"/s.jpg 300w, /l.jpg 900w\">" +
					"<img src=\"\" data-src=\"/two.jpg\"></body></html>",
				"https://site.example/n/1",
			) { url ->
				fetched += url
				OfflineChapterHtml.Image("image/jpeg", byteArrayOf(1, 2, 3))
			}
		}
		assertEquals(listOf("https://site.example/l.jpg", "https://site.example/two.jpg"), fetched)
		val doc = Jsoup.parse(html)
		assertTrue(doc.select("img").all { it.attr("src").startsWith("data:image/jpeg;base64,") })
		assertTrue(doc.select("[srcset]").isEmpty())
	}
}
