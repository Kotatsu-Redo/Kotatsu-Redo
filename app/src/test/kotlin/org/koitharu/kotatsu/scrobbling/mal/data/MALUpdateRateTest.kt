package org.koitharu.kotatsu.scrobbling.mal.data

import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus

class MALUpdateRateTest {

	private fun FormBody.toMap(): Map<String, String> = (0 until size).associate { i ->
		name(i) to value(i)
	}

	@Test
	fun buildUpdateRateUsesPatchAndRoundsScoreWithoutWipingComments() {
		val request = MALRepository.buildUpdateRateRequest(
			rateId = 13,
			rating = 6.999f,
			status = "reading",
			comment = null,
		)
		assertEquals("PATCH", request.method)
		assertEquals("https://api.myanimelist.net/v2/manga/13/my_list_status", request.url.toString())
		val fields = (request.body as FormBody).toMap()
		assertEquals("reading", fields["status"])
		assertEquals("false", fields["is_rereading"])
		assertEquals("7", fields["score"])
		assertFalse("comments should be omitted when null", fields.containsKey("comments"))
	}

	@Test
	fun buildUpdateRateHandlesRereadingAndNullStatus() {
		val rereadingReq = MALRepository.buildUpdateRateRequest(
			rateId = 2,
			rating = 10f,
			status = MALRepository.STATUS_REREADING,
			comment = "Masterpiece",
		)
		val rereadingFields = (rereadingReq.body as FormBody).toMap()
		assertEquals("reading", rereadingFields["status"])
		assertEquals("true", rereadingFields["is_rereading"])
		assertEquals("10", rereadingFields["score"])
		assertEquals("Masterpiece", rereadingFields["comments"])

		val nullStatusReq = MALRepository.buildUpdateRateRequest(
			rateId = 2,
			rating = 8f,
			status = null,
			comment = null,
		)
		val nullFields = (nullStatusReq.body as FormBody).toMap()
		assertFalse("status must not be sent as literal 'null'", nullFields.containsKey("status"))
		assertFalse(nullFields.containsKey("is_rereading"))
		assertEquals("8", nullFields["score"])
	}

	@Test
	fun parseRateEntityMapsRereadingAndNormalizedScore() {
		val json = JSONObject(
			"""
			{
				"status": "reading",
				"is_rereading": true,
				"score": 8,
				"num_chapters_read": 42,
				"comments": null
			}
			""".trimIndent(),
		)
		val entity = MALRepository.parseRateEntity(json, mangaId = 100L, scrobblerMangaId = 2L)
		assertEquals(ScrobblerService.MAL.id, entity.scrobbler)
		assertEquals(2, entity.id)
		assertEquals(100L, entity.mangaId)
		assertEquals(MALRepository.STATUS_REREADING, entity.status)
		assertEquals(42, entity.chapter)
		assertEquals(0.8f, entity.rating, 0.001f)
		assertNull(entity.comment)
	}

	@Test
	fun scrobblingInfoDiffDifferentiatesEntriesOnSameScrobbler() {
		val first = ScrobblingInfo(
			scrobbler = ScrobblerService.MAL,
			mangaId = 1L,
			targetId = 13L,
			status = ScrobblingStatus.READING,
			chapter = 10,
			comment = null,
			rating = 0.8f,
			title = "One Piece",
			coverUrl = "",
			description = null,
			externalUrl = "",
		)
		val second = first.copy(mangaId = 2L, targetId = 2L, title = "Berserk")
		val updatedFirst = first.copy(rating = 0.9f, status = ScrobblingStatus.COMPLETED)

		assertFalse(first.areItemsTheSame(second))
		assertTrue(first.areItemsTheSame(updatedFirst))
	}
}
