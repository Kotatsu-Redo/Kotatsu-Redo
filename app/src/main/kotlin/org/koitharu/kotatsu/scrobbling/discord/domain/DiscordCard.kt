package org.koitharu.kotatsu.scrobbling.discord.domain

data class DiscordCard(
	val name: String,
	val details: String,
	val state: String?,
	val largeImage: String?,
	val largeText: String?,
	val smallImage: String?,
	val smallText: String?,
	val startedAt: Long,
	val buttons: List<Button>,
) {

	data class Button(val label: String, val url: String)
}

/**
 * Builds a card that respects the length limits Discord enforces, so that it is not refused as a whole
 * because of one long title or link.
 */
object DiscordCards {

	private const val TEXT_MIN = 2
	private const val TEXT_MAX = 128
	private const val LABEL_MAX = 32
	private const val BUTTON_URL_MAX = 512
	private const val IMAGE_URL_MAX = 256

	/**
	 * @param mangaLink the link that opens this manga in the app, or null if there is none to give out. Everyone
	 * who looks at the profile can read it.
	 */
	@Suppress("LongParameterList")
	fun build(
		title: String,
		coverUrl: String?,
		chapterLine: String?,
		mangaLink: String?,
		appName: String,
		appIconUrl: String,
		downloadUrl: String,
		readLabel: String,
		downloadLabel: String,
		readingText: String,
		startedAt: Long,
	): DiscordCard {
		val trimmedTitle = title.trim()
		val details = if (trimmedTitle.length < TEXT_MIN) "« $trimmedTitle »" else trimmedTitle
		val state = chapterLine?.trim()?.takeIf { it.length >= TEXT_MIN }
		val coverFits = coverUrl != null && coverUrl.startsWith("https://") && coverUrl.length <= IMAGE_URL_MAX
		val largeImage = if (coverFits) coverUrl else appIconUrl
		val largeIsIcon = !coverFits
		val buttons = ArrayList<DiscordCard.Button>(2)
		if (mangaLink != null && mangaLink.length <= BUTTON_URL_MAX) {
			buttons += DiscordCard.Button(label(readLabel, appName), mangaLink)
		}
		buttons += DiscordCard.Button(label(downloadLabel, appName), downloadUrl)
		return DiscordCard(
			name = appName,
			details = cut(details),
			state = state?.let(::cut),
			largeImage = largeImage,
			largeText = cut(readingText),
			smallImage = if (largeIsIcon) null else appIconUrl,
			smallText = if (largeIsIcon) null else cut(appName),
			startedAt = startedAt,
			buttons = buttons,
		)
	}

	/**
	 * The card for when the app is open and nothing is being read.
	 */
	fun browsing(
		appName: String,
		appIconUrl: String,
		downloadUrl: String,
		downloadLabel: String,
		text: String,
		startedAt: Long,
	): DiscordCard = DiscordCard(
		name = appName,
		details = cut(text.trim().let { if (it.length < TEXT_MIN) "« $it »" else it }),
		state = null,
		largeImage = appIconUrl,
		largeText = cut(appName),
		smallImage = null,
		smallText = null,
		startedAt = startedAt,
		buttons = listOf(DiscordCard.Button(label(downloadLabel, appName), downloadUrl)),
	)

	private fun label(text: String, appName: String): String {
		return if (text.length <= LABEL_MAX) text else cut(appName, LABEL_MAX)
	}

	private fun cut(text: String, max: Int = TEXT_MAX): String {
		if (text.length <= max) {
			return text
		}
		var end = max - 1
		if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) {
			end--
		}
		return text.substring(0, end) + "…"
	}
}
