package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderRefreshRateControllerTest {

	@Test
	fun `120 Hz display selects exact integer VSYNC divisors across velocity tiers`() {
		assertEquals(24f, ReaderRefreshRateController.selectAutoscrollHz(15f, 120f))
		assertEquals(24f, ReaderRefreshRateController.selectAutoscrollHz(24f, 120f))
		assertEquals(30f, ReaderRefreshRateController.selectAutoscrollHz(30f, 120f))
		assertEquals(40f, ReaderRefreshRateController.selectAutoscrollHz(50f, 120f))
		assertEquals(60f, ReaderRefreshRateController.selectAutoscrollHz(100f, 120f))
		assertEquals(60f, ReaderRefreshRateController.selectAutoscrollHz(160f, 120f))
		assertEquals(0f, ReaderRefreshRateController.selectAutoscrollHz(200f, 120f))
	}

	@Test
	fun `90 Hz display avoids 40 Hz pulldown judder and picks 30 or 45 Hz`() {
		assertEquals(30f, ReaderRefreshRateController.selectAutoscrollHz(20f, 90f))
		assertEquals(30f, ReaderRefreshRateController.selectAutoscrollHz(35f, 90f))
		assertEquals(45f, ReaderRefreshRateController.selectAutoscrollHz(50f, 90f))
		assertEquals(0f, ReaderRefreshRateController.selectAutoscrollHz(100f, 90f))
	}

	@Test
	fun `60 Hz display drops to 30 Hz for slow crawl and keeps 60 Hz above`() {
		assertEquals(30f, ReaderRefreshRateController.selectAutoscrollHz(20f, 60f))
		assertEquals(30f, ReaderRefreshRateController.selectAutoscrollHz(36f, 60f))
		assertEquals(0f, ReaderRefreshRateController.selectAutoscrollHz(50f, 60f))
	}

	@Test
	fun `144 Hz display selects exact 24, 36, 48, 72 Hz divisors`() {
		assertEquals(24f, ReaderRefreshRateController.selectAutoscrollHz(20f, 144f))
		assertEquals(36f, ReaderRefreshRateController.selectAutoscrollHz(32f, 144f))
		assertEquals(48f, ReaderRefreshRateController.selectAutoscrollHz(50f, 144f))
		assertEquals(72f, ReaderRefreshRateController.selectAutoscrollHz(100f, 144f))
		assertEquals(0f, ReaderRefreshRateController.selectAutoscrollHz(200f, 144f))
	}
}
