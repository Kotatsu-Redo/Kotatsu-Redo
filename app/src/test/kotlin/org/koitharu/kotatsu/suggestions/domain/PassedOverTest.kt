package org.koitharu.kotatsu.suggestions.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.suggestions.data.OpenEvent
import org.koitharu.kotatsu.suggestions.data.ShownEvent
import org.koitharu.kotatsu.suggestions.data.ShownItem
import org.koitharu.kotatsu.suggestions.data.SuggestionLogEvent
import org.koitharu.kotatsu.suggestions.data.SuggestionSurface
import java.time.ZoneOffset

class PassedOverTest {

	private val zone = ZoneOffset.UTC
	private val day = 24L * 60 * 60 * 1000
	private val now = 100 * day + 12 * 60 * 60 * 1000

	/** [daysAgo] counted from today, [hour] of that day. */
	private fun at(daysAgo: Int, hour: Int = 9) = (100L - daysAgo) * day + hour * 60 * 60 * 1000

	private fun shown(daysAgo: Int, vararg ids: Long, hour: Int = 9, surface: String = SuggestionSurface.FOR_YOU) =
		ShownEvent(at(daysAgo, hour), surface, ids.mapIndexed { pos, id -> ShownItem(id, "t$id", pos) })

	private fun opened(daysAgo: Int, id: Long, hour: Int = 10, surface: String = SuggestionSurface.SUGGESTIONS) =
		OpenEvent(at(daysAgo, hour), surface, id, "t$id")

	private fun count(vararg events: SuggestionLogEvent) = PassedOver.daysByTitle(events.toList(), now, zone)

	@Test
	fun `each day a title was shown counts once`() {
		val result = count(shown(5, 1L, 2L), shown(5, 1L, hour = 20), shown(3, 1L), shown(1, 1L))
		assertEquals(3, result[1L])
		assertEquals(1, result[2L])
	}

	@Test
	fun `an open resets the count`() {
		val result = count(shown(9, 1L), shown(8, 1L), shown(7, 1L), opened(6, 1L), shown(4, 1L), shown(2, 1L))
		assertEquals(2, result[1L])
	}

	@Test
	fun `an open on any surface resets it`() {
		val result = count(shown(9, 1L), shown(8, 1L), opened(7, 1L, surface = SuggestionSurface.NOTIFICATION))
		assertNull(result[1L])
	}

	@Test
	fun `being shown again later the same day as an open counts`() {
		val result = count(shown(2, 1L, hour = 8), opened(2, 1L, hour = 10), shown(2, 1L, hour = 18))
		assertEquals(1, result[1L])
	}

	@Test
	fun `an open of another title changes nothing`() {
		val result = count(shown(4, 1L), shown(3, 1L), opened(2, 2L))
		assertEquals(2, result[1L])
	}

	@Test
	fun `only the last thirty days count`() {
		val result = count(shown(30, 1L), shown(29, 1L), shown(0, 1L), shown(45, 1L))
		assertEquals(2, result[1L])
	}

	@Test
	fun `an open from before the window still resets`() {
		val result = count(opened(40, 1L), shown(10, 1L), shown(41, 1L))
		assertEquals(1, result[1L])
	}

	@Test
	fun `other surfaces are not the row`() {
		val result = count(shown(3, 1L, surface = SuggestionSurface.SUGGESTIONS), shown(2, 1L, surface = "elsewhere"))
		assertNull(result[1L])
	}
}
