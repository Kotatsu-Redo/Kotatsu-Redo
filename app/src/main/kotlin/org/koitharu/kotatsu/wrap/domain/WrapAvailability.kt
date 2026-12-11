package org.koitharu.kotatsu.wrap.domain

import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Single source of truth for the 2026 Reading Wrap availability.
 *
 * The one-time launch popup and every Wrap banner/entry:
 * - Only appear once the user has at least 1 month ([MIN_STATS_DAYS] days) of recorded stats.
 * - Automatically hide once 2026 ends (starting January 1, 2027).
 */
object WrapAvailability {

	const val WRAP_YEAR = 2026
	const val MIN_STATS_DAYS = 30L

	private val MIN_STATS_MILLIS = TimeUnit.DAYS.toMillis(MIN_STATS_DAYS)

	fun isAvailable(today: LocalDate = LocalDate.now()): Boolean = today.year <= WRAP_YEAR

	fun hasEnoughStats(
		earliestSessionMs: Long?,
		nowMs: Long = System.currentTimeMillis(),
	): Boolean {
		if (earliestSessionMs == null || earliestSessionMs <= 0L) return false
		return (nowMs - earliestSessionMs) >= MIN_STATS_MILLIS
	}

	fun isAvailableForUser(
		earliestSessionMs: Long?,
		today: LocalDate = LocalDate.now(),
		nowMs: Long = System.currentTimeMillis(),
	): Boolean = isAvailable(today) && hasEnoughStats(earliestSessionMs, nowMs)

	fun shouldShowPopup(
		seenYear: Int,
		earliestSessionMs: Long?,
		today: LocalDate = LocalDate.now(),
		nowMs: Long = System.currentTimeMillis(),
	): Boolean = isAvailableForUser(earliestSessionMs, today, nowMs) && seenYear < WRAP_YEAR
}
