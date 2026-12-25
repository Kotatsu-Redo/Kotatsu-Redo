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
import org.koitharu.kotatsu.tracker.domain.ReleaseSimulator.Scenario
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
		all: Boolean = false,
	) = NewChaptersDetector.detect(track, manga, branch, history, all, now) { read }

	private fun NewChaptersDetector.Result.found() = updates.newChapters.map { it.branch to it.number }

	private fun simulate(manga: Manga, scenario: Scenario, all: Boolean, branch: String? = A) = detect(
		track = ReleaseSimulator.trackAfterCheck(manga, branch),
		manga = ReleaseSimulator.release(manga, branch, scenario, now) { null },
		branch = branch,
		all = all,
	)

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
		assertFalse(detect(track(manga(), id(5f)), manga(), all = true).updates.isValid)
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
	fun `other translations are ignored unless asked for`() {
		val result = detect(track(manga(), id(5f)), manga(chapters(1..5), chapters(1..8, B)))
		assertEquals(emptyList<Any>(), result.found())
		assertEquals(0f, result.updates.lastNumber)
	}

	@Test
	fun `another translation that is ahead is reported`() {
		val fresh = manga(chapters(1..5), chapters(1..7, B))
		val result = detect(track(manga(), id(5f), lastNumber = 6f), fresh, all = true)
		assertEquals(listOf(B to 7f), result.found())
		assertEquals(7f, result.updates.lastNumber)
	}

	@Test
	fun `a chapter in several translations is reported once, own translation first`() {
		val fresh = manga(chapters(1..6), chapters(5..7, B), chapters(1..7, C))
		val result = detect(track(manga(), id(5f), lastNumber = 5f), fresh, all = true)
		assertEquals(listOf(A to 6f, C to 7f), result.found())
	}

	@Test
	fun `another translation catching up is not reported`() {
		val fresh = manga(chapters(1..5), chapters(1..4, B))
		assertEquals(emptyList<Any>(), detect(track(manga(), id(5f), lastNumber = 5f), fresh, all = true).found())
	}

	@Test
	fun `own translation is reported even after another had the chapter, but not counted twice`() {
		val fresh = manga(chapters(1..6), chapters(1..6, B))
		val result = detect(track(manga(), id(5f), lastNumber = 6f), fresh, all = true)
		assertEquals(listOf(A to 6f), result.found())
		assertEquals(1, result.updates.alreadyCounted)
	}

	@Test
	fun `when first turned on, what is ahead is reported only for a manga being read`() {
		val fresh = manga(chapters(1..5), chapters(1..7, B))
		val reading = detect(track(manga(), id(5f)), fresh, history = id(3f), read = 3, all = true)
		assertEquals(listOf(B to 6f, B to 7f), reading.found())
		val notReading = detect(track(manga(), id(5f)), fresh, all = true)
		assertEquals(emptyList<Any>(), notReading.found())
		assertEquals(7f, notReading.updates.lastNumber)
	}

	@Test
	fun `what was read elsewhere is not reported from another translation`() {
		val fresh = manga(chapters(1..5), chapters(1..8, B))
		val result = detect(track(manga(), id(5f), lastNumber = 5f), fresh, read = 7, all = true)
		assertEquals(listOf(B to 8f), result.found())
	}

	@Test
	fun `translations into another language are left out`() {
		val fresh = manga(chapters(1..5, "English"), chapters(1..8, "Español"), chapters(1..6, "English (1)"))
		val result = detect(track(manga(), id(5f, "English"), lastNumber = 5f), fresh, branch = "English", all = true)
		assertEquals(listOf("English (1)" to 6f), result.found())
	}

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
	fun `numbers that start over in each volume are not compared`() {
		fun volumes(branch: String) = (1..10).map { chapter(it.toFloat(), branch, id = it + 100L * branch.length, volume = 1) } +
			chapter(1f, branch, id = 50L + 100L * branch.length, volume = 2)
		assertFalse(OtherTranslations.hasUsableNumbers(volumes(A)))
		val fresh = manga(volumes(A), chapters(1..12, B))
		val result = detect(track(manga(), volumes(A).last().id), fresh, all = true)
		assertTrue(result.updates.isValid)
		assertEquals(emptyList<Any>(), result.found())
	}

	@Test
	fun `chapters without numbers are not compared`() {
		assertFalse(OtherTranslations.hasUsableNumbers((1..5L).map { chapter(0f, id = it) }))
		assertFalse(OtherTranslations.hasUsableNumbers(emptyList()))
	}

	// What is left to read

	private fun left(manga: Manga, at: Long, new: Int, lastNumber: Float = 0f, branch: String? = A) =
		NewChaptersDetector.countAfterReading(track(manga, 0L, lastNumber = lastNumber), manga, branch, at, new)

	@Test
	fun `reading new chapters counts them down`() {
		val manga = manga(chapters(1..10))
		assertEquals(3, left(manga, at = id(5f), new = 3))
		assertEquals(2, left(manga, at = id(8f), new = 3))
		assertEquals(0, left(manga, at = id(10f), new = 3))
		assertEquals(0, left(manga, at = id(5f), new = 0))
		assertEquals(3, left(manga, at = 777L, new = 3))
	}

	@Test
	fun `finishing own translation leaves what others are ahead`() {
		val manga = manga(chapters(1..10), chapters(1..12, B))
		assertEquals(2, left(manga, at = id(10f), new = 3, lastNumber = 12f))
		assertEquals(3, left(manga, at = id(5f), new = 3, lastNumber = 12f))
		assertEquals(1, left(manga, at = id(11f, B), new = 3, lastNumber = 12f, branch = B))
		assertEquals(0, left(manga, at = id(12f, B), new = 3, lastNumber = 12f, branch = B))
	}

	@Test
	fun `chapters not reported yet are not counted as left`() {
		val manga = manga(chapters(1..10), chapters(1..12, B))
		assertEquals(1, left(manga, at = id(10f), new = 5, lastNumber = 11f))
	}

	@Test
	fun `no more is left than there was`() {
		val manga = manga(chapters(1..10), chapters(1..14, B))
		assertEquals(1, left(manga, at = id(5f), new = 1, lastNumber = 14f))
		assertEquals(1, left(manga, at = id(10f), new = 1, lastNumber = 14f))
	}

	// Simulated releases

	@Test
	fun `a simulated release is noticed`() {
		val manga = manga(chapters(1..5), chapters(1..7, B))
		for (all in listOf(false, true)) {
			assertEquals(listOf(A to 6f), simulate(manga, Scenario.SAME_TRANSLATION, all).found())
			assertEquals(emptyList<Any>(), simulate(manga, Scenario.KNOWN_CHAPTER, all).found())
		}
		assertEquals(emptyList<Any>(), simulate(manga, Scenario.OTHER_TRANSLATION, all = false).found())
		assertEquals(
			listOf(ReleaseSimulator.TRANSLATION to 8f),
			simulate(manga, Scenario.OTHER_TRANSLATION, all = true).found(),
		)
	}

	@Test
	fun `a simulated release works without chapter numbers or translations`() {
		val manga = manga((1..5L).map { chapter(0f, branch = null, id = it) })
		assertEquals(1, simulate(manga, Scenario.SAME_TRANSLATION, all = true, branch = null).found().size)
		assertEquals(0, simulate(manga, Scenario.OTHER_TRANSLATION, all = true, branch = null).found().size)
	}

	@Test
	fun `releases over several weeks are each reported once`() {
		var manga = manga(chapters(1..5), chapters(1..5, B))
		var track = ReleaseSimulator.trackAfterCheck(manga, A)
		var counter = 0
		fun release(number: Float, branch: String): List<Pair<String?, Float>> {
			manga = manga.copy(chapters = manga.chapters.orEmpty() + chapter(number, branch, date = now))
			val updates = detect(track, manga, history = id(5f), read = 5, all = true).updates
			counter += updates.newChapters.size - updates.alreadyCounted
			track = track.copy(lastChapterId = manga.getChapters(A).last().id, lastNumber = updates.lastNumber)
			return updates.newChapters.map { it.branch to it.number }
		}
		assertEquals(listOf(B to 6f), release(6f, B))
		assertEquals(emptyList<Any>(), release(6f, C))
		assertEquals(listOf(B to 7f), release(7f, B))
		assertEquals(listOf(A to 6f), release(6f, A))
		assertEquals(2, counter)
		assertEquals(listOf(A to 7f), release(7f, A))
		assertEquals(listOf(A to 8f), release(8f, A))
		assertEquals(emptyList<Any>(), release(8f, B))
		assertEquals(3, counter)
	}

	private companion object {

		const val A = "Alpha Scans"
		const val B = "Beta Scans"
		const val C = "Gamma Scans"
	}
}
