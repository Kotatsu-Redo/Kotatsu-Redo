package org.koitharu.kotatsu.details.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure math, palette extraction, and software blur helpers for the details screen cover background.
 * Kept free of Android framework types so every calculation can be unit-tested on the JVM.
 */
internal object CoverBackgroundMath {

	private const val MAX_BLUR_DP = 28f
	private const val WIDTH_OVERSCAN = 1.06f
	private const val LIGHT_MODE_ALPHA_SCALE = 0.72f

	data class CoverPalette(
		val dominant: Int,
		val secondary: Int,
		val bottom: Int,
	)

	data class MatrixParams(
		val scale: Float,
		val dx: Float,
		val dy: Float,
		val scaledHeight: Float,
	)

	data class ScrollState(
		val translationY: Float,
		val alpha: Float,
	)

	/**
	 * Smoothly fades the cover background out as the user scrolls past the header while keeping
	 * subtle upward parallax clamped inside the drawn bitmap bounds so scrolling never reveals
	 * lower portions of the cover or exposes its bottom edge.
	 */
	fun computeScrollState(
		scrollY: Int,
		baseAlpha: Float,
		fadeDistancePx: Float,
		parallaxFactor: Float,
		maxUpwardShiftPx: Float,
	): ScrollState {
		val y = scrollY.coerceAtLeast(0).toFloat()
		val safeFadeDist = fadeDistancePx.coerceAtLeast(1f)
		val progress = (y / safeFadeDist).coerceIn(0f, 1f)
		val remaining = 1f - progress
		val alpha = (baseAlpha.coerceIn(0f, 1f) * remaining * remaining)
		val maxShift = maxUpwardShiftPx.coerceAtLeast(0f)
		val shift = (y * parallaxFactor.coerceAtLeast(0f)).coerceAtMost(maxShift)
		return ScrollState(
			translationY = -shift,
			alpha = alpha,
		)
	}

	/**
	 * Maps user blur percent (`0..100`) to a device-independent pixel blur radius.
	 * Uses a slightly eased curve so low values stay responsive while `35%` lands near ~9dp (~26px @ xxhdpi).
	 */
	fun blurRadiusPx(blurPercent: Int, density: Float): Float {
		val p = blurPercent.coerceIn(0, 100) / 100f
		if (p <= 0f || density <= 0f) return 0f
		val eased = p * (0.75f + 0.25f * p)
		return eased * MAX_BLUR_DP * density
	}

	/**
	 * Maps user brightness percent (`10..70`) to view alpha, gently attenuated in Light Mode
	 * so dark typography retains strong contrast over vivid cover artwork.
	 */
	fun effectiveAlpha(brightnessPercent: Int, isDark: Boolean): Float {
		val base = brightnessPercent.coerceIn(10, 70) / 100f
		return if (isDark) base else (base * LIGHT_MODE_ALPHA_SCALE).coerceIn(0.08f, 0.55f)
	}

	/**
	 * Computes scale & translation to fit a cover to the view width at its natural aspect ratio
	 * (avoiding tall-screen `centerCrop` over-zoom), while still covering at least [minCoverageRatio]
	 * of the view height for unusually wide/landscape covers.
	 */
	fun computeNaturalCoverMatrix(
		viewWidth: Float,
		viewHeight: Float,
		bitmapWidth: Float,
		bitmapHeight: Float,
		minCoverageRatio: Float,
		topOffsetPx: Float,
	): MatrixParams {
		val safeBmpW = bitmapWidth.coerceAtLeast(1f)
		val safeBmpH = bitmapHeight.coerceAtLeast(1f)
		val targetMinH = viewHeight * minCoverageRatio.coerceIn(0.35f, 0.85f)
		val scale = max((viewWidth * WIDTH_OVERSCAN) / safeBmpW, targetMinH / safeBmpH)
		val scaledW = safeBmpW * scale
		val scaledH = safeBmpH * scale
		val dx = (viewWidth - scaledW) * 0.5f
		return MatrixParams(
			scale = scale,
			dx = dx,
			dy = -topOffsetPx,
			scaledHeight = scaledH,
		)
	}

	/**
	 * Clamps the vertical fade-out endpoint safely inside the drawn bitmap's bottom boundary
	 * (accounting for RenderEffect blur outset) so a hard seam never appears.
	 */
	fun safeFadeEndRatio(
		desiredFadeEndRatio: Float,
		scaledBitmapHeight: Float,
		topOffsetPx: Float,
		blurPx: Float,
		viewHeight: Float,
	): Float {
		if (viewHeight <= 0f) return desiredFadeEndRatio
		val bmpBottomRatio = ((-topOffsetPx + scaledBitmapHeight - blurPx * 1.5f) / viewHeight)
			.coerceIn(0.42f, 0.80f)
		return min(desiredFadeEndRatio, bmpBottomRatio)
	}

	/**
	 * Extracts vibrant dominant, hue-separated secondary, and lower-third bottom colors from a
	 * small ARGB pixel buffer. Falls back to [fallbackColor] for grayscale or empty inputs.
	 */
	fun extractPalette(
		pixels: IntArray,
		width: Int,
		height: Int,
		fallbackColor: Int,
	): CoverPalette {
		if (pixels.isEmpty() || width <= 0 || height <= 0) {
			return CoverPalette(fallbackColor, fallbackColor, fallbackColor)
		}
		val bucketScore = FloatArray(12)
		val bucketR = FloatArray(12)
		val bucketG = FloatArray(12)
		val bucketB = FloatArray(12)
		val bucketW = FloatArray(12)

		var botR = 0f
		var botG = 0f
		var botB = 0f
		var botW = 0f

		val bottomStartY = (height * 2) / 3
		val hsv = FloatArray(3)

		for (y in 0 until height) {
			val rowOffset = y * width
			for (x in 0 until width) {
				val idx = rowOffset + x
				if (idx >= pixels.size) break
				val px = pixels[idx]
				val r = (px ushr 16) and 0xFF
				val g = (px ushr 8) and 0xFF
				val b = px and 0xFF
				rgbToHsv(r, g, b, hsv)
				val sat = hsv[1]
				val v = hsv[2]
				val vibrance = sat * sat * (1f - abs(v - 0.55f))
				val w = vibrance + 0.05f
				val bucket = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)

				bucketScore[bucket] += vibrance
				bucketR[bucket] += r * w
				bucketG[bucket] += g * w
				bucketB[bucket] += b * w
				bucketW[bucket] += w

				if (y >= bottomStartY) {
					val bw = vibrance + 0.10f
					botR += r * bw
					botG += g * bw
					botB += b * bw
					botW += bw
				}
			}
		}

		var domBucket = -1
		var bestDomScore = 0.02f
		for (i in 0 until 12) {
			if (bucketScore[i] > bestDomScore && bucketW[i] > 0f) {
				bestDomScore = bucketScore[i]
				domBucket = i
			}
		}
		val dominant = if (domBucket >= 0) {
			packRgb(
				(bucketR[domBucket] / bucketW[domBucket]).roundToInt(),
				(bucketG[domBucket] / bucketW[domBucket]).roundToInt(),
				(bucketB[domBucket] / bucketW[domBucket]).roundToInt(),
			)
		} else {
			fallbackColor
		}

		var secBucket = -1
		var bestSecScore = -1f
		if (domBucket >= 0) {
			for (i in 0 until 12) {
				val hueDist = min(abs(i - domBucket), 12 - abs(i - domBucket))
				if (hueDist >= 2 && bucketScore[i] > bestSecScore && bucketW[i] > 0f) {
					bestSecScore = bucketScore[i]
					secBucket = i
				}
			}
		}
		val secondary = if (secBucket >= 0 && bestSecScore > bestDomScore * 0.12f) {
			packRgb(
				(bucketR[secBucket] / bucketW[secBucket]).roundToInt(),
				(bucketG[secBucket] / bucketW[secBucket]).roundToInt(),
				(bucketB[secBucket] / bucketW[secBucket]).roundToInt(),
			)
		} else {
			dominant
		}

		val bottom = if (botW > 0f && domBucket >= 0) {
			packRgb(
				(botR / botW).roundToInt(),
				(botG / botW).roundToInt(),
				(botB / botW).roundToInt(),
			)
		} else {
			dominant
		}

		return CoverPalette(dominant, secondary, bottom)
	}

	/**
	 * Lightweight 2-pass separable box blur for Android < 12 fallback on a downscaled pixel buffer.
	 */
	fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int): IntArray {
		val r = radius.coerceIn(0, 25)
		if (r <= 0 || width <= 0 || height <= 0 || pixels.size < width * height) {
			return pixels
		}
		var src = pixels.copyOf()
		var dst = IntArray(width * height)
		repeat(2) {
			blurHorizontal(src, dst, width, height, r)
			blurVertical(dst, src, width, height, r)
		}
		return src
	}

	private fun blurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
		val div = r * 2 + 1
		for (y in 0 until h) {
			val row = y * w
			var rSum = 0
			var gSum = 0
			var bSum = 0
			for (i in -r..r) {
				val px = src[row + i.coerceIn(0, w - 1)]
				rSum += (px ushr 16) and 0xFF
				gSum += (px ushr 8) and 0xFF
				bSum += px and 0xFF
			}
			for (x in 0 until w) {
				dst[row + x] = packRgb(rSum / div, gSum / div, bSum / div)
				val outPx = src[row + (x - r).coerceIn(0, w - 1)]
				val inPx = src[row + (x + r + 1).coerceIn(0, w - 1)]
				rSum += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
				gSum += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
				bSum += (inPx and 0xFF) - (outPx and 0xFF)
			}
		}
	}

	private fun blurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
		val div = r * 2 + 1
		for (x in 0 until w) {
			var rSum = 0
			var gSum = 0
			var bSum = 0
			for (i in -r..r) {
				val px = src[i.coerceIn(0, h - 1) * w + x]
				rSum += (px ushr 16) and 0xFF
				gSum += (px ushr 8) and 0xFF
				bSum += px and 0xFF
			}
			for (y in 0 until h) {
				dst[y * w + x] = packRgb(rSum / div, gSum / div, bSum / div)
				val outPx = src[(y - r).coerceIn(0, h - 1) * w + x]
				val inPx = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
				rSum += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
				gSum += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
				bSum += (inPx and 0xFF) - (outPx and 0xFF)
			}
		}
	}

	private fun packRgb(r: Int, g: Int, b: Int): Int {
		return (0xFF shl 24) or
			(r.coerceIn(0, 255) shl 16) or
			(g.coerceIn(0, 255) shl 8) or
			b.coerceIn(0, 255)
	}

	private fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
		val rf = r / 255f
		val gf = g / 255f
		val bf = b / 255f
		val maxC = max(rf, max(gf, bf))
		val minC = min(rf, min(gf, bf))
		val delta = maxC - minC

		val hue = when {
			delta == 0f -> 0f
			maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
			maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
			else -> 60f * (((rf - gf) / delta) + 4f)
		}
		out[0] = if (hue < 0f) hue + 360f else hue
		out[1] = if (maxC == 0f) 0f else delta / maxC
		out[2] = maxC
	}
}
