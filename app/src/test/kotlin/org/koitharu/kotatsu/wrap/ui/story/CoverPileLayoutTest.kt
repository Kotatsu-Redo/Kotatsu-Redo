package org.koitharu.kotatsu.wrap.ui.story

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The format slide piles covers into columns whose size depends on the reading split and the
 * phone. Sizes here are what the Pixel 8 Pro (about 395 dp wide) gives: a wide webtoon column
 * and a narrow manga arch.
 */
class CoverPileLayoutTest {

	@Test
	fun `covers stay inside the box for every count and shape`() {
		val boxes = listOf(220f to 289f, 77f to 277f, 160f to 160f, 300f to 120f, 40f to 60f, 172f to 280f, 64f to 300f, 150f to 480f)
		for ((w, h) in boxes) {
			for (n in 1..MAX_PILE) {
				val layout = pileLayout(n, w, h)
				assertTrue(layout.slots.isNotEmpty())
				for (slot in layout.slots) {
					// Tilt included: a cover's rotated corners stay inside the box too.
					val (hx, hy) = tiltedHalfExtent(layout.coverWidth, layout.coverHeight, slot.rotation)
					assertTrue("$n in ${w}x$h: x ${slot.x}", abs(slot.x) + hx <= w / 2f + 0.01f)
					assertTrue("$n in ${w}x$h: y ${slot.y}", abs(slot.y) + hy <= h / 2f + 0.01f)
				}
				assertEquals(COVER_ASPECT, layout.coverHeight / layout.coverWidth, 0.001f)
			}
		}
	}

	@Test
	fun `the wide webtoon column shows four big covers`() {
		val layout = pileLayout(4, 220f, 289f)
		assertEquals(4, layout.slots.size)
		assertTrue("cover ${layout.coverWidth} dp", layout.coverWidth >= 75f)
	}

	@Test
	fun `the narrow manga arch keeps four readable covers`() {
		val layout = pileLayout(4, 77f, 277f)
		assertEquals(4, layout.slots.size)
		assertTrue("cover ${layout.coverWidth} dp", layout.coverWidth >= 44f)
	}

	@Test
	fun `a box too small for several covers keeps the first ones`() {
		val layout = pileLayout(4, 60f, 90f)
		assertTrue(layout.slots.size < 4)
		assertTrue(layout.slots.isNotEmpty())
	}

	@Test
	fun `nothing to pile gives no slots`() {
		assertTrue(pileLayout(0, 200f, 200f).slots.isEmpty())
		assertTrue(pileLayout(3, 0f, 200f).slots.isEmpty())
	}

	@Test
	fun `covers never grow past the cap`() {
		val layout = pileLayout(1, 1000f, 2000f)
		assertEquals(132f, layout.coverWidth, 0.001f)
	}
}
