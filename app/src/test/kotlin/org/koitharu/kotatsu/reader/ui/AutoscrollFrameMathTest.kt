package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoscrollFrameMathTest {

	private val frame60Hz = 16_666_667L

	private fun AutoscrollFrameMath.easedIn(): AutoscrollFrameMath {
		repeat(40) { step(frame60Hz, true) }
		return this
	}

	@Test
	fun subPixelAccumulationFollowsVelocityTimesTime() {
		val math = AutoscrollFrameMath().apply { velocity = 30f } // half a pixel per frame
		math.easedIn()
		var total = 0
		repeat(1200) { total += math.step(frame60Hz, true) }
		assertEquals(30f * 1200 * 0.016666667f, total.toFloat(), 1f)
	}

	@Test
	fun unevenFramesStillSumToVelocityTimesTime() {
		val math = AutoscrollFrameMath().apply { velocity = 777f }.easedIn()
		var total = 0
		var nanos = 0L
		val frames = longArrayOf(8_300_000L, 16_600_000L, 33_000_000L, 11_000_000L, 25_000_000L)
		repeat(2000) {
			val f = frames[it % frames.size]
			nanos += f
			total += math.step(f, true)
		}
		assertEquals(777f * nanos / 1e9f, total.toFloat(), 1f)
	}

	@Test
	fun stallIsCappedAt50Ms() {
		val math = AutoscrollFrameMath().apply { velocity = 1000f }.easedIn()
		val pixels = math.step(2_000_000_000L, true)
		assertTrue("moved $pixels", pixels <= 51)
	}

	@Test
	fun nothingMovesWhileNotMoving() {
		val math = AutoscrollFrameMath().apply { velocity = 1000f }.easedIn()
		repeat(10) { assertEquals(0, math.step(frame60Hz, false)) }
	}

	@Test
	fun easeInNeverFallsAndReachesFullSpeed() {
		var previous = -1f
		var t = 0f
		while (t <= 600f) {
			val factor = AutoscrollFrameMath.easeFactor(t)
			assertTrue(factor in 0f..1f)
			assertTrue("fell at $t", factor >= previous)
			previous = factor
			t += 1f
		}
		assertEquals(0f, AutoscrollFrameMath.easeFactor(0f), 0f)
		assertEquals(1f, AutoscrollFrameMath.easeFactor(400f), 0f)
	}

	@Test
	fun movementAfterAHoldStartsFromZeroAndOnlyGrows() {
		val math = AutoscrollFrameMath().apply { velocity = 100_000f }.easedIn()
		math.step(frame60Hz, false)
		var previous = 0
		var elapsedMs = 0f
		repeat(30) {
			val pixels = math.step(1_000_000L, true) // 1 ms frames
			elapsedMs += 1f
			// whole pixels, so one of slack for the carried fraction
			assertTrue("fell at $elapsedMs: $pixels < $previous", pixels >= previous - 1)
			previous = maxOf(previous, pixels)
		}
		// 30 ms in, nowhere near full speed (100 px per ms)
		assertTrue(previous < 10)
		var late = 0
		repeat(500) { late = math.step(1_000_000L, true) }
		assertEquals(100, late)
	}
}
