package org.koitharu.kotatsu.suggestions.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId

/** One line of the suggestion log: something that was suggested, shown or opened. */
sealed interface SuggestionLogEvent {
	/** Epoch milliseconds. */
	val at: Long
}

/** A list the worker published. [path] is `remote` for the community server's answer, `local` for the fallback. */
data class ListEvent(
	override val at: Long,
	val run: String,
	val path: String,
	val items: List<ListItem>,
) : SuggestionLogEvent

data class ListItem(val id: Long, val src: String, val title: String, val rank: Int, val score: Double)

/** Titles drawn on a screen, such as the "For you" row. */
data class ShownEvent(
	override val at: Long,
	val surface: String,
	val items: List<ShownItem>,
) : SuggestionLogEvent

data class ShownItem(val id: Long, val title: String, val pos: Int)

/** A suggested title the reader opened from [surface]. */
data class OpenEvent(
	override val at: Long,
	val surface: String,
	val id: Long,
	val title: String,
) : SuggestionLogEvent

/** Where a suggestion was seen or opened; the strings are what goes in the file. */
object SuggestionSurface {
	const val SUGGESTIONS = "suggestions"
	const val FOR_YOU = "for_you"
	const val NOTIFICATION = "notification"
}

/** Reading and writing the log's lines, and keeping the file small. Pure, so the file handling is the only part left untested. */
object SuggestionLogFormat {

	// A published list is about 16 KB and the worker runs up to four times a day, so this keeps roughly two
	// months: one comparison between two rankings needs about that long at one reader's pace
	const val MAX_BYTES = 6_000_000L
	const val KEEP_BYTES = 4_500_000L
	const val MAX_AGE_MS = 180L * 24 * 60 * 60 * 1000

	fun encode(event: SuggestionLogEvent): String {
		val json = when (event) {
			is ListEvent -> buildJsonObject {
				put("t", "list")
				put("at", event.at)
				put("run", event.run)
				put("path", event.path)
				put(
					"items",
					buildJsonArray {
						event.items.forEach { item ->
							add(
								buildJsonObject {
									put("id", item.id)
									put("src", item.src)
									put("title", item.title)
									put("rank", item.rank)
									// A score that is not a number cannot be written as JSON
									put("score", item.score.takeIf { it.isFinite() } ?: 0.0)
								},
							)
						}
					},
				)
			}

			is ShownEvent -> buildJsonObject {
				put("t", "shown")
				put("at", event.at)
				put("surface", event.surface)
				put(
					"items",
					buildJsonArray {
						event.items.forEach { item ->
							add(
								buildJsonObject {
									put("id", item.id)
									put("title", item.title)
									put("pos", item.pos)
								},
							)
						}
					},
				)
			}

			is OpenEvent -> buildJsonObject {
				put("t", "open")
				put("at", event.at)
				put("surface", event.surface)
				put("id", event.id)
				put("title", event.title)
			}
		}
		// One line each: the JSON writer escapes any line break inside a title
		return json.toString()
	}

	/** @return null for a line that is not an event, such as one cut short by a crash */
	fun decode(line: String): SuggestionLogEvent? {
		return try {
			val json = Json.parseToJsonElement(line).jsonObject
			val at = json.long("at") ?: return null
			when (json.string("t")) {
				"list" -> ListEvent(
					at = at,
					run = json.string("run").orEmpty(),
					path = json.string("path") ?: return null,
					items = json.items { ListItem(it.long("id") ?: return@items null, it.string("src").orEmpty(), it.string("title").orEmpty(), it.int("rank") ?: 0, it.double("score") ?: 0.0) },
				)

				"shown" -> ShownEvent(
					at = at,
					surface = json.string("surface") ?: return null,
					items = json.items { ShownItem(it.long("id") ?: return@items null, it.string("title").orEmpty(), it.int("pos") ?: 0) },
				)

				"open" -> OpenEvent(
					at = at,
					surface = json.string("surface") ?: return null,
					id = json.long("id") ?: return null,
					title = json.string("title").orEmpty(),
				)

				else -> null
			}
		} catch (_: Exception) {
			null
		}
	}

	/**
	 * The lines worth keeping: nothing older than [maxAgeMs], nothing that is not an event, and of those
	 * the newest that fit in [keepBytes]. Called when the file passes its limit, and cutting well below
	 * it, so that the next rewrite is not due on the very next line.
	 */
	fun trim(
		lines: List<String>,
		now: Long,
		maxAgeMs: Long = MAX_AGE_MS,
		keepBytes: Long = KEEP_BYTES,
	): List<String> {
		val fresh = lines.filter { line ->
			val event = decode(line)
			event != null && now - event.at <= maxAgeMs
		}
		var size = 0L
		var first = fresh.size
		while (first > 0) {
			val next = size + fresh[first - 1].toByteArray(Charsets.UTF_8).size + 1
			if (next > keepBytes) break
			size = next
			first--
		}
		return fresh.subList(first, fresh.size)
	}

	private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

	private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

	private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

	private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

	private inline fun <T : Any> JsonObject.items(parse: (JsonObject) -> T?): List<T> =
		(this["items"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(parse) }
}

/**
 * Which titles have already been written as shown today. A screen rebuilds its row every time anything
 * on it changes, and one line each time would bury the few facts the log is for.
 */
class ShownTracker(private val zone: ZoneId) {

	private val logged = HashSet<String>()

	private fun dayOf(at: Long): Long = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()

	private fun key(day: Long, surface: String, id: Long) = "$day|$surface|$id"

	/** Learns what the file already says, so that a restart does not log today's titles a second time. */
	fun remember(event: ShownEvent) {
		val day = dayOf(event.at)
		event.items.forEach { logged += key(day, event.surface, it.id) }
	}

	/** @return the items not yet logged for that day and surface, now counted as logged */
	fun claim(surface: String, items: List<ShownItem>, at: Long): List<ShownItem> {
		val day = dayOf(at)
		// Earlier days are never asked about again
		logged.removeAll { !it.startsWith("$day|") }
		return items.filter { logged.add(key(day, surface, it.id)) }
	}
}
