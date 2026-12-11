package org.koitharu.kotatsu.details.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.io.File

class DetailsLocalAndIncognitoTest {

	private val remoteSource = object : MangaSource {
		override val name: String = "REMOTE_SOURCE"
	}

	private fun chapter(id: Long, number: Float, source: MangaSource) = MangaChapter(
		id = id,
		title = "Ch $number",
		number = number,
		volume = 0,
		url = if (source == LocalMangaSource) "file:///local/$id.cbz" else "/ch/$id",
		scanlator = null,
		uploadDate = 0L,
		branch = null,
		source = source,
	)

	private fun manga(source: MangaSource, chapters: List<MangaChapter>) = Manga(
		id = 100L,
		title = "Sample",
		altTitles = emptySet(),
		url = if (source == LocalMangaSource) "file:///local/sample" else "/sample",
		publicUrl = "https://example.org/sample",
		rating = -1f,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		chapters = chapters,
		source = source,
	)

	@Test
	fun `merged chapters prefer downloaded local copy over remote even when online`() {
		val remote = manga(
			source = remoteSource,
			chapters = listOf(
				chapter(1L, 1f, remoteSource),
				chapter(2L, 2f, remoteSource),
				chapter(3L, 3f, remoteSource),
			),
		)
		val local = LocalManga(
			manga = manga(
				source = LocalMangaSource,
				chapters = listOf(
					chapter(1L, 1f, LocalMangaSource),
					chapter(2L, 2f, LocalMangaSource),
				),
			),
			file = File("/local/sample"),
		)
		val details = MangaDetails(
			manga = remote,
			localManga = local,
			override = null,
			description = null,
			isLoaded = false,
		)

		assertEquals(LocalMangaSource, details.allChapters[0].source)
		assertEquals(LocalMangaSource, details.allChapters[1].source)
		assertEquals(remoteSource, details.allChapters[2].source)
	}

	@Test
	fun `resolveIncognitoOption remembers per-series no-incognito under ASK mode`() {
		// ASK + not disabled for this series -> asks
		assertEquals(
			TriStateOption.ASK,
			DetailsInteractor.resolveIncognitoOption(
				globalIncognito = false,
				isNsfw = true,
				nsfwOption = TriStateOption.ASK,
				isNsfwIncognitoDisabledForManga = false,
			),
		)
		// ASK + user previously chose "no incognito" for this series -> DISABLED without asking
		assertEquals(
			TriStateOption.DISABLED,
			DetailsInteractor.resolveIncognitoOption(
				globalIncognito = false,
				isNsfw = true,
				nsfwOption = TriStateOption.ASK,
				isNsfwIncognitoDisabledForManga = true,
			),
		)
		// Global incognito always wins even if series opted out
		assertEquals(
			TriStateOption.ENABLED,
			DetailsInteractor.resolveIncognitoOption(
				globalIncognito = true,
				isNsfw = true,
				nsfwOption = TriStateOption.ASK,
				isNsfwIncognitoDisabledForManga = true,
			),
		)
		// Explicit global ALWAYS for NSFW still enables incognito
		assertEquals(
			TriStateOption.ENABLED,
			DetailsInteractor.resolveIncognitoOption(
				globalIncognito = false,
				isNsfw = true,
				nsfwOption = TriStateOption.ENABLED,
				isNsfwIncognitoDisabledForManga = true,
			),
		)
		// SFW manga is never incognito unless global incognito is on
		assertEquals(
			TriStateOption.DISABLED,
			DetailsInteractor.resolveIncognitoOption(
				globalIncognito = false,
				isNsfw = false,
				nsfwOption = TriStateOption.ASK,
				isNsfwIncognitoDisabledForManga = false,
			),
		)
	}
}
