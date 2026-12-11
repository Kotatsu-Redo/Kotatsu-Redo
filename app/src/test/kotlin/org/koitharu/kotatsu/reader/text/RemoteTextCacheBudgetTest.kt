package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RemoteTextCacheBudgetTest {

	@get:Rule
	val tmp = TemporaryFolder()

	@Test
	fun `storagePercentBudget scales with free plus current cache bytes and preserves headroom`() {
		val gb = 1024L * 1024L * 1024L
		val mb = 1024L * 1024L

		// 10 GB free + 0 cached at 5% = 512 MB
		assertEquals(
			512L * mb,
			RemoteText.storagePercentBudget(freeBytes = 10L * gb, currentCacheBytes = 0L, percent = 5),
		)

		// Stable as cache fills: 9.5 GB free + 0.5 GB cached is still a 10 GB pool -> 512 MB
		assertEquals(
			512L * mb,
			RemoteText.storagePercentBudget(
				freeBytes = 10L * gb - 512L * mb,
				currentCacheBytes = 512L * mb,
				percent = 5,
			),
		)

		// Tight storage: 120 MB free with 100 MB headroom leaves 20 MB cap (vs 20% = 24 MB)
		assertEquals(
			20L * mb,
			RemoteText.storagePercentBudget(freeBytes = 120L * mb, currentCacheBytes = 0L, percent = 20),
		)

		// Very tight storage falls back to minBytes floor
		assertEquals(
			RemoteText.MIN_CACHE_BYTES,
			RemoteText.storagePercentBudget(freeBytes = 50L * mb, currentCacheBytes = 0L, percent = 5),
		)
	}

	@Test
	fun `caches both chapters and images and evicts oldest across both when budget shrinks`() {
		var budget = 10_000L
		val dir = tmp.newFolder("text-cache")
		val cache = RemoteChapterCache(dir) { budget }

		cache.put("ch1", RemoteChapterText("<p>" + "a".repeat(500) + "</p>", "https://example.org/1"))
		File(dir, "ch1").setLastModified(1_000L)

		val imgBytes = ByteArray(500) { 0x5A }
		cache.putImage("img1", "image/webp", imgBytes)
		File(dir, "img_img1").setLastModified(2_000L)

		cache.put("ch2", RemoteChapterText("<p>" + "b".repeat(500) + "</p>", "https://example.org/2"))
		File(dir, "ch2").setLastModified(3_000L)

		// Reading ch1 refreshes its recency, making img1 the oldest
		val ch1 = cache.get("ch1")
		assertNotNull(ch1)
		File(dir, "ch1").setLastModified(4_000L)

		// Shrink budget so only 2 of the 3 entries fit; img1 (oldest at t=2000) must be evicted first
		budget = 1_200L
		cache.trimNow()

		assertNull(cache.getImage("img1"))
		assertNotNull(cache.peek("ch1"))
		assertNotNull(cache.peek("ch2"))

		// Re-add image and verify round-trip bytes + mime
		budget = 10_000L
		cache.putImage("img2", "image/png", imgBytes)
		val loaded = cache.getImage("img2")
		assertNotNull(loaded)
		assertEquals("image/png", loaded!!.mimeType)
		assertArrayEquals(imgBytes, loaded.bytes)
	}

	@Test
	fun `sanitized v3 cache stores one file per chapter and round-trips block lengths`() {
		val dir = tmp.newFolder("text-cache-v3")
		val cache = RemoteChapterCache(dir, maxBytes = 100_000L)
		val sanitized = ChapterHtml.sanitizeAndNumber(
			"<html><body><p>Alpha</p><p>Beta gamma</p></body></html>",
			remotePageUrl = "https://example.org/book/1",
		)
		cache.putSanitized("k1", ChapterHtml.PREP_VERSION, sanitized)
		assertEquals(1, dir.listFiles()?.size)

		val loaded = cache.getSanitized("k1", ChapterHtml.PREP_VERSION)
		assertNotNull(loaded)
		assertEquals("https://example.org/book/1", loaded!!.publicUrl)
		assertArrayEquals(intArrayOf(5, 10), loaded.blockLengths)
		assertEquals(sanitized.html, loaded.html)

		// Peek remains compatible for search without keeping a second raw copy on disk
		val peeked = cache.peek("k1")
		assertNotNull(peeked)
		assertEquals(listOf("Alpha", "Beta gamma"), ChapterHtml.blockTexts(peeked!!.html))

		// Version bump cleanly misses so future sanitizer changes take effect retroactively
		assertNull(cache.getSanitized("k1", ChapterHtml.PREP_VERSION + 1))
	}
}
