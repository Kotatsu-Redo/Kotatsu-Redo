package org.koitharu.kotatsu.reader.domain.pace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaceCodecTest {

	@Test
	fun webtoonRoundTrip() {
		val windows = listOf(WebtoonWindow(0.81f, 12L), WebtoonWindow(0.77f, 13L), WebtoonWindow(1.5f, 9_000_000_000L))
		val text = PaceCodec.encodeWebtoon(windows)
		assertTrue(text, text.startsWith("v1;"))
		assertEquals(windows, PaceCodec.decodeWebtoon(text))
	}

	@Test
	fun pagedRoundTrip() {
		val stays = listOf(4.2f, 3.9f, 12.345f)
		assertEquals(stays, PaceCodec.decodePaged(PaceCodec.encodePaged(stays)))
	}

	@Test
	fun emptyRoundTrip() {
		assertEquals(emptyList<WebtoonWindow>(), PaceCodec.decodeWebtoon(PaceCodec.encodeWebtoon(emptyList())))
		assertEquals(emptyList<Float>(), PaceCodec.decodePaged(PaceCodec.encodePaged(emptyList())))
	}

	@Test
	fun longListsKeepTheNewest() {
		val stays = List(200) { it + 1f }
		assertEquals(stays.takeLast(PaceEstimator.MAX_STAYS), PaceCodec.decodePaged(PaceCodec.encodePaged(stays)))
	}

	@Test
	fun corruptAndUnknownTextLoadsAsEmpty() {
		val bad = listOf(
			null, "", "garbage", "v2;0.5@1", "v0;0.5@1", "v1", "V1;0.5@1", "v1;abc@1", "v1;0.5@x",
			"v1;0.5@1,", "v1;,0.5@1", "v1;NaN@1", "v1;Infinity@1", "v1;-0.5@1", "v1;0@1", "v1;0.5@1@2",
			"v1;0.5@1,oops", "\u0000\u0001",
		)
		for (text in bad) {
			assertEquals("webtoon: $text", emptyList<WebtoonWindow>(), PaceCodec.decodeWebtoon(text))
			assertEquals("paged: $text", emptyList<Float>(), PaceCodec.decodePaged(text))
		}
	}

	@Test
	fun webtoonItemsNeedAChapter() {
		assertEquals(emptyList<WebtoonWindow>(), PaceCodec.decodeWebtoon("v1;0.5"))
	}

	@Test
	fun oneBadItemDropsTheWholeString() {
		assertEquals(emptyList<WebtoonWindow>(), PaceCodec.decodeWebtoon("v1;0.5@1,0.6@2,bad"))
		assertEquals(emptyList<Float>(), PaceCodec.decodePaged("v1;1.0,2.0,bad"))
	}
}
