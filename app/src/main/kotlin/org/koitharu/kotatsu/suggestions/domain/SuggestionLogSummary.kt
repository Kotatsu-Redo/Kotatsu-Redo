package org.koitharu.kotatsu.suggestions.domain

import org.koitharu.kotatsu.suggestions.data.ListEvent
import org.koitharu.kotatsu.suggestions.data.OpenEvent
import org.koitharu.kotatsu.suggestions.data.ShownEvent
import org.koitharu.kotatsu.suggestions.data.SuggestionLogEvent
import org.koitharu.kotatsu.suggestions.data.SuggestionSurface

/**
 * What the reader's history says about a title: when its entry was made, and about how many chapters
 * were read. The count is a coarse estimate (progress times the chapters there were), good for telling
 * "looked at it" from "kept reading", and never a position.
 */
class HistoryFact(val createdAt: Long, val chaptersRead: Int)

/** What happened to the titles of one group: a path the lists came by, or a surface they were seen on. */
data class SuggestionLogGroup(
	val lists: Int = 0,
	val titles: Int = 0,
	val opens: Int = 0,
	/** Titles with a history entry made after they were first suggested or shown. */
	val conversions: Int = 0,
	/** Conversions with at least [SuggestionLogSummary.ENGAGED_CHAPTERS] chapters read. */
	val engaged: Int = 0,
)

/**
 * Turns the log into the few numbers a ranking change is judged by, per path (`remote`, `local`) and
 * per surface (`suggestions`, `for_you`, `notification`).
 */
class SuggestionLogSummary(
	val byPath: Map<String, SuggestionLogGroup>,
	val bySurface: Map<String, SuggestionLogGroup>,
) {

	fun oneLine(): String = buildString {
		append("paths[")
		append(byPath.entries.joinToString("; ") { (name, group) -> "$name ${group.describe()}" })
		append("] surfaces[")
		append(bySurface.entries.joinToString("; ") { (name, group) -> "$name ${group.describe()}" })
		append(']')
	}

	private fun SuggestionLogGroup.describe() =
		"lists=$lists titles=$titles opens=$opens conv=$conversions engaged=$engaged"

	companion object {
		const val ENGAGED_CHAPTERS = 3

		fun of(events: List<SuggestionLogEvent>, history: Map<Long, HistoryFact>): SuggestionLogSummary {
			val ordered = events.sortedBy { it.at }
			val paths = LinkedHashMap<String, Tally>()
			val surfaces = LinkedHashMap<String, Tally>()
			// First time each title was suggested on a path, so an open can be credited to the path that offered it
			val offered = HashMap<Long, MutableMap<String, Long>>()
			for (event in ordered) {
				when (event) {
					is ListEvent -> {
						paths.getOrPut(event.path) { Tally() }.apply {
							lists++
							event.items.forEach { see(it.id, event.at) }
						}
						surfaces.getOrPut(SuggestionSurface.SUGGESTIONS) { Tally() }.apply {
							lists++
							event.items.forEach { see(it.id, event.at) }
						}
						event.items.forEach { offered.getOrPut(it.id) { HashMap() }.putIfAbsent(event.path, event.at) }
					}

					is ShownEvent -> surfaces.getOrPut(event.surface) { Tally() }.apply {
						event.items.forEach { see(it.id, event.at) }
					}

					is OpenEvent -> {
						val surface = surfaces.getOrPut(event.surface) { Tally() }
						surface.opens++
						// A title opened from a notification was suggested to the reader at that moment, whatever the lists say
						if (event.surface == SuggestionSurface.NOTIFICATION) surface.see(event.id, event.at)
						offered[event.id]?.forEach { (path, firstAt) ->
							if (firstAt <= event.at) paths.getOrPut(path) { Tally() }.opens++
						}
					}
				}
			}
			return SuggestionLogSummary(
				paths.mapValues { it.value.finish(history) },
				surfaces.mapValues { it.value.finish(history) },
			)
		}
	}

	private class Tally {
		var lists = 0
		var opens = 0
		val firstSeen = HashMap<Long, Long>()

		fun see(id: Long, at: Long) {
			val known = firstSeen[id]
			if (known == null || at < known) firstSeen[id] = at
		}

		fun finish(history: Map<Long, HistoryFact>): SuggestionLogGroup {
			var conversions = 0
			var engaged = 0
			firstSeen.forEach { (id, at) ->
				val fact = history[id] ?: return@forEach
				if (fact.createdAt > at) {
					conversions++
					if (fact.chaptersRead >= ENGAGED_CHAPTERS) engaged++
				}
			}
			return SuggestionLogGroup(lists, firstSeen.size, opens, conversions, engaged)
		}
	}
}
