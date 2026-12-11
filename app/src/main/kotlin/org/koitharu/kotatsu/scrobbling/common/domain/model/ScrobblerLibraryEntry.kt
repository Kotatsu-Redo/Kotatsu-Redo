package org.koitharu.kotatsu.scrobbling.common.domain.model

/**
 * One manga entry pulled from a user's remote tracker list (AniList, MAL, Kitsu, Shikimori, or Mock).
 */
data class ScrobblerLibraryEntry(
	val service: ScrobblerService,
	val rateId: Int,
	val targetId: Long,
	val title: String,
	val altTitles: List<String>,
	val coverUrl: String?,
	val status: ScrobblingStatus?,
	val chaptersRead: Int,
	/** Normalized 0f..1f rating (0f when unrated). */
	val rating: Float,
	val externalUrl: String,
) {
	val allTitles: List<String>
		get() = buildList(altTitles.size + 1) {
			if (title.isNotBlank()) add(title)
			for (alt in altTitles) {
				if (alt.isNotBlank() && alt !in this) add(alt)
			}
		}
}
