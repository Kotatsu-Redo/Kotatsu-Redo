package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.encoding.Base64

/** What reaches the text reader from a novel source, and what the page may ask for in return. */
class RemoteTextTest {

	private fun b64(text: String, charset: java.nio.charset.Charset = Charsets.UTF_8) =
		Base64.encode(text.toByteArray(charset))

	// ---- data addresses

	@Test
	fun decodesBase64() {
		val url = "data:text/html;charset=utf-8;base64,${b64("<p>Hello</p>")}"
		assertEquals("<p>Hello</p>", RemoteText.decodeDataUrl(url))
	}

	@Test
	fun decodesPercentEncoded() {
		assertEquals("<p>a b & c</p>", RemoteText.decodeDataUrl("data:text/html,%3Cp%3Ea%20b%20%26%20c%3C%2Fp%3E"))
	}

	@Test
	fun plusIsKeptInPercentEncodedText() {
		assertEquals("1+1", RemoteText.decodeDataUrl("data:text/plain,1+1"))
	}

	@Test
	fun readsTheCharsetOfTheAddress() {
		val latin = "data:text/html;charset=iso-8859-1;base64,${b64("café", Charsets.ISO_8859_1)}"
		assertEquals("café", RemoteText.decodeDataUrl(latin))
		assertEquals("é", RemoteText.decodeDataUrl("data:text/html;charset=ISO-8859-1,%E9"))
	}

	@Test
	fun utf8IsTheDefaultAndTheFallback() {
		val text = "Été à l'âme, naïve œuvre — « voilà »"
		assertEquals(text, RemoteText.decodeDataUrl("data:text/html;base64,${b64(text)}"))
		assertEquals(text, RemoteText.decodeDataUrl("data:text/html;charset=no-such-charset;base64,${b64(text)}"))
		assertEquals("é", RemoteText.decodeDataUrl("data:text/html,%C3%A9"))
	}

	@Test
	fun nonAsciiFrenchSurvivesBothEncodings() {
		val text = "<p>« Je ne sais pas, ça dépend », dit-elle. Le cœur d'où émane l'âme.</p>"
		assertEquals(text, RemoteText.decodeDataUrl("data:text/html;charset=utf-8;base64,${b64(text)}"))
		val encoded = text.toByteArray().joinToString("") { "%%%02X".format(it) }
		assertEquals(text, RemoteText.decodeDataUrl("data:text/html;charset=utf-8,$encoded"))
	}

	@Test
	fun byteOrderMarkAndLineWrapsAreIgnored() {
		val wrapped = b64("﻿<p>x</p>").chunked(4).joinToString("\n")
		assertEquals("<p>x</p>", RemoteText.decodeDataUrl("data:text/html;base64,$wrapped"))
	}

	@Test
	fun malformedAddressesGiveNull() {
		assertNull(RemoteText.decodeDataUrl(""))
		assertNull(RemoteText.decodeDataUrl("data:text/html;base64")) // no comma
		assertNull(RemoteText.decodeDataUrl("data:text/html;base64,A")) // not a whole base64 group
		assertNull(RemoteText.decodeDataUrl("not a url"))
		assertNull(RemoteText.decodeDataUrl("https://example.org/chapter/1"))
	}

	@Test
	fun imageAddressesAreNotText() {
		assertNull(RemoteText.decodeDataUrl("data:image/png;base64,iVBORw0KGgo="))
		assertNull(RemoteText.decodeDataUrl("https://cdn.example.org/page1.jpg"))
	}

	@Test
	fun brokenPercentEscapesAreKeptAsTheyAre() {
		assertEquals("100%", RemoteText.decodeDataUrl("data:text/plain,100%"))
		assertEquals("a%zzb", RemoteText.decodeDataUrl("data:text/plain,a%zzb"))
	}

	// ---- links

	private val base = "https://example.org/novel/a-tale/chapter-3"

	@Test
	fun relativeAddressesBecomeAbsolute() {
		assertEquals("https://example.org/novel/a-tale/img/1.png", RemoteText.absolutize(base, "img/1.png"))
		assertEquals("https://example.org/img/1.png", RemoteText.absolutize(base, "/img/1.png"))
		assertEquals("https://example.org/novel/img/1.png", RemoteText.absolutize(base, "../img/1.png"))
		assertEquals("https://cdn.example.org/1.png", RemoteText.absolutize(base, "//cdn.example.org/1.png"))
		assertEquals("https://example.org/novel/a-tale/a%20b.png", RemoteText.absolutize(base, "a b.png"))
	}

	@Test
	fun absoluteAndSpecialAddressesAreLeftAlone() {
		assertEquals("https://other.org/1.png", RemoteText.absolutize(base, "https://other.org/1.png"))
		assertEquals("data:image/png;base64,AAAA", RemoteText.absolutize(base, "data:image/png;base64,AAAA"))
		assertEquals("mailto:a@b.c", RemoteText.absolutize(base, "mailto:a@b.c"))
		assertEquals("#note1", RemoteText.absolutize(base, "#note1"))
		assertEquals("", RemoteText.absolutize(base, ""))
	}

	@Test
	fun anUnusableBaseLeavesTheAddress() {
		assertEquals("img/1.png", RemoteText.absolutize("not a base", "img/1.png"))
		assertEquals("img/1.png", RemoteText.absolutize("/relative/base", "img/1.png"))
	}

	@Test
	fun srcSetKeepsItsDescriptors() {
		assertEquals(
			"https://example.org/novel/a-tale/a.png 1x, https://example.org/b.png 2x",
			RemoteText.absolutizeSrcSet(base, "a.png 1x, /b.png 2x"),
		)
	}

	@Test
	fun preparedChapterPointsAtTheSite() {
		val prepared = ChapterHtml.prepare(
			"<html><body><p>Hi <a href=\"chapter-4\">next</a> <a href=\"#n1\">note</a></p>" +
				"<img src=\"/img/1.png\"><img src=\"https://cdn.example.org/2.png\"></body></html>",
			nonce = "abc",
			remotePageUrl = base,
		)
		val doc = Jsoup.parse(prepared.html)
		assertEquals("https://example.org/novel/a-tale/chapter-4", doc.select("a").first()!!.attr("href"))
		assertEquals("#n1", doc.select("a").last()!!.attr("href"))
		assertEquals(
			listOf("https://example.org/img/1.png", "https://cdn.example.org/2.png"),
			doc.select("img").map { it.attr("src") },
		)
		assertTrue(prepared.blockCount >= 1)
	}

	@Test
	fun remotePolicyLetsPicturesInAndLocalOneDoesNot() {
		val remote = ChapterHtml.contentSecurityPolicy("n", isRemote = true)
		val local = ChapterHtml.contentSecurityPolicy("n")
		assertTrue(remote.contains("img-src https: http: data:"))
		// The reader's own font comes from the book's address, and that is the only thing there the policy allows
		assertTrue(remote.contains("font-src https://book.invalid data:"))
		assertFalse(remote.contains("img-src https://book.invalid"))
		assertFalse(remote.contains("style-src https://book.invalid"))
		assertEquals(1, remote.split("book.invalid").size - 1)
		assertFalse(local.contains("img-src https: "))
		assertTrue(remote.contains("default-src 'none'"))
		assertTrue(remote.contains("script-src 'nonce-n'"))
		val doc = Jsoup.parse(ChapterHtml.prepare("<p>x</p>", nonce = "n", remotePageUrl = base).html)
		assertEquals(remote, doc.select("meta[http-equiv=Content-Security-Policy]").attr("content"))
	}

	// ---- which requests the page may make

	@Test
	fun onlyPlainGetsOfWebAddressesAreFetched() {
		assertTrue(RemoteText.isRemoteFetchAllowed("https://cdn.example.org/1.png", "GET"))
		assertTrue(RemoteText.isRemoteFetchAllowed("http://cdn.example.org/1.png", "get"))
		assertFalse(RemoteText.isRemoteFetchAllowed("https://cdn.example.org/1.png", "POST"))
		assertFalse(RemoteText.isRemoteFetchAllowed("https://cdn.example.org/1.png", "HEAD"))
		assertFalse(RemoteText.isRemoteFetchAllowed("ftp://cdn.example.org/1.png", "GET"))
		assertFalse(RemoteText.isRemoteFetchAllowed("file:///sdcard/1.png", "GET"))
		assertFalse(RemoteText.isRemoteFetchAllowed("javascript:alert(1)", "GET"))
		assertFalse(RemoteText.isRemoteFetchAllowed("relative/1.png", "GET"))
		assertFalse(RemoteText.isRemoteFetchAllowed("https://book.invalid/remote/x.png", "GET"))
		assertFalse(RemoteText.isRemoteFetchAllowed("https://BOOK.invalid/x.png", "GET"))
		assertFalse(RemoteText.isRemoteFetchAllowed("", "GET"))
	}

	@Test
	fun onlyPicturesAreHandedBack() {
		assertTrue(RemoteText.isImageContentType("image/png"))
		assertTrue(RemoteText.isImageContentType("image/jpeg; charset=binary"))
		assertTrue(RemoteText.isImageContentType("IMAGE/WEBP"))
		assertTrue(RemoteText.isImageContentType("image/svg+xml"))
		assertFalse(RemoteText.isImageContentType("text/css"))
		assertFalse(RemoteText.isImageContentType("text/html; charset=utf-8"))
		assertFalse(RemoteText.isImageContentType("application/javascript"))
		assertFalse(RemoteText.isImageContentType("font/woff2"))
		assertFalse(RemoteText.isImageContentType("application/octet-stream"))
		assertFalse(RemoteText.isImageContentType("image/"))
		assertFalse(RemoteText.isImageContentType(null))
		assertFalse(RemoteText.isImageContentType(""))
	}

	// ---- cache

	@Test
	fun cacheKeyIsStableAndTellsChaptersApart() {
		val key = RemoteText.cacheKey("SOURCE", "/chapter/1")
		assertEquals(key, RemoteText.cacheKey("SOURCE", "/chapter/1"))
		assertEquals(64, key.length)
		assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
		assertNotEquals(key, RemoteText.cacheKey("SOURCE", "/chapter/2"))
		assertNotEquals(key, RemoteText.cacheKey("OTHER", "/chapter/1"))
		// The two parts cannot run into each other
		assertNotEquals(RemoteText.cacheKey("AB", "C"), RemoteText.cacheKey("A", "BC"))
	}

	private fun entry(name: String, size: Long, modified: Long) = RemoteText.CacheEntry(name, size, modified)

	@Test
	fun nothingIsEvictedUnderTheCap() {
		assertEquals(emptyList<String>(), RemoteText.entriesToEvict(listOf(entry("a", 10, 1), entry("b", 10, 2)), 20))
		assertEquals(emptyList<String>(), RemoteText.entriesToEvict(emptyList(), 0))
	}

	@Test
	fun theOldestGoFirstUntilItFits() {
		val entries = listOf(entry("new", 10, 30), entry("old", 10, 10), entry("mid", 10, 20), entry("newest", 10, 40))
		assertEquals(listOf("old"), RemoteText.entriesToEvict(entries, 30))
		assertEquals(listOf("old", "mid"), RemoteText.entriesToEvict(entries, 20))
	}

	@Test
	fun theNewestSurvivesEvenWhenTooBig() {
		val entries = listOf(entry("old", 10, 1), entry("huge", 100, 2))
		assertEquals(listOf("old"), RemoteText.entriesToEvict(entries, 50))
	}

	@Test
	fun sizesDecideHowManyAreDropped() {
		val entries = listOf(entry("a", 5, 1), entry("b", 50, 2), entry("c", 5, 3))
		assertEquals(listOf("a", "b"), RemoteText.entriesToEvict(entries, 9))
	}

	@Test
	fun cacheStoresAndEvictsOnDisk() {
		val dir = java.nio.file.Files.createTempDirectory("kr-text-cache").toFile()
		try {
			val cache = RemoteChapterCache(dir, maxBytes = 400)
			val html = "x".repeat(150)
			fun text(n: Int) = RemoteChapterText(html, "https://site.example/chapter/$n")
			cache.put("a", text(3))
			cache.put("b", text(4))
			dir.resolve("a").setLastModified(1_000)
			dir.resolve("b").setLastModified(2_000)
			assertEquals(text(4), cache.get("b"))
			// "a" is now the oldest; the third chapter pushes the total over the cap
			dir.resolve("b").setLastModified(3_000)
			cache.put("c", text(5))
			assertNull(cache.get("a"))
			assertEquals(text(4), cache.get("b"))
			assertEquals(text(5), cache.get("c"))
			assertNull(cache.get("missing"))
		} finally {
			dir.deleteRecursively()
		}
	}

	@Test
	fun peekDoesNotTouchTheTimeOfUse() {
		val dir = java.nio.file.Files.createTempDirectory("kr-text-cache").toFile()
		try {
			val cache = RemoteChapterCache(dir)
			val chapter = RemoteChapterText("<p>a</p>", "https://x.example/a")
			cache.put("a", chapter)
			dir.resolve("a").setLastModified(1_000)
			assertEquals(chapter, cache.peek("a"))
			assertEquals(1_000L, dir.resolve("a").lastModified())
			assertEquals(chapter, cache.get("a"))
			assertTrue(dir.resolve("a").lastModified() > 1_000L)
			assertNull(cache.peek("missing"))
		} finally {
			dir.deleteRecursively()
		}
	}

	@Test
	fun chaptersCachedPreparedByAnOlderVersionAreDropped() {
		val dir = java.nio.file.Files.createTempDirectory("kr-text-cache").toFile()
		try {
			// The old format: block count, then the prepared page with that version's policy
			dir.resolve("old").writeText("12\n<html><head><meta http-equiv=\"Content-Security-Policy\"></head></html>")
			val cache = RemoteChapterCache(dir)
			assertNull(cache.get("old"))
			assertFalse(dir.resolve("old").exists())
			// An address with a line break would split the header; it is kept on one line
			cache.put("new", RemoteChapterText("<p>a\nb</p>", "https://x.example/a\nb"))
			assertEquals(RemoteChapterText("<p>a\nb</p>", "https://x.example/a b"), cache.get("new"))
		} finally {
			dir.deleteRecursively()
		}
	}
}
