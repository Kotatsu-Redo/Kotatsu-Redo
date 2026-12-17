package org.koitharu.kotatsu.sourcescore.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryEntity
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryItem
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings

class CommentHistoryLogicTest {

	@Test
	fun `chapter key formatting preserves whole and fractional chapters`() {
		assertNull(CommunityCommentHistoryRepository.formatChapterNumber(null))
		assertNull(CommunityCommentHistoryRepository.formatChapterNumber(0L))
		assertNull(CommunityCommentHistoryRepository.formatChapterNumber(-100L))
		assertEquals("1", CommunityCommentHistoryRepository.formatChapterNumber(100L))
		assertEquals("42", CommunityCommentHistoryRepository.formatChapterNumber(4200L))
		assertEquals("12.5", CommunityCommentHistoryRepository.formatChapterNumber(1250L))
		assertEquals("12.05", CommunityCommentHistoryRepository.formatChapterNumber(1205L))
	}

	@Test
	fun `account scope isolates servers and identities without leaking raw secret`() {
		val secretA = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
		val secretB = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"
		val scopeA1 = CommunitySettings.computeAccountScope("https://a.example/", secretA)
		val scopeA2 = CommunitySettings.computeAccountScope("https://a.example", secretA)
		val scopeB = CommunitySettings.computeAccountScope("https://a.example", secretB)
		val scopeOtherServer = CommunitySettings.computeAccountScope("https://b.example", secretA)

		assertEquals(scopeA1, scopeA2)
		assertNotEquals(scopeA1, scopeB)
		assertNotEquals(scopeA1, scopeOtherServer)
		assertFalse(scopeA1.contains("AAAA"))
	}

	@Test
	fun `timestamp parsing falls back safely on malformed values`() {
		assertEquals(1_700_000_000_000L, CommunityCommentHistoryRepository.parseCreatedAtMs("not-a-date", 1_700_000_000_000L))
		assertEquals(1_700_000_000_000L, CommunityCommentHistoryRepository.parseCreatedAtMs("", 1_700_000_000_000L))
		assertTrue(CommunityCommentHistoryRepository.parseCreatedAtMs("2026-12-17T03:00:00Z", 0L) > 0L)
	}

	@Test
	fun `history item state flags distinguish posted, own reply, received reply, unread, and deleted`() {
		val base = CommentHistoryEntity(
			accountScope = "scope1",
			commentId = "c1",
			workId = "w1",
			chapterId = 4200L,
			parentId = null,
			kind = CommentHistoryEntity.KIND_POSTED,
			author = "reader#1234",
			avatar = null,
			body = "Great chapter!",
			preview = null,
			isSpoiler = false,
			createdAt = "2026-12-17T03:00:00Z",
			createdAtMs = 1L,
			up = 3,
			down = 0,
			deleted = false,
			readAt = 1L,
			lastSyncedAt = 1L,
			chapterLabel = null,
		)
		val postedRoot = CommentHistoryItem(base, "Series", null, 10L, "SRC")
		assertTrue(postedRoot.isPosted)
		assertFalse(postedRoot.isOwnReply)
		assertFalse(postedRoot.isReceivedReply)
		assertFalse(postedRoot.isUnread)

		val ownReply = postedRoot.copy(entry = base.copy(parentId = "p0"))
		assertTrue(ownReply.isOwnReply)
		assertFalse(ownReply.isUnread)

		val unreadReply = postedRoot.copy(
			entry = base.copy(kind = CommentHistoryEntity.KIND_RECEIVED, readAt = null),
		)
		assertTrue(unreadReply.isReceivedReply)
		assertTrue(unreadReply.isUnread)

		val deletedReply = unreadReply.copy(entry = unreadReply.entry.copy(deleted = true))
		assertFalse(deletedReply.isUnread)
	}
}
