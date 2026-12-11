package org.koitharu.kotatsu.suggestions.domain

import org.koitharu.kotatsu.suggestions.data.OpenEvent
import org.koitharu.kotatsu.suggestions.data.ShownEvent
import org.koitharu.kotatsu.suggestions.data.SuggestionLogEvent
import org.koitharu.kotatsu.suggestions.data.SuggestionSurface
import java.time.Instant
import java.time.ZoneId

/**
 * Which titles the "For you" row keeps showing without the reader ever opening them, worked out from the
 * suggestion log. Pure: the log and the time are passed in.
 */
object PassedOver {

	/** How many days back the log is looked at. */
	const val WINDOW_DAYS = 30

	/**
	 * @return for each title, on how many distinct days of the last [WINDOW_DAYS] it was shown on the row with no
	 * open of it since. An open on any surface starts the count again, so a title they went to look at is not
	 * held against them. Titles never passed over are left out.
	 */
	fun daysByTitle(events: List<SuggestionLogEvent>, nowMs: Long, zone: ZoneId): Map<Long, Int> {
		fun dayOf(at: Long): Long = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()
		val firstDay = dayOf(nowMs) - (WINDOW_DAYS - 1)
		// Opens count even from before the window: a title opened a month ago and shown since has been passed over since
		val lastOpen = HashMap<Long, Long>()
		for (event in events) {
			if (event is OpenEvent) {
				lastOpen.merge(event.id, event.at, ::maxOf)
			}
		}
		val days = HashMap<Long, MutableSet<Long>>()
		for (event in events) {
			if (event !is ShownEvent || event.surface != SuggestionSurface.FOR_YOU) {
				continue
			}
			val day = dayOf(event.at)
			if (day < firstDay) {
				continue
			}
			for (item in event.items) {
				if (event.at > (lastOpen[item.id] ?: Long.MIN_VALUE)) {
					days.getOrPut(item.id) { HashSet() } += day
				}
			}
		}
		return days.mapValues { it.value.size }
	}
}
