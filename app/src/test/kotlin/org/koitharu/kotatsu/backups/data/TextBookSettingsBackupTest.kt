package org.koitharu.kotatsu.backups.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.data.model.TagBackup
import org.koitharu.kotatsu.backups.data.model.TextBookSettingsBackup
import org.koitharu.kotatsu.reader.text.TextBookSettingsEntity

class TextBookSettingsBackupTest {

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

	@Test
	fun `settings survive a round trip through the backup format as the same text`() {
		val settings = """{"fontSize":120,"font":"SERIF","customFontName":null,"fromTheFuture":{"a":[1,2]}}"""
		val original = TextBookSettingsBackup(
			manga = manga(),
			tags = setOf(TagBackup(1L, "Drama", "drama", "LOCAL")),
			settings = settings,
			version = 1,
			updatedAt = 1234L,
		)
		val text = json.encodeToString(TextBookSettingsBackup.serializer(), original)
		val back = json.decodeFromString(TextBookSettingsBackup.serializer(), text)
		assertEquals(7L, back.manga.id)
		assertEquals(1, back.tags.size)
		assertEquals(TextBookSettingsEntity(7L, settings, 1, 1234L), back.toEntity())
	}

	@Test
	fun `a backup written by a newer version with extra fields still reads`() {
		val text = """{"manga":${json.encodeToString(MangaBackup.serializer(), manga())},"tags":[],
			|"settings":"{}","version":2,"updated_at":5,"something_newer":true}""".trimMargin()
		val back = json.decodeFromString(TextBookSettingsBackup.serializer(), text)
		assertEquals(2, back.version)
		assertEquals(5L, back.updatedAt)
	}

	@Test
	fun `settings are restored when the device has none`() {
		assertTrue(TextBookSettingsBackup.isNewer(null, 0L))
	}

	@Test
	fun `only strictly newer settings replace the ones on the device`() {
		assertTrue(TextBookSettingsBackup.isNewer(100L, 101L))
		assertFalse(TextBookSettingsBackup.isNewer(100L, 100L))
		assertFalse(TextBookSettingsBackup.isNewer(100L, 99L))
	}

	@Test
	fun `restoring twice changes nothing the second time`() {
		var device: Long? = null
		fun restore(at: Long): Boolean {
			val replaced = TextBookSettingsBackup.isNewer(device, at)
			if (replaced) device = at
			return replaced
		}
		assertTrue(restore(500L))
		assertFalse(restore(500L))
		assertEquals(500L, device)
	}
}
