package org.koitharu.kotatsu.scrobbling.comick.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ComickHidTest {

	@Test
	fun roundTripsValidComickHids() {
		val samples = listOf("71gMd0vF", "qxilXyaR", "AAAAAAAA", "________", "00-_Az9a")
		for (hid in samples) {
			val encoded = ComickHid.decodeToLong(hid)
			assertEquals(hid, ComickHid.encodeFromLong(encoded))
		}
	}
}
