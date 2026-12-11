package org.koitharu.kotatsu.suggestions.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.suggestions.domain.HistoryFact
import org.koitharu.kotatsu.suggestions.domain.SuggestionLogGroup
import org.koitharu.kotatsu.suggestions.domain.SuggestionLogSummary
import java.time.ZoneOffset

class SuggestionLogTest {

	private val day = 24L * 60 * 60 * 1000

	@Test
	fun `every kind of event survives writing and parsing`() {
		val events = listOf(
			ListEvent(1000, "run-1", "remote", listOf(ListItem(7, "MANGADEX", "A \"quoted\"\nTitle \\ é", 0, 0.75), ListItem(8, "X", "B", 1, 0.5))),
			ShownEvent(2000, SuggestionSurface.FOR_YOU, listOf(ShownItem(7, "A", 0), ShownItem(9, "C", 1))),
			OpenEvent(3000, SuggestionSurface.NOTIFICATION, 7, "A"),
		)
		events.forEach { event ->
			val line = SuggestionLogFormat.encode(event)
			assertTrue("one line each: $line", '\n' !in line)
			assertEquals(event, SuggestionLogFormat.decode(line))
		}
	}

	@Test
	fun `the lines are the documented json`() {
		assertEquals(
			"""{"t":"open","at":5,"surface":"suggestions","id":3,"title":"T"}""",
			SuggestionLogFormat.encode(OpenEvent(5, SuggestionSurface.SUGGESTIONS, 3, "T")),
		)
	}

	@Test
	fun `a damaged or unknown line is skipped rather than failing`() {
		assertNull(SuggestionLogFormat.decode("""{"t":"open","at":5,"surf"""))
		assertNull(SuggestionLogFormat.decode("not json"))
		assertNull(SuggestionLogFormat.decode("""{"t":"mystery","at":5}"""))
		assertNull(SuggestionLogFormat.decode(""))
	}

	@Test
	fun `trimming drops what is too old and what is not an event`() {
		val now = 400 * day
		val old = SuggestionLogFormat.encode(OpenEvent(now - 181 * day, "suggestions", 1, "old"))
		val fresh = SuggestionLogFormat.encode(OpenEvent(now - 179 * day, "suggestions", 2, "fresh"))
		val kept = SuggestionLogFormat.trim(listOf(old, "garbage", fresh), now)
		assertEquals(listOf(fresh), kept)
	}

	@Test
	fun `trimming by size keeps the newest lines that fit`() {
		val now = 10 * day
		val lines = List(100) { SuggestionLogFormat.encode(OpenEvent(now - (100 - it) * 1000, "suggestions", it.toLong(), "title $it")) }
		val budget = lines.takeLast(10).sumOf { it.toByteArray().size + 1L } + 2
		val kept = SuggestionLogFormat.trim(lines, now, keepBytes = budget)
		assertEquals(10, kept.size)
		assertEquals(lines.takeLast(10), kept)
		assertTrue(kept.sumOf { it.toByteArray().size + 1 } <= budget)
		// Under the budget nothing is lost
		assertEquals(lines, SuggestionLogFormat.trim(lines, now))
	}

	@Test
	fun `a title is shown once a day on a surface and again the next day`() {
		val tracker = ShownTracker(ZoneOffset.UTC)
		val items = listOf(ShownItem(1, "A", 0), ShownItem(2, "B", 1))
		val noon = 12 * 60 * 60 * 1000L
		assertEquals(items, tracker.claim("for_you", items, noon))
		assertEquals(emptyList<ShownItem>(), tracker.claim("for_you", items, noon + 1000))
		// A new one among them is still news
		assertEquals(listOf(ShownItem(3, "C", 2)), tracker.claim("for_you", items + ShownItem(3, "C", 2), noon + 2000))
		// Another surface is its own question
		assertEquals(items, tracker.claim("other", items, noon))
		// Midnight in the zone starts a new day
		assertEquals(items, tracker.claim("for_you", items, day + 1000))
	}

	@Test
	fun `what the file already says about today is not logged again after a restart`() {
		val tracker = ShownTracker(ZoneOffset.UTC)
		tracker.remember(ShownEvent(1000, "for_you", listOf(ShownItem(1, "A", 0))))
		val claimed = tracker.claim("for_you", listOf(ShownItem(1, "A", 0), ShownItem(2, "B", 1)), 2000)
		assertEquals(listOf(ShownItem(2, "B", 1)), claimed)
	}

	@Test
	fun `the summary counts lists, titles, opens and conversions per path and surface`() {
		val events = listOf(
			ListEvent(100, "r1", "remote", listOf(ListItem(1, "S", "A", 0, 1.0), ListItem(2, "S", "B", 1, 0.9), ListItem(3, "S", "C", 2, 0.8))),
			ListEvent(200, "r2", "remote", listOf(ListItem(1, "S", "A", 0, 1.0), ListItem(4, "S", "D", 1, 0.5))),
			ListEvent(300, "r3", "local", listOf(ListItem(5, "S", "E", 0, 1.0), ListItem(2, "S", "B", 1, 0.5))),
			ShownEvent(400, SuggestionSurface.FOR_YOU, listOf(ShownItem(6, "F", 0), ShownItem(1, "A", 1))),
			OpenEvent(500, SuggestionSurface.SUGGESTIONS, 1, "A"),
			OpenEvent(600, SuggestionSurface.FOR_YOU, 6, "F"),
			OpenEvent(700, SuggestionSurface.NOTIFICATION, 5, "E"),
		)
		val history = mapOf(
			// Started after it was suggested, and read on
			1L to HistoryFact(createdAt = 550, chaptersRead = 5),
			// Started after, but only looked at
			6L to HistoryFact(createdAt = 650, chaptersRead = 1),
			// Was in the history before it was ever suggested: not a conversion
			2L to HistoryFact(createdAt = 50, chaptersRead = 40),
			5L to HistoryFact(createdAt = 800, chaptersRead = 3),
		)
		val summary = SuggestionLogSummary.of(events, history)

		assertEquals(SuggestionLogGroup(lists = 2, titles = 4, opens = 1, conversions = 1, engaged = 1), summary.byPath.getValue("remote"))
		assertEquals(SuggestionLogGroup(lists = 1, titles = 2, opens = 1, conversions = 1, engaged = 1), summary.byPath.getValue("local"))
		assertEquals(SuggestionLogGroup(lists = 3, titles = 5, opens = 1, conversions = 2, engaged = 2), summary.bySurface.getValue("suggestions"))
		assertEquals(SuggestionLogGroup(lists = 0, titles = 2, opens = 1, conversions = 2, engaged = 1), summary.bySurface.getValue("for_you"))
		assertEquals(SuggestionLogGroup(lists = 0, titles = 1, opens = 1, conversions = 1, engaged = 1), summary.bySurface.getValue("notification"))
		assertTrue(summary.oneLine().contains("remote lists=2 titles=4 opens=1 conv=1 engaged=1"))
	}

	@Test
	fun `an empty log has an empty summary`() {
		val summary = SuggestionLogSummary.of(emptyList(), emptyMap())
		assertTrue(summary.byPath.isEmpty() && summary.bySurface.isEmpty())
	}
}
