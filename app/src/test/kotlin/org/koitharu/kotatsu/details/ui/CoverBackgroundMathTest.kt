package org.koitharu.kotatsu.details.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverBackgroundMathTest {

	@Test
	fun blurRadiusPx_handlesBoundsAndMonotonicity() {
		assertEquals(0f, CoverBackgroundMath.blurRadiusPx(0, 3f), 0.001f)
		assertEquals(0f, CoverBackgroundMath.blurRadiusPx(-10, 3f), 0.001f)

		val low = CoverBackgroundMath.blurRadiusPx(20, 3f)
		val mid = CoverBackgroundMath.blurRadiusPx(35, 3f)
		val max = CoverBackgroundMath.blurRadiusPx(100, 3f)
		assertTrue("Expected low < mid < max ($low, $mid, $max)", low < mid && mid < max)
		assertEquals(28f * 3f, max, 0.01f)
		assertEquals(max, CoverBackgroundMath.blurRadiusPx(150, 3f), 0.01f)
	}

	@Test
	fun effectiveAlpha_attenuatesLightModeAndClampsRange() {
		assertEquals(0.38f, CoverBackgroundMath.effectiveAlpha(38, isDark = true), 0.001f)
		assertEquals(0.10f, CoverBackgroundMath.effectiveAlpha(0, isDark = true), 0.001f)
		assertEquals(0.70f, CoverBackgroundMath.effectiveAlpha(100, isDark = true), 0.001f)

		val darkAlpha = CoverBackgroundMath.effectiveAlpha(40, isDark = true)
		val lightAlpha = CoverBackgroundMath.effectiveAlpha(40, isDark = false)
		assertTrue("Light mode should attenuate alpha ($lightAlpha < $darkAlpha)", lightAlpha < darkAlpha)
	}

	@Test
	fun computeNaturalCoverMatrix_fitsPortraitWidthWithoutTallOverZoom() {
		// Standard 13:18 manga cover on 1344x2992 portrait screen
		val m = CoverBackgroundMath.computeNaturalCoverMatrix(
			viewWidth = 1344f,
			viewHeight = 2992f,
			bitmapWidth = 650f,
			bitmapHeight = 900f,
			minCoverageRatio = 0.58f,
			topOffsetPx = 48f,
		)
		// Width-fitted with 1.06x overscan -> scaled height ~1972px (NOT stretched to 2992px!)
		val expectedWidthScale = (1344f * 1.06f) / 650f
		assertEquals(expectedWidthScale, m.scale, 0.01f)
		assertTrue("Should not over-zoom to full height", m.scaledHeight < 2200f)
		assertTrue("Should cover at least 58% of view height", m.scaledHeight >= 2992f * 0.58f)
		assertEquals(-48f, m.dy, 0.001f)
	}

	@Test
	fun computeNaturalCoverMatrix_coversMinimumHeightForWideCovers() {
		val m = CoverBackgroundMath.computeNaturalCoverMatrix(
			viewWidth = 1080f,
			viewHeight = 2400f,
			bitmapWidth = 1600f,
			bitmapHeight = 900f,
			minCoverageRatio = 0.58f,
			topOffsetPx = 0f,
		)
		assertEquals(2400f * 0.58f, m.scaledHeight, 1f)
	}

	@Test
	fun safeFadeEndRatio_clampsInsideBitmapBottomMinusBlurOutset() {
		val clamped = CoverBackgroundMath.safeFadeEndRatio(
			desiredFadeEndRatio = 0.70f,
			scaledBitmapHeight = 1400f,
			topOffsetPx = 48f,
			blurPx = 30f,
			viewHeight = 2400f,
		)
		// Bitmap bottom minus 1.5*blur = (1400 - 48 - 45) / 2400 = 0.5446
		assertTrue("Fade end must stay inside bitmap bottom ($clamped)", clamped < 0.55f)
		assertTrue("Fade end stays reasonable ($clamped)", clamped >= 0.42f)
	}

	@Test
	fun extractPalette_separatesDominantSecondaryAndBottomColors() {
		val w = 12
		val h = 12
		val pixels = IntArray(w * h)
		val purple = 0xFF8800FF.toInt()
		val orange = 0xFFFF6B00.toInt()
		val cyan = 0xFF00A8C6.toInt()
		for (y in 0 until h) {
			for (x in 0 until w) {
				pixels[y * w + x] = when {
					y >= 8 -> cyan // entire bottom third
					x < 10 -> purple // clearly dominant (80 px)
					else -> orange // secondary (16 px)
				}
			}
		}
		val pal = CoverBackgroundMath.extractPalette(pixels, w, h, fallbackColor = 0xFF444444.toInt())
		// Dominant should be purple-ish (high R & B, low G)
		assertTrue(((pal.dominant ushr 16) and 0xFF) > 90)
		assertTrue((pal.dominant and 0xFF) > 150)
		assertNotEquals(pal.dominant, pal.secondary)
		// Bottom should reflect cyan (high G & B, low R)
		assertTrue(((pal.bottom ushr 8) and 0xFF) > 140)
		assertTrue((pal.bottom and 0xFF) > 170)
	}

	@Test
	fun extractPalette_fallsBackOnGrayscaleCover() {
		val fallback = 0xFF336699.toInt()
		val grayPixels = IntArray(64) { 0xFF808080.toInt() }
		val pal = CoverBackgroundMath.extractPalette(grayPixels, 8, 8, fallback)
		assertEquals(fallback, pal.dominant)
		assertEquals(fallback, pal.secondary)
		assertEquals(fallback, pal.bottom)
	}

	@Test
	fun boxBlur_smoothsSharpContrastWithoutChangingDimensions() {
		val w = 16
		val h = 16
		val pixels = IntArray(w * h) { idx ->
			if (idx % w < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
		}
		val blurred = CoverBackgroundMath.boxBlur(pixels, w, h, radius = 3)
		assertEquals(pixels.size, blurred.size)
		// Seam pixel at x = w/2 should now be mid-gray rather than pure white
		val seamR = (blurred[8 * w + (w / 2)] ushr 16) and 0xFF
		assertTrue("Expected softened seam pixel, got R=$seamR", seamR in 60..220)
	}

	@Test
	fun computeScrollState_fadesOutAndClampsParallax() {
		val atTop = CoverBackgroundMath.computeScrollState(
			scrollY = 0,
			baseAlpha = 0.38f,
			fadeDistancePx = 800f,
			parallaxFactor = 0.22f,
			maxUpwardShiftPx = 120f,
		)
		assertEquals(0f, atTop.translationY, 0.001f)
		assertEquals(0.38f, atTop.alpha, 0.001f)

		val mid = CoverBackgroundMath.computeScrollState(
			scrollY = 400,
			baseAlpha = 0.38f,
			fadeDistancePx = 800f,
			parallaxFactor = 0.22f,
			maxUpwardShiftPx = 120f,
		)
		assertEquals(-88f, mid.translationY, 0.01f)
		assertEquals(0.38f * 0.25f, mid.alpha, 0.001f)

		val deep = CoverBackgroundMath.computeScrollState(
			scrollY = 2000,
			baseAlpha = 0.38f,
			fadeDistancePx = 800f,
			parallaxFactor = 0.22f,
			maxUpwardShiftPx = 120f,
		)
		assertEquals(-120f, deep.translationY, 0.001f)
		assertEquals(0f, deep.alpha, 0.001f)
	}
}
