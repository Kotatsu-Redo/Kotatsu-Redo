package org.koitharu.kotatsu.scrobbling.discord

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordCloseReason
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordLink
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordLinkFactory
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordLinkListener
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordPresence
import org.koitharu.kotatsu.scrobbling.discord.data.DiscordPresenceState
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCard

private fun isClear(frame: String) =
	Json.parseToJsonElement(frame).jsonObject["args"]!!.jsonObject["activity"] == JsonNull

@OptIn(ExperimentalCoroutinesApi::class)
class DiscordPresenceTest {

	private class FakeLink(val listener: DiscordLinkListener, val installed: Boolean) : DiscordLink {
		val sent = ArrayList<String>()
		var closed = false

		override fun open() {
			if (!installed) {
				listener.onClosed(DiscordCloseReason.NotInstalled)
			}
		}

		override fun send(frame: String): Boolean {
			sent += frame
			return true
		}

		override fun close() {
			closed = true
		}
	}

	private class Fixture(var installed: Boolean = true) {
		val scheduler = TestCoroutineScheduler()
		val links = ArrayList<FakeLink>()
		val presence = DiscordPresence(
			appId = 1L,
			linkFactory = DiscordLinkFactory { _: Long, listener: DiscordLinkListener, _: CoroutineScope ->
				FakeLink(listener, installed).also { links += it }
			},
			now = { scheduler.currentTime },
			dispatcher = StandardTestDispatcher(scheduler),
			log = {},
		)

		fun run() = scheduler.runCurrent()

		fun advance(ms: Long) {
			scheduler.advanceTimeBy(ms)
			scheduler.runCurrent()
		}

		fun cards(link: FakeLink) = link.sent.filter { !isClear(it) }
	}

	private fun card(title: String) = DiscordCard("App", title, null, null, null, null, null, 1L, emptyList())

	private fun detailsOf(frame: String) = Json.parseToJsonElement(frame).jsonObject["args"]!!
		.jsonObject["activity"]!!.jsonObject["details"]!!.jsonPrimitive.content

	@Test
	fun `the card is sent only after ready`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		assertEquals(1, f.links.size)
		assertEquals(DiscordPresenceState.Connecting, f.presence.state.value)
		assertTrue(f.links[0].sent.isEmpty())
		f.links[0].listener.onReady()
		f.run()
		assertEquals(listOf("A"), f.cards(f.links[0]).map(::detailsOf))
		assertEquals(DiscordPresenceState.Shown, f.presence.state.value)
	}

	@Test
	fun `the card is sent after 5 seconds without ready`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.advance(4_999)
		assertTrue(f.links[0].sent.isEmpty())
		f.advance(1)
		assertEquals(1, f.links[0].sent.size)
	}

	@Test
	fun `an identical card is not sent twice`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.presence.show(card("A"))
		f.advance(60_000)
		f.presence.show(card("A"))
		f.advance(60_000)
		assertEquals(1, f.links[0].sent.size)
	}

	@Test
	fun `updates are throttled to one per 15 seconds and only the newest is sent`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.advance(1_000)
		f.presence.show(card("B"))
		f.advance(1_000)
		f.presence.show(card("C"))
		f.advance(12_000)
		assertEquals(listOf("A"), f.cards(f.links[0]).map(::detailsOf))
		f.advance(1_000)
		assertEquals(listOf("A", "C"), f.cards(f.links[0]).map(::detailsOf))
		f.advance(60_000)
		assertEquals(2, f.links[0].sent.size)
	}

	@Test
	fun `clear sends the clear frame and closes, and the same card is then sent again`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.presence.clear()
		f.run()
		val first = f.links[0]
		assertEquals(2, first.sent.size)
		assertTrue(isClear(first.sent.last()))
		assertTrue(first.closed)
		assertEquals(DiscordPresenceState.Idle, f.presence.state.value)

		f.advance(30_000)
		f.presence.show(card("A"))
		f.run()
		assertEquals(2, f.links.size)
		f.links[1].listener.onReady()
		f.run()
		assertEquals(listOf("A"), f.cards(f.links[1]).map(::detailsOf))
	}

	@Test
	fun `clear is not throttled`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.advance(1_000)
		f.presence.clear()
		f.run()
		assertTrue(isClear(f.links[0].sent.last()))
	}

	@Test
	fun `at most one connection attempt per 30 seconds`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onClosed(DiscordCloseReason.Failed("gone"))
		f.run()
		assertEquals(DiscordPresenceState.Disconnected, f.presence.state.value)
		f.advance(1_000)
		f.presence.show(card("B"))
		f.advance(1_000)
		f.presence.show(card("C"))
		f.advance(27_000)
		assertEquals(1, f.links.size)
	}

	/** Somebody reading one long page turns none, so nothing would ask again for them. */
	@Test
	fun `a card that came too soon after a failed attempt is tried once the wait is over`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onClosed(DiscordCloseReason.Failed("gone"))
		f.run()
		f.advance(1_000)
		f.presence.show(card("B"))
		f.advance(28_999)
		assertEquals(1, f.links.size)
		f.advance(1)
		assertEquals(2, f.links.size)
		f.links[1].listener.onReady()
		f.run()
		assertEquals(listOf("B"), f.cards(f.links[1]).map(::detailsOf))
		// And only once: a link that fails again is left until the next card
		f.links[1].listener.onClosed(DiscordCloseReason.Failed("gone"))
		f.advance(120_000)
		assertEquals(2, f.links.size)
	}

	@Test
	fun `nothing is tried after the wait if the card was cleared meanwhile`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onClosed(DiscordCloseReason.Failed("gone"))
		f.run()
		f.advance(1_000)
		f.presence.show(card("B"))
		f.advance(1_000)
		f.presence.clear()
		f.advance(120_000)
		assertEquals(1, f.links.size)
	}

	/** Leaving the reader for a moment and coming back. */
	@Test
	fun `after a link that worked was cleared, the next card connects at once`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.advance(2_000)
		f.presence.clear()
		f.run()
		f.advance(1_000)
		f.presence.show(card("A"))
		f.run()
		assertEquals(2, f.links.size)
		f.links[1].listener.onReady()
		f.run()
		// Still no more than one card in 15 seconds, whichever link it goes over
		assertTrue(f.cards(f.links[1]).isEmpty())
		f.advance(12_000)
		assertEquals(listOf("A"), f.cards(f.links[1]).map(::detailsOf))
	}

	@Test
	fun `after a link that never answered was cleared, the wait still holds`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.advance(6_000)
		f.presence.clear()
		f.run()
		f.advance(1_000)
		f.presence.show(card("A"))
		f.advance(22_999)
		assertEquals(1, f.links.size)
		f.advance(1)
		assertEquals(2, f.links.size)
	}

	@Test
	fun `a refused card sets the refused state`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.links[0].listener.onError(4000, "Invalid payload")
		f.run()
		assertEquals(DiscordPresenceState.Refused("Invalid payload"), f.presence.state.value)
	}

	/** The settings are opened after leaving the reader, which clears: the reason has to be there to read still. */
	@Test
	fun `what was refused is still told after the status is cleared, until a card is shown again`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onReady()
		f.run()
		f.links[0].listener.onError(4000, "Invalid payload")
		f.run()
		f.presence.clear()
		f.run()
		assertEquals(DiscordPresenceState.Refused("Invalid payload"), f.presence.state.value)

		f.presence.show(card("B"))
		f.run()
		f.links[1].listener.onReady()
		f.advance(15_000)
		assertEquals(DiscordPresenceState.Shown, f.presence.state.value)
		f.presence.clear()
		f.run()
		assertEquals(DiscordPresenceState.Idle, f.presence.state.value)
	}

	@Test
	fun `a close with a refusing code sets the refused state`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onClosed(DiscordCloseReason.Remote(4000, "Invalid client id"))
		f.run()
		assertEquals(DiscordPresenceState.Refused("Invalid client id"), f.presence.state.value)
	}

	@Test
	fun `an abnormal close sets the disconnected state`() {
		val f = Fixture()
		f.presence.show(card("A"))
		f.run()
		f.links[0].listener.onClosed(DiscordCloseReason.Remote(1006, ""))
		f.run()
		assertEquals(DiscordPresenceState.Disconnected, f.presence.state.value)
	}

	@Test
	fun `without the Discord app nothing more is opened for 30 seconds`() {
		val f = Fixture(installed = false)
		f.presence.show(card("A"))
		f.run()
		assertEquals(DiscordPresenceState.DiscordNotInstalled, f.presence.state.value)
		f.advance(10_000)
		f.presence.show(card("B"))
		f.advance(10_000)
		assertEquals(1, f.links.size)
		f.advance(10_000)
		f.presence.show(card("B"))
		f.run()
		assertEquals(2, f.links.size)
		assertFalse(f.links.any { it.sent.isNotEmpty() })
	}

	private fun Fixture.becomeReady() {
		run()
		links[0].listener.onReady()
		run()
	}

	@Test
	fun `an app card alone is sent 2 seconds after ready`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.becomeReady()
		f.advance(1_999)
		assertTrue(f.links[0].sent.isEmpty())
		f.advance(1)
		assertEquals(listOf("browsing"), f.cards(f.links[0]).map(::detailsOf))
	}

	@Test
	fun `a reading card is not delayed by the settle wait`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.presence.show(card("A"))
		f.becomeReady()
		assertEquals(listOf("A"), f.cards(f.links[0]).map(::detailsOf))
	}

	@Test
	fun `a reading card replaces the app card once the throttle allows`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.becomeReady()
		f.advance(2_000)
		f.advance(1_000)
		f.presence.show(card("A"))
		f.advance(13_999)
		assertEquals(listOf("browsing"), f.cards(f.links[0]).map(::detailsOf))
		f.advance(1)
		assertEquals(listOf("browsing", "A"), f.cards(f.links[0]).map(::detailsOf))
		assertFalse(f.links[0].closed)
	}

	@Test
	fun `clear with an app card sends no clear frame and the app card follows after the throttle`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.presence.show(card("A"))
		f.becomeReady()
		f.advance(1_000)
		f.presence.clear()
		f.run()
		assertEquals(1, f.links[0].sent.size)
		assertFalse(f.links[0].closed)
		f.advance(13_998)
		assertEquals(1, f.links[0].sent.size)
		f.advance(2)
		assertEquals(listOf("A", "browsing"), f.cards(f.links[0]).map(::detailsOf))
		assertEquals(2, f.links[0].sent.size)
	}

	@Test
	fun `clear with an app card waits for the settle time when the throttle is over`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.presence.show(card("A"))
		f.becomeReady()
		f.advance(20_000)
		f.presence.clear()
		f.advance(1_999)
		assertEquals(1, f.links[0].sent.size)
		f.advance(1)
		assertEquals(listOf("A", "browsing"), f.cards(f.links[0]).map(::detailsOf))
	}

	@Test
	fun `the app leaving from the reader sends only the clear frame`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.presence.show(card("A"))
		f.becomeReady()
		f.advance(20_000)
		f.presence.clear()
		f.presence.setAppCard(null)
		f.advance(60_000)
		val link = f.links[0]
		assertEquals(2, link.sent.size)
		assertEquals(listOf("A"), f.cards(link).map(::detailsOf))
		assertTrue(isClear(link.sent.last()))
		assertTrue(link.closed)
	}

	@Test
	fun `no app card while a reading card is shown changes nothing on the wire`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.presence.show(card("A"))
		f.becomeReady()
		f.presence.setAppCard(null)
		f.advance(60_000)
		assertEquals(1, f.links[0].sent.size)
		assertFalse(f.links[0].closed)
	}

	@Test
	fun `no app card and nothing else wanted sends the clear frame and closes`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.becomeReady()
		f.advance(2_000)
		f.presence.setAppCard(null)
		f.run()
		assertEquals(2, f.links[0].sent.size)
		assertTrue(isClear(f.links[0].sent.last()))
		assertTrue(f.links[0].closed)
	}

	@Test
	fun `an equal app card is not sent again`() {
		val f = Fixture()
		f.presence.setAppCard(card("browsing"))
		f.becomeReady()
		f.advance(2_000)
		f.presence.setAppCard(card("browsing"))
		f.advance(60_000)
		f.presence.setAppCard(card("browsing"))
		f.advance(60_000)
		assertEquals(1, f.links[0].sent.size)
	}
}
