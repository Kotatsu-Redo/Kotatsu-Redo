package org.koitharu.kotatsu.reader.domain.pace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoscrollPaceTest {

	@Test
	fun `webtoon velocity is the rate times the width`() {
		assertEquals(450f, AutoscrollPace.webtoonVelocity(0.5, 900, 100f, 3000f)!!, 0.01f)
	}

	@Test
	fun `webtoon velocity follows a change of width`() {
		val portrait = AutoscrollPace.webtoonVelocity(0.4, 1000, 10f, 5000f)!!
		val landscape = AutoscrollPace.webtoonVelocity(0.4, 2000, 10f, 5000f)!!
		assertEquals(portrait * 2, landscape, 0.01f)
	}

	@Test
	fun `webtoon velocity stays within what the slider can make`() {
		assertEquals(80f, AutoscrollPace.webtoonVelocity(0.01, 1000, 80f, 2000f)!!, 0.01f)
		assertEquals(2000f, AutoscrollPace.webtoonVelocity(5.0, 1000, 80f, 2000f)!!, 0.01f)
	}

	@Test
	fun `webtoon velocity is nothing without a width or a rate`() {
		assertNull(AutoscrollPace.webtoonVelocity(0.5, 0, 80f, 2000f))
		assertNull(AutoscrollPace.webtoonVelocity(0.0, 1000, 80f, 2000f))
		assertNull(AutoscrollPace.webtoonVelocity(Double.NaN, 1000, 80f, 2000f))
	}

	@Test
	fun `paged delay is the seconds in milliseconds`() {
		assertEquals(7_400L, AutoscrollPace.pagedDelayMs(7.4))
	}

	@Test
	fun `paged delay is kept between one and sixty seconds`() {
		assertEquals(1_000L, AutoscrollPace.pagedDelayMs(0.2))
		assertEquals(60_000L, AutoscrollPace.pagedDelayMs(300.0))
		assertEquals(1_000L, AutoscrollPace.pagedDelayMs(Double.NaN))
	}

	@Test
	fun `a pace that is not ready reports how far along it is`() {
		val reading = AutoscrollPace.reading(value = 0.3, isReady = false, count = 9, need = 15)
		assertNull(reading.value)
		assertFalse(reading.isReady)
		assertEquals(9, reading.have)
		assertEquals(15, reading.need)
	}

	@Test
	fun `enough windows from too few chapters never reads as complete`() {
		val reading = AutoscrollPace.reading(value = 0.3, isReady = false, count = 20, need = 15)
		assertFalse(reading.isReady)
		assertEquals(14, reading.have)
	}

	@Test
	fun `a ready pace carries its value`() {
		val reading = AutoscrollPace.reading(value = 6.5, isReady = true, count = 30, need = 25)
		assertTrue(reading.isReady)
		assertEquals(6.5, reading.value!!, 0.0001)
		assertEquals(25, reading.have)
	}

	@Test
	fun `nothing learned yet is zero of the total`() {
		val reading = AutoscrollPace.reading(value = null, isReady = false, count = 0, need = 25)
		assertFalse(reading.isReady)
		assertEquals(0, reading.have)
	}
}
