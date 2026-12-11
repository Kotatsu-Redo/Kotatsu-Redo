package org.koitharu.kotatsu.scrobbling.common.domain.model

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.isTextContent
import org.koitharu.kotatsu.parsers.model.Manga

enum class ScrobblerService(
	val id: Int,
	@StringRes val titleResId: Int,
	@DrawableRes val iconResId: Int,
) {

	SHIKIMORI(1, R.string.shikimori, R.drawable.ic_shikimori),
	ANILIST(2, R.string.anilist, R.drawable.ic_anilist),
	MAL(3, R.string.mal, R.drawable.ic_mal),
	KITSU(4, R.string.kitsu, R.drawable.ic_kitsu),
	COMICK(5, R.string.comick, R.drawable.ic_comick),
	MANGABAKA(6, R.string.mangabaka, R.drawable.ic_mangabaka),
	HARDCOVER(7, R.string.hardcover, R.drawable.ic_hardcover),
	MOCK(99, R.string.tracker_test_mode, R.drawable.ic_sync),
	;

	val isMock: Boolean
		get() = this == MOCK

	val isBookTracker: Boolean
		get() = this == HARDCOVER

	/**
	 * Books & novels (text sources or local EPUB/FB2) are tracked exclusively on Hardcover;
	 * manga, manhwa, manhua, webtoons & comics use the manga trackers.
	 */
	fun supportsManga(manga: Manga): Boolean {
		val isBookOrNovel = manga.isTextContent() ||
			manga.url.endsWith(".epub", ignoreCase = true) ||
			manga.url.endsWith(".fb2", ignoreCase = true)
		return if (isBookTracker) isBookOrNovel else !isBookOrNovel
	}
}
