package org.koitharu.kotatsu.wrap.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class WrapAvailabilityTest {

	@Test
	fun availableThroughout2026() {
		assertTrue(WrapAvailability.isAvailable(LocalDate.of(2026, 1, 1)))
		assertTrue(WrapAvailability.isAvailable(LocalDate.of(2026, 12, 11)))
		assertTrue(WrapAvailability.isAvailable(LocalDate.of(2026, 12, 31)))
	}

	@Test
	fun hiddenAfter2026() {
		assertFalse(WrapAvailability.isAvailable(LocalDate.of(2027, 1, 1)))
		assertFalse(WrapAvailability.isAvailable(LocalDate.of(2028, 6, 15)))
	}

	@Test
	fun requiresAtLeastOneMonthOfStats() {
		val now = 1_800_000_000_000L
		val days29Ago = now - TimeUnit.DAYS.toMillis(29)
		val days30Ago = now - TimeUnit.DAYS.toMillis(30)
		val dec2026 = LocalDate.of(2026, 12, 11)

		assertFalse(WrapAvailability.hasEnoughStats(null, now))
		assertFalse(WrapAvailability.hasEnoughStats(0L, now))
		assertFalse(WrapAvailability.hasEnoughStats(days29Ago, now))
		assertTrue(WrapAvailability.hasEnoughStats(days30Ago, now))

		assertFalse(WrapAvailability.isAvailableForUser(days29Ago, dec2026, now))
		assertTrue(WrapAvailability.isAvailableForUser(days30Ago, dec2026, now))
	}

	@Test
	fun popupShownOnlyOnceIn2026WithEnoughStatsAndNeverAfter() {
		val now = 1_800_000_000_000L
		val days45Ago = now - TimeUnit.DAYS.toMillis(45)
		val days10Ago = now - TimeUnit.DAYS.toMillis(10)
		val dec2026 = LocalDate.of(2026, 12, 11)
		val jan2027 = LocalDate.of(2027, 1, 1)

		assertTrue(WrapAvailability.shouldShowPopup(seenYear = 0, earliestSessionMs = days45Ago, today = dec2026, nowMs = now))
		assertTrue(WrapAvailability.shouldShowPopup(seenYear = 2025, earliestSessionMs = days45Ago, today = dec2026, nowMs = now))
		assertFalse(WrapAvailability.shouldShowPopup(seenYear = 2026, earliestSessionMs = days45Ago, today = dec2026, nowMs = now))
		assertFalse(WrapAvailability.shouldShowPopup(seenYear = 0, earliestSessionMs = days10Ago, today = dec2026, nowMs = now))
		assertFalse(WrapAvailability.shouldShowPopup(seenYear = 0, earliestSessionMs = null, today = dec2026, nowMs = now))
		assertFalse(WrapAvailability.shouldShowPopup(seenYear = 0, earliestSessionMs = days45Ago, today = jan2027, nowMs = now))
	}
}
