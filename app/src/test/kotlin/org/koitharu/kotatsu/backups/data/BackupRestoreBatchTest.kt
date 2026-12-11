package org.koitharu.kotatsu.backups.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.koitharu.kotatsu.backups.data.BackupRepository.Companion.restoreBatched
import org.koitharu.kotatsu.backups.data.BackupRepository.Companion.restoreUnbatched
import org.koitharu.kotatsu.backups.ui.restore.RestoreService
import java.text.NumberFormat
import java.util.Locale

class BackupRestoreBatchTest {

	@Test
	fun `batches commits and reports progress per batch`() = runBlocking {
		var transactions = 0
		val committed = ArrayList<Int>()
		val progressEvents = ArrayList<Int>()

		val result = (1..120).asSequence().restoreBatched(
			batchSize = 50,
			runTransaction = { action ->
				transactions++
				val staged = ArrayList<Int>()
				try {
					action()
				} finally {
					staged.clear()
				}
			},
			onItemsProcessed = { progressEvents.add(it) },
			block = { committed.add(it) },
		)

		assertEquals(3, transactions)
		assertEquals(120, result.size)
		assertTrue(result.isAllSuccess)
		assertEquals((1..120).toList(), committed)
		assertEquals(listOf(50, 100, 120), progressEvents)
	}

	@Test
	fun `failed batch rolls back and falls back to per-item transactions`() = runBlocking {
		var transactions = 0
		val committed = ArrayList<Int>()
		val progressEvents = ArrayList<Int>()

		val result = (1..12).asSequence().restoreBatched(
			batchSize = 5,
			runTransaction = { action ->
				transactions++
				val snapshot = committed.toList()
				try {
					action()
				} catch (e: Throwable) {
					committed.clear()
					committed.addAll(snapshot)
					throw e
				}
			},
			onItemsProcessed = { progressEvents.add(it) },
			block = { item ->
				if (item == 7) error("bad row $item")
				committed.add(item)
			},
		)

		// Batch 1 (1..5): 1 txn
		// Batch 2 (6..10): 1 failed batch txn + 5 per-item txns = 6 txns
		// Batch 3 (11..12): 1 txn
		assertEquals(8, transactions)
		assertEquals(12, result.size)
		assertFalse(result.isAllSuccess)
		assertEquals(1, result.failures.size)
		assertEquals("bad row 7", result.failures.single().message)
		assertEquals((1..12).filter { it != 7 }, committed)
		assertEquals(listOf(5, 10, 12), progressEvents)
	}

	@Test
	fun `single-item failing batch does not retry twice`() = runBlocking {
		var transactions = 0
		val result = sequenceOf(1).restoreBatched(
			batchSize = 50,
			runTransaction = { action ->
				transactions++
				action()
			},
			block = { error("boom") },
		)

		assertEquals(1, transactions)
		assertEquals(1, result.size)
		assertTrue(result.isAllFailed)
	}

	@Test
	fun `empty sequence executes zero transactions and zero progress callbacks`() = runBlocking {
		var transactions = 0
		val progressEvents = ArrayList<Int>()

		val result = emptySequence<Int>().restoreBatched(
			batchSize = 50,
			runTransaction = { transactions++ },
			onItemsProcessed = { progressEvents.add(it) },
			block = {},
		)

		assertEquals(0, transactions)
		assertTrue(result.isEmpty)
		assertTrue(progressEvents.isEmpty())
	}

	@Test
	fun `cancellation is rethrown immediately without fallback replay`() = runBlocking {
		var transactions = 0
		try {
			(1..10).asSequence().restoreBatched(
				batchSize = 5,
				runTransaction = { action ->
					transactions++
					action()
				},
				block = { item ->
					if (item == 3) throw CancellationException("cancelled")
				},
			)
			fail("Expected CancellationException")
		} catch (_: CancellationException) {
			assertEquals(1, transactions)
		}
	}

	@Test
	fun `unbatched restore isolates failures and emits periodic progress`() = runBlocking {
		val progressEvents = ArrayList<Int>()
		val result = (1..7).asSequence().restoreUnbatched(
			progressInterval = 3,
			onItemsProcessed = { progressEvents.add(it) },
			block = { item ->
				if (item == 4) error("bad item")
			},
		)

		assertEquals(7, result.size)
		assertEquals(1, result.failures.size)
		assertEquals(listOf(3, 6, 7), progressEvents)
	}

	@Test
	fun `notification progress text includes section name and formatted item count`() {
		val us = NumberFormat.getIntegerInstance(Locale.US)
		assertEquals("2/10", RestoreService.formatProgressText("2/10", null, 0, us))
		assertEquals("2/10 · Favourites", RestoreService.formatProgressText("2/10", "Favourites", 0, us))
		assertEquals(
			"2/10 · Favourites (1,250)",
			RestoreService.formatProgressText("2/10", "Favourites", 1250, us),
		)
	}
}
