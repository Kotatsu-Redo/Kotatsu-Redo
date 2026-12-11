package org.koitharu.kotatsu.scrobbling.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCard
import org.koitharu.kotatsu.scrobbling.discord.domain.DiscordCards

class DiscordCardsTest {

	private val icon = "https://example.org/icon.png"

	private fun build(
		title: String = "One Piece",
		cover: String? = "https://example.org/cover.jpg",
		chapter: String? = "Chapter 3 of 10",
		link: String? = "https://example.org/manga?id=1",
		appName: String = "Kotatsu Redo",
		readLabel: String = "Read on Kotatsu Redo",
		downloadLabel: String = "Download Kotatsu Redo",
	) = DiscordCards.build(
		title = title,
		coverUrl = cover,
		chapterLine = chapter,
		mangaLink = link,
		appName = appName,
		appIconUrl = icon,
		downloadUrl = "https://example.org/download",
		readLabel = readLabel,
		downloadLabel = downloadLabel,
		readingText = "Reading $title",
		startedAt = 42L,
	)

	@Test
	fun `a normal card carries the title, chapter, cover, icon and both buttons`() {
		val card = build()
		assertEquals("Kotatsu Redo", card.name)
		assertEquals("One Piece", card.details)
		assertEquals("Chapter 3 of 10", card.state)
		assertEquals("https://example.org/cover.jpg", card.largeImage)
		assertEquals("Reading One Piece", card.largeText)
		assertEquals(icon, card.smallImage)
		assertEquals("Kotatsu Redo", card.smallText)
		assertEquals(42L, card.startedAt)
		assertEquals(
			listOf(
				DiscordCard.Button("Read on Kotatsu Redo", "https://example.org/manga?id=1"),
				DiscordCard.Button("Download Kotatsu Redo", "https://example.org/download"),
			),
			card.buttons,
		)
	}

	@Test
	fun `the title is trimmed`() {
		assertEquals("One Piece", build(title = "  One Piece \n").details)
	}

	@Test
	fun `a one character title is wrapped`() {
		assertEquals("« X »", build(title = "X").details)
	}

	@Test
	fun `a title of 300 characters is cut to 127 plus an ellipsis`() {
		val details = build(title = "a".repeat(300)).details
		assertEquals(128, details.length)
		assertEquals("a".repeat(127) + "…", details)
	}

	@Test
	fun `a cut never splits a surrogate pair`() {
		// The pair occupies the 127th and 128th characters
		val title = "a".repeat(126) + "😀" + "bbb"
		val details = build(title = title).details
		assertEquals("a".repeat(126) + "…", details)
	}

	@Test
	fun `the large text is cut like the others`() {
		val card = build(title = "b".repeat(300))
		assertEquals(128, card.largeText?.length)
		assertEquals(128, card.details.length)
	}

	@Test
	fun `a long chapter line is cut`() {
		assertEquals(128, build(chapter = "c".repeat(200)).state?.length)
	}

	@Test
	fun `a missing or one character chapter line gives no state`() {
		assertNull(build(chapter = null).state)
		assertNull(build(chapter = "1").state)
	}

	@Test
	fun `an http cover falls back to the icon and drops the small image`() {
		val card = build(cover = "http://example.org/cover.jpg")
		assertEquals(icon, card.largeImage)
		assertNull(card.smallImage)
		assertNull(card.smallText)
	}

	@Test
	fun `a missing cover falls back to the icon`() {
		val card = build(cover = null)
		assertEquals(icon, card.largeImage)
		assertNull(card.smallImage)
	}

	@Test
	fun `a cover of 300 characters falls back to the icon and drops the small image`() {
		val card = build(cover = "https://example.org/" + "x".repeat(280))
		assertEquals(icon, card.largeImage)
		assertNull(card.smallImage)
		assertNull(card.smallText)
	}

	@Test
	fun `an app link of 600 characters drops only the first button`() {
		val card = build(link = "https://example.org/" + "x".repeat(580))
		assertEquals(listOf("Download Kotatsu Redo"), card.buttons.map { it.label })
	}

	/** A manga kept on the phone: its link would hold the place of its file, for everyone to read. */
	@Test
	fun `a manga with no link to give out has only the download button`() {
		val card = build(link = null)
		assertEquals(listOf(DiscordCard.Button("Download Kotatsu Redo", "https://example.org/download")), card.buttons)
	}

	@Test
	fun `a label over 32 characters is replaced by the app name`() {
		val card = build(
			readLabel = "Read on " + "z".repeat(40),
			downloadLabel = "Download " + "z".repeat(40),
		)
		assertEquals(listOf("Kotatsu Redo", "Kotatsu Redo"), card.buttons.map { it.label })
	}

	@Test
	fun `an app name over 32 characters is cut when it has to serve as a label`() {
		val name = "n".repeat(50)
		val card = build(appName = name, readLabel = "Read on $name", downloadLabel = "Download $name")
		assertEquals(32, card.buttons[0].label.length)
		assertEquals(32, card.buttons[1].label.length)
	}

	@Test
	fun `the browsing card has the app as its large image and only the download button`() {
		val card = DiscordCards.browsing(
			appName = "Kotatsu Redo",
			appIconUrl = icon,
			downloadUrl = "https://example.org/download",
			downloadLabel = "Download Kotatsu Redo",
			text = "Browsing the library",
			startedAt = 7L,
		)
		assertEquals("Kotatsu Redo", card.name)
		assertEquals("Browsing the library", card.details)
		assertNull(card.state)
		assertEquals(icon, card.largeImage)
		assertEquals("Kotatsu Redo", card.largeText)
		assertNull(card.smallImage)
		assertNull(card.smallText)
		assertEquals(7L, card.startedAt)
		assertEquals(
			listOf(DiscordCard.Button("Download Kotatsu Redo", "https://example.org/download")),
			card.buttons,
		)
	}

	@Test
	fun `the browsing card falls back to the app name for a long label and cuts a long text`() {
		val card = DiscordCards.browsing(
			appName = "Kotatsu Redo",
			appIconUrl = icon,
			downloadUrl = "https://example.org/download",
			downloadLabel = "Download " + "z".repeat(40),
			text = "t".repeat(300),
			startedAt = 7L,
		)
		assertEquals("Kotatsu Redo", card.buttons.single().label)
		assertEquals(128, card.details.length)
	}
}
