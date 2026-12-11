package org.koitharu.kotatsu.scrobbling.discord

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCard
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordEvent
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordFrames

class DiscordFramesTest {

	private fun json(text: String) = Json.parseToJsonElement(text)

	@Test
	fun `a minimal card matches the frame the official client sends`() {
		val card = DiscordCard(
			name = "Kibo",
			details = "Parcourt le catalogue",
			state = null,
			largeImage = "https://i.postimg.cc/x/logo.png",
			largeText = "Kibo",
			smallImage = null,
			smallText = null,
			startedAt = 1794580729017L,
			buttons = listOf(DiscordCard.Button("App Anime Gratuite", "https://kiboanime.app")),
		)
		val expected = """{"args":{"activity":{"assets":{"large_image":"https://i.postimg.cc/x/logo.png","large_text":"Kibo"},"buttons":[{"label":"App Anime Gratuite","url":"https://kiboanime.app"}],"details":"Parcourt le catalogue","name":"Kibo","timestamps":{"start":1794580729017},"type":3},"pid":0},"cmd":"SET_ACTIVITY","nonce":"3"}"""
		assertEquals(json(expected), json(DiscordFrames.setActivity("3", card)))
	}

	@Test
	fun `a full card has every member`() {
		val card = DiscordCard(
			name = "Kotatsu Redo",
			details = "One Piece",
			state = "Chapter 3 of 10",
			largeImage = "https://example.org/cover.jpg",
			largeText = "Reading One Piece",
			smallImage = "https://example.org/icon.png",
			smallText = "Kotatsu Redo",
			startedAt = 42L,
			buttons = listOf(
				DiscordCard.Button("Read on Kotatsu Redo", "https://example.org/manga"),
				DiscordCard.Button("Download Kotatsu Redo", "https://example.org/download"),
			),
		)
		val expected = """{"cmd":"SET_ACTIVITY","nonce":"n1","args":{"pid":0,"activity":{
			"name":"Kotatsu Redo","type":3,"details":"One Piece","state":"Chapter 3 of 10",
			"timestamps":{"start":42},
			"assets":{"large_image":"https://example.org/cover.jpg","large_text":"Reading One Piece",
				"small_image":"https://example.org/icon.png","small_text":"Kotatsu Redo"},
			"buttons":[{"label":"Read on Kotatsu Redo","url":"https://example.org/manga"},
				{"label":"Download Kotatsu Redo","url":"https://example.org/download"}]}}}"""
		assertEquals(json(expected), json(DiscordFrames.setActivity("n1", card)))
	}

	@Test
	fun `empty members are left out`() {
		val card = DiscordCard("App", "Title", "", null, "", null, "", 1L, emptyList())
		val activity = json(DiscordFrames.setActivity("1", card)).jsonObject["args"]!!
			.jsonObject["activity"]!!.jsonObject
		assertFalse("state" in activity)
		assertFalse("assets" in activity)
		assertFalse("buttons" in activity)
		assertFalse("instance" in activity)
	}

	@Test
	fun `the clear frame matches the frame the official client sends`() {
		val expected = """{"args":{"activity":null,"pid":0},"cmd":"SET_ACTIVITY","nonce":"4"}"""
		val actual = json(DiscordFrames.clearActivity("4"))
		assertEquals(json(expected), actual)
		assertEquals(JsonNull, (actual.jsonObject["args"] as JsonObject)["activity"])
	}

	@Test
	fun `parse recognises ready, including null nonce`() {
		val frame = """{"cmd":"DISPATCH","data":{"user":{"id":"1"}},"evt":"READY","nonce":null}"""
		assertEquals(DiscordEvent.Ready, DiscordFrames.parse(frame))
	}

	@Test
	fun `parse recognises an error with its code and message`() {
		val frame = """{"cmd":"SET_ACTIVITY","nonce":"3","evt":"ERROR","data":{"code":4000,"message":"Bad things"}}"""
		assertEquals(DiscordEvent.Error(4000, "Bad things"), DiscordFrames.parse(frame))
	}

	@Test
	fun `a successful reply with a null evt is other`() {
		val frame = """{"cmd":"SET_ACTIVITY","nonce":"3","evt":null,"data":{"name":"x"}}"""
		assertEquals(DiscordEvent.Other, DiscordFrames.parse(frame))
	}

	@Test
	fun `other kinds of event are other`() {
		assertEquals(DiscordEvent.Other, DiscordFrames.parse("""{"evt":"SOMETHING"}"""))
		assertEquals(DiscordEvent.Other, DiscordFrames.parse("{}"))
	}

	@Test
	fun `malformed text is other`() {
		assertEquals(DiscordEvent.Other, DiscordFrames.parse(""))
		assertEquals(DiscordEvent.Other, DiscordFrames.parse("not json"))
		assertEquals(DiscordEvent.Other, DiscordFrames.parse("[1,2"))
		assertEquals(DiscordEvent.Other, DiscordFrames.parse("[1,2]"))
		assertEquals(DiscordEvent.Other, DiscordFrames.parse("""{"evt":{"a":1}}"""))
		assertTrue(DiscordFrames.parse("""{"evt":"ERROR","data":"oops"}""") is DiscordEvent.Error)
	}
}
