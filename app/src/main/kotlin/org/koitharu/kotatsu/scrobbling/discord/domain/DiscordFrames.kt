package org.koitharu.kotatsu.scrobbling.discord.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

sealed interface DiscordEvent {

	data object Ready : DiscordEvent

	data class Error(val code: Int, val message: String) : DiscordEvent

	data object Other : DiscordEvent
}

/**
 * The text of the frames exchanged with the Discord app lives only here, so that it can be adjusted in one place.
 */
object DiscordFrames {

	private const val ACTIVITY_TYPE_WATCHING = 3

	// The official client always sends 0
	private const val PID = 0

	fun setActivity(nonce: String, card: DiscordCard): String = buildJsonObject {
		put("cmd", "SET_ACTIVITY")
		putJsonObject("args") {
			put("pid", PID)
			put("activity", activity(card))
		}
		put("nonce", nonce)
	}.toString()

	fun clearActivity(nonce: String): String = buildJsonObject {
		put("cmd", "SET_ACTIVITY")
		putJsonObject("args") {
			put("activity", JsonNull)
			put("pid", PID)
		}
		put("nonce", nonce)
	}.toString()

	fun parse(frame: String): DiscordEvent = try {
		val root = Json.parseToJsonElement(frame).jsonObject
		when (root["evt"]?.jsonPrimitive?.contentOrNull) {
			"READY" -> DiscordEvent.Ready
			"ERROR" -> {
				val data = root["data"] as? JsonObject
				DiscordEvent.Error(
					code = data?.get("code")?.jsonPrimitive?.intOrNull ?: 0,
					message = data?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty(),
				)
			}

			else -> DiscordEvent.Other
		}
	} catch (_: Exception) {
		DiscordEvent.Other
	}

	private fun activity(card: DiscordCard): JsonObject = buildJsonObject {
		put("name", card.name)
		put("type", ACTIVITY_TYPE_WATCHING)
		put("details", card.details)
		card.state?.takeIf { it.isNotEmpty() }?.let { put("state", it) }
		putJsonObject("timestamps") {
			put("start", card.startedAt)
		}
		val assets = buildJsonObject {
			card.largeImage?.takeIf { it.isNotEmpty() }?.let { put("large_image", it) }
			card.largeText?.takeIf { it.isNotEmpty() }?.let { put("large_text", it) }
			card.smallImage?.takeIf { it.isNotEmpty() }?.let { put("small_image", it) }
			card.smallText?.takeIf { it.isNotEmpty() }?.let { put("small_text", it) }
		}
		if (assets.isNotEmpty()) {
			put("assets", assets)
		}
		if (card.buttons.isNotEmpty()) {
			putJsonArray("buttons") {
				for (button in card.buttons) {
					add(
						buildJsonObject {
							put("label", button.label)
							put("url", button.url)
						},
					)
				}
			}
		}
	}
}
