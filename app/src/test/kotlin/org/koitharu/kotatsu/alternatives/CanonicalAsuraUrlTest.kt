package org.koitharu.kotatsu.alternatives

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.alternatives.domain.canonicalAsuraUrl

class CanonicalAsuraUrlTest {

	@Test
	fun cleanUrlIsKept() {
		assertEquals("/comics/solo-leveling", canonicalAsuraUrl("/comics/solo-leveling"))
	}

	@Test
	fun tokenIsDropped() {
		assertEquals("/comics/solo-leveling", canonicalAsuraUrl("/comics/solo-leveling-00dcbf97"))
	}

	@Test
	fun oldSiteUrls() {
		assertEquals("/comics/nano-machine", canonicalAsuraUrl("/series/nano-machine-a8f1c2b9"))
		assertEquals("/comics/nano-machine", canonicalAsuraUrl("/series/nano-machine-a8f1c2b9/"))
		assertEquals("/comics/nano-machine", canonicalAsuraUrl("https://asuracomic.net/series/nano-machine-a8f1c2b9"))
	}

	@Test
	fun queryAndChapterArePeeledOff() {
		assertEquals("/comics/omniscient-reader", canonicalAsuraUrl("/comics/omniscient-reader-00dcbf97?ref=home"))
		assertEquals("/comics/omniscient-reader", canonicalAsuraUrl("/comics/omniscient-reader-00dcbf97/chapter/12"))
	}

	@Test
	fun onlyAnEightCharacterHexSuffixIsAToken() {
		assertEquals("/comics/tower-of-god-s3", canonicalAsuraUrl("/comics/tower-of-god-s3"))
		assertEquals("/comics/the-greatest-estate", canonicalAsuraUrl("/comics/the-greatest-estate"))
		assertEquals("/comics/x-00DCBF97", canonicalAsuraUrl("/comics/x-00DCBF97"))
	}

	@Test
	fun notASeries() {
		assertNull(canonicalAsuraUrl("/browse"))
		assertNull(canonicalAsuraUrl("/comics/"))
		assertNull(canonicalAsuraUrl("/comics/-00dcbf97"))
	}
}
