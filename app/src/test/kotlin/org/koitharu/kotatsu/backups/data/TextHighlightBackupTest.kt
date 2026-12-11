package org.koitharu.kotatsu.backups.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.data.model.TagBackup
import org.koitharu.kotatsu.backups.data.model.TextHighlightBackup
import org.koitharu.kotatsu.reader.text.highlight.TextHighlightEntity

class TextHighlightBackupTest {

	// The same settings the repository reads and writes backups with
	private val json = Json {
		allowSpecialFloatingPointValues = true
		coerceInputValues = true
		encodeDefaults = true
		ignoreUnknownKeys = true
		useAlternativeNames = false
	}

	private fun manga() = MangaBackup(
		id = 7L,
		title = "A book",
		url = "/book",
		publicUrl = "https://example.org/book",
		coverUrl = "https://example.org/cover.jpg",
		source = "LOCAL",
	)

	private fun highlight(
		chapter: Long = 1L,
		startBlock: Int = 2,
		startOffset: Int = 3,
		endBlock: Int = 2,
		endOffset: Int = 9,
		note: String? = null,
	) = TextHighlightBackup.Highlight(
		chapterId = chapter,
		startBlock = startBlock,
		startOffset = startOffset,
		endBlock = endBlock,
		endOffset = endOffset,
		color = 1,
		note = note,
		quote = "some words",
		createdAt = 1000L,
	)

	private fun entity(h: TextHighlightBackup.Highlight, id: Long, note: String?) =
		h.toEntity(7L).copy(id = id, note = note)

	@Test
	fun `a highlight survives a round trip through the backup format`() {
		val original = TextHighlightBackup(
			manga = manga(),
			tags = setOf(TagBackup(1L, "Drama", "drama", "LOCAL")),
			highlights = listOf(highlight(note = "a note, with \"quotes\""), highlight(chapter = 2L)),
		)
		val text = json.encodeToString(TextHighlightBackup.serializer(), original)
		val back = json.decodeFromString(TextHighlightBackup.serializer(), text)
		assertEquals(7L, back.manga.id)
		assertEquals(1, back.tags.size)
		assertEquals(2, back.highlights.size)
		val first = back.highlights[0].toEntity(7L)
		assertEquals(original.highlights[0].toEntity(7L), first)
		assertEquals("a note, with \"quotes\"", first.note)
		assertEquals(0L, first.id)
	}

	@Test
	fun `a highlight without a note reads back without one`() {
		val text = """{"manga":${json.encodeToString(MangaBackup.serializer(), manga())},"tags":[],
			|"highlights":[{"chapter_id":1,"start_block":0,"start_offset":0,"end_block":0,"end_offset":4,
			|"color":0,"quote":"word","created_at":5,"something_newer":true}]}""".trimMargin()
		val back = json.decodeFromString(TextHighlightBackup.serializer(), text)
		assertNull(back.highlights.single().note)
	}

	@Test
	fun `a highlight already here is not added again, whatever else differs`() {
		val incoming = listOf(highlight(note = "from the backup"))
		val existing = listOf(entity(highlight(), id = 5L, note = "edited since"))
		assertTrue(TextHighlightBackup.newOnes(7L, existing, incoming).isEmpty())
	}

	@Test
	fun `restoring twice adds nothing the second time`() {
		val incoming = listOf(highlight(), highlight(chapter = 2L))
		val first = TextHighlightBackup.newOnes(7L, emptyList(), incoming)
		assertEquals(2, first.size)
		val second = TextHighlightBackup.newOnes(7L, first.mapIndexed { i, e -> e.copy(id = i + 1L) }, incoming)
		assertTrue(second.isEmpty())
	}

	@Test
	fun `a different title, chapter or range is another highlight`() {
		val existing = listOf(entity(highlight(), id = 1L, note = null))
		val incoming = listOf(
			highlight(chapter = 2L),
			highlight(startBlock = 3),
			highlight(startOffset = 4),
			highlight(endBlock = 3),
			highlight(endOffset = 10),
		)
		assertEquals(5, TextHighlightBackup.newOnes(7L, existing, incoming).size)
		// the same range on another title
		assertEquals(1, TextHighlightBackup.newOnes(8L, existing, listOf(highlight())).size)
	}

	@Test
	fun `a range listed twice in one backup is added once`() {
		val added = TextHighlightBackup.newOnes(7L, emptyList(), listOf(highlight(), highlight(note = "dup")))
		assertEquals(1, added.size)
		assertEquals(7L, added.single().mangaId)
	}

	@Test
	fun `entities rebuilt from the backup get a fresh id`() {
		val e = TextHighlightEntity(
			id = 0L, mangaId = 7L, chapterId = 1L, startBlock = 0, startOffset = 0, endBlock = 0, endOffset = 3,
			color = 2, note = null, quote = "abc", createdAt = 4L,
		)
		val h = TextHighlightBackup.Highlight(1L, 0, 0, 0, 3, 2, null, "abc", 4L)
		assertEquals(e, h.toEntity(7L))
	}
}
