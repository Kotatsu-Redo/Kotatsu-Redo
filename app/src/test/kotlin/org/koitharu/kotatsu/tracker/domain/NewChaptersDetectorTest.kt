package org.koitharu.kotatsu.tracker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.tracker.domain.NewChaptersDetector.Anchor
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import java.time.Instant
import java.util.concurrent.TimeUnit

class NewChaptersDetectorTest {

	private val now = TimeUnit.DAYS.toMillis(20_000)

	private val source = object : MangaSource {
		override val name = "TEST"
	}

	private fun daysAgo(days: Int) = now - TimeUnit.DAYS.toMillis(days.toLong())

	private fun chapter(
		number: Float,
		branch: String? = A,
		id: Long = id(number, branch),
		date: Long = daysAgo(10),
		volume: Int = 0,
	) = MangaChapter(
		id = id,
		title = null,
		number = number,
		volume = volume,
		url = "/$branch/$number",
		scanlator = null,
		uploadDate = date,
		branch = branch,
		source = source,
	)

	private fun id(number: Float, branch: String? = A) = (branch.hashCode().toLong() shl 20) + (number * 10).toLong()

	private fun chapters(numbers: IntRange, branch: String? = A) = numbers.map { chapter(it.toFloat(), branch) }

	private fun manga(vararg chapters: List<MangaChapter>) = Manga(
		id = 1L,
		title = "Sample",
		altTitles = emptySet(),
		url = "/sample",
		publicUrl = "https://example.org/sample",
		rating = -1f,
		contentRating = null,
		coverUrl = null,
		tags = emptySet(),
		state = null,
		authors = emptySet(),
		chapters = chapters.toList().flatten(),
		source = source,
	)

	private fun track(manga: Manga, lastChapterId: Long, date: Long = daysAgo(10), lastNumber: Float = 0f) = MangaTracking(
		manga = manga,
		lastChapterId = lastChapterId,
		lastCheck = null,
		lastChapterDate = if (date > 0L) Instant.ofEpochMilli(date) else null,
		newChapters = 0,
		lastNumber = lastNumber,
	)

	private fun detect(
		track: MangaTracking,
		manga: Manga,
		branch: String? = A,
		history: Long = 0L,
		read: Int = 0,
	) = NewChaptersDetector.detect(track, manga, branch, history, now) { read }

	private fun NewChaptersDetector.Result.found() = updates.newChapters.map { it.branch to it.number }

	// The translation being read

	@Test
	fun `chapters after the last known one are new`() {
		val result = detect(track(manga(), id(3f)), manga(chapters(1..5)))
		assertEquals(Anchor.CHAPTER_ID, result.anchor)
		assertEquals(listOf(A to 4f, A to 5f), result.found())
	}

	@Test
	fun `nothing is new if nothing was added`() {
		val result = detect(track(manga(), id(5f)), manga(chapters(1..5)))
		assertTrue(result.updates.isValid)
		assertEquals(emptyList<Any>(), result.found())
	}

	@Test
	fun `the first check is silent for a manga that was never read`() {
		val result = detect(track(manga(), 0L), manga(chapters(1..5)))
		assertEquals(Anchor.NO_BASELINE, result.anchor)
		assertFalse(result.updates.isValid)
		assertEquals(emptyList<Any>(), result.found())
	}

	@Test
	fun `the first check starts from where the user is`() {
		val result = detect(track(manga(), 0L), manga(chapters(1..5)), history = id(4f), read = 4)
		assertEquals(listOf(A to 5f), result.found())
	}

	@Test
	fun `dates decide if the source has replaced its ids`() {
		val fresh = manga(chapters(1..5) + chapter(6f, date = daysAgo(1)))
		val result = detect(track(manga(), lastChapterId = 777L), fresh)
		assertEquals(Anchor.DATE, result.anchor)
		assertEquals(listOf(A to 6f), result.found())
	}

	@Test
	fun `the reading position decides if there are neither ids nor dates`() {
		val fresh = manga((1..5).map { chapter(it.toFloat(), date = 0L) })
		val result = detect(track(manga(), lastChapterId = 777L, date = 0L), fresh, history = id(4f), read = 4)
		assertEquals(Anchor.HISTORY, result.anchor)
		assertEquals(listOf(A to 5f), result.found())
	}

	@Test
	fun `it is silent if there is nothing to compare to`() {
		val result = detect(track(manga(), lastChapterId = 777L, date = 0L), manga(chapters(1..5)))
		assertEquals(Anchor.NONE, result.anchor)
		assertFalse(result.updates.isValid)
	}

	@Test
	fun `an empty list is not an update`() {
		assertFalse(detect(track(manga(), id(5f)), manga()).updates.isValid)
	}

	@Test
	fun `read chapters and those older than 90 days are not reported`() {
		val fresh = manga(chapters(1..3) + chapter(4f) + chapter(5f, date = daysAgo(91)) + chapter(6f, date = 0L))
		val result = detect(track(manga(), id(3f)), fresh, read = 4)
		assertEquals(listOf(A to 6f), result.found())
		assertEquals(listOf(4f, 5f), result.dropped.map { it.number })
	}

	// Other translations

	@Test
	fun `languages are told from group names`() {
		assertEquals("en", OtherTranslations.languageOf("English"))
		assertEquals("ja", OtherTranslations.languageOf("Japanese Chapters"))
		assertEquals("fr", OtherTranslations.languageOf("Français (2)"))
		assertNull(OtherTranslations.languageOf("English Breakfast Scans"))
		assertNull(OtherTranslations.languageOf("(raw)"))
		assertNull(OtherTranslations.languageOf(null))
	}

	@Test
	fun `chapters without numbers are not compared`() {
		assertFalse(OtherTranslations.hasUsableNumbers((1..5L).map { chapter(0f, id = it) }))
		assertFalse(OtherTranslations.hasUsableNumbers(emptyList()))
	}

	// What is left to read

	private fun left(manga: Manga, at: Long, new: Int) = NewChaptersDetector.countAfterReading(manga, A, at, new)

	@Test
	fun `reading new chapters counts them down`() {
		val manga = manga(chapters(1..10))
		assertEquals(3, left(manga, at = id(5f), new = 3))
		assertEquals(2, left(manga, at = id(8f), new = 3))
		assertEquals(0, left(manga, at = id(10f), new = 3))
		assertEquals(0, left(manga, at = id(5f), new = 0))
		assertEquals(3, left(manga, at = 777L, new = 3))
	}

	private companion object {

		const val A = "Alpha Scans"
	}
}
