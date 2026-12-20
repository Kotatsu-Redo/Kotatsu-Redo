package org.koitharu.kotatsu.details.ui

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.request.lifecycle
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.CoverBackgroundStyle
import org.koitharu.kotatsu.core.util.ext.enqueueWith
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.databinding.ActivityDetailsBinding
import org.koitharu.kotatsu.databinding.LayoutDetailsTableBinding
import org.koitharu.kotatsu.parsers.model.MangaSource
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

/**
 * Manages the details screen cover background across all supported styles, user blur/brightness
 * preferences, Light/Dark/AMOLED themes, portrait/landscape panes, and Android < 12 blur fallback.
 */
internal class CoverBackgroundController(
	private val activity: DetailsActivity,
	private val viewBinding: ActivityDetailsBinding,
	private val infoBinding: LayoutDetailsTableBinding,
	private val coil: ImageLoader,
	private val settings: AppSettings,
) : SharedPreferences.OnSharedPreferenceChangeListener, View.OnLayoutChangeListener {

	private var currentImageUrl: String? = null
	private var currentSource: MangaSource? = null
	private var sourceBitmap: Bitmap? = null
	private var legacyBlurredBitmap: Bitmap? = null
	private var legacyBlurredRadius: Int = -1
	private var palette: CoverBackgroundMath.CoverPalette? = null
	private var processingJob: Job? = null
	private var legacyBlurJob: Job? = null

	private val defaultCardColor: ColorStateList = infoBinding.cardDetails.cardBackgroundColor
	private val defaultCardStrokeWidth: Int = infoBinding.cardDetails.strokeWidth
	private val defaultCardStrokeColor: ColorStateList? = infoBinding.cardDetails.strokeColorStateList

	fun attach() {
		settings.subscribe(this)
		viewBinding.imageViewCoverBg.addOnLayoutChangeListener(this)
	}

	fun detach() {
		processingJob?.cancel()
		legacyBlurJob?.cancel()
		legacyBlurJob = null
		settings.unsubscribe(this)
		viewBinding.imageViewCoverBg.removeOnLayoutChangeListener(this)
		viewBinding.imageViewCoverBg.setImageDrawable(null)
		clearLegacyBlur()
	}

	fun bindCover(imageUrl: String?, source: MangaSource?) {
		val urlChanged = currentImageUrl != imageUrl
		currentImageUrl = imageUrl
		currentSource = source

		if (imageUrl == null || settings.coverBackgroundStyle == CoverBackgroundStyle.OFF) {
			hideBackground()
			return
		}
		if (!urlChanged && sourceBitmap != null) {
			applyCurrentStyle()
			return
		}

		val primaryFallback = activity.getThemeColor(appcompatR.attr.colorPrimary)
		ImageRequest.Builder(activity)
			.data(imageUrl)
			.lifecycle(activity)
			.crossfade(true)
			.allowHardware(false)
			.allowRgb565(false)
			.target(
				onSuccess = { image ->
					val bmp = image.toBitmap()
					sourceBitmap = bmp
					legacyBlurJob?.cancel()
					legacyBlurJob = null
					clearLegacyBlur()
					extractPaletteAndApply(bmp, primaryFallback)
				},
			)
			.mangaSourceExtra(source)
			.enqueueWith(coil)
	}

	override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
		when (key) {
			AppSettings.KEY_COVER_BG_STYLE,
			AppSettings.KEY_COVER_BG_BLUR,
			AppSettings.KEY_COVER_BG_BRIGHTNESS,
			AppSettings.KEY_COVER_BG_BOTTOM_BLEED,
			-> {
				val url = currentImageUrl
				if (settings.coverBackgroundStyle == CoverBackgroundStyle.OFF) {
					hideBackground()
				} else if (sourceBitmap != null) {
					applyCurrentStyle()
				} else if (url != null) {
					bindCover(url, currentSource)
				}
			}
		}
	}

	override fun onLayoutChange(
		v: View?,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		oldLeft: Int,
		oldTop: Int,
		oldRight: Int,
		oldBottom: Int,
	) {
		val widthChanged = (right - left) != (oldRight - oldLeft)
		val heightChanged = (bottom - top) != (oldBottom - oldTop)
		if ((widthChanged || heightChanged) && sourceBitmap != null &&
			settings.coverBackgroundStyle != CoverBackgroundStyle.OFF
		) {
			applyCurrentStyle()
		}
	}

	private fun extractPaletteAndApply(bitmap: Bitmap, fallbackColor: Int) {
		if (bitmap.isRecycled) return
		processingJob?.cancel()
		processingJob = activity.lifecycleScope.launch {
			val extracted = withContext(Dispatchers.Default) {
				if (bitmap.isRecycled) return@withContext null
				val scaled = Bitmap.createScaledBitmap(bitmap, PALETTE_SAMPLE_W, PALETTE_SAMPLE_H, true)
				val pixels = IntArray(PALETTE_SAMPLE_W * PALETTE_SAMPLE_H)
				scaled.getPixels(pixels, 0, PALETTE_SAMPLE_W, 0, 0, PALETTE_SAMPLE_W, PALETTE_SAMPLE_H)
				if (scaled != bitmap) {
					scaled.recycle()
				}
				CoverBackgroundMath.extractPalette(pixels, PALETTE_SAMPLE_W, PALETTE_SAMPLE_H, fallbackColor)
			} ?: return@launch
			palette = extracted
			applyCurrentStyle()
		}
	}

	private fun hideBackground() {
		processingJob?.cancel()
		legacyBlurJob?.cancel()
		legacyBlurJob = null
		val bgView = viewBinding.imageViewCoverBg
		val overlay = viewBinding.viewCoverBgOverlay
		bgView.isVisible = false
		bgView.setImageDrawable(null)
		bgView.translationY = 0f
		bgView.alpha = 1f
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			bgView.setRenderEffect(null)
		}
		overlay.isVisible = false
		overlay.background = null
		restoreCardDefaults()
		viewBinding.scrollView.setOnScrollChangeListener(null as androidx.core.widget.NestedScrollView.OnScrollChangeListener?)
	}

	private fun applyCurrentStyle() {
		val style = settings.coverBackgroundStyle
		val bmp = sourceBitmap
		if (style == CoverBackgroundStyle.OFF || bmp == null || bmp.isRecycled) {
			hideBackground()
			return
		}

		val bgView = viewBinding.imageViewCoverBg
		val overlay = viewBinding.viewCoverBgOverlay
		val surfaceColor = activity.getThemeColor(materialR.attr.colorSurface)
		val primaryColor = activity.getThemeColor(appcompatR.attr.colorPrimary)
		val isDark = ColorUtils.calculateLuminance(surfaceColor) < 0.5
		val pal = palette ?: CoverBackgroundMath.CoverPalette(primaryColor, primaryColor, primaryColor)
		val density = activity.resources.displayMetrics.density

		val blurPercent = settings.coverBackgroundBlur
		val blurPx = CoverBackgroundMath.blurRadiusPx(blurPercent, density)
		val alpha = CoverBackgroundMath.effectiveAlpha(settings.coverBackgroundBrightness, isDark)
		val isClassic = style == CoverBackgroundStyle.CLASSIC_HEADER
		val bottomBleedStrength = if (!isClassic && settings.isCoverBackgroundBottomBleed) {
			if (style == CoverBackgroundStyle.FRAMED_GLOW) 0.46f else 0.42f
		} else {
			0f
		}
		val sideEdgeGlowStrength = if (style == CoverBackgroundStyle.FRAMED_GLOW) 0.36f else 0f

		val viewW = (bgView.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels).toFloat()
		val viewH = (bgView.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels).toFloat()

		// Fit cover naturally to screen width (avoiding 1.6x full-height centerCrop zoom)
		val desiredFadeRatio = if (isClassic) {
			(dp(420) / viewH).coerceIn(0.42f, 0.58f)
		} else {
			0.58f
		}
		val minCoverageRatio = if (isClassic) desiredFadeRatio else 0.58f
		val topOffsetPx = dp(16).toFloat()
		val matrixParams = CoverBackgroundMath.computeNaturalCoverMatrix(
			viewWidth = viewW,
			viewHeight = viewH,
			bitmapWidth = bmp.width.toFloat(),
			bitmapHeight = bmp.height.toFloat(),
			minCoverageRatio = minCoverageRatio,
			topOffsetPx = topOffsetPx,
		)
		val safeFadeEndRatio = CoverBackgroundMath.safeFadeEndRatio(
			desiredFadeEndRatio = desiredFadeRatio,
			scaledBitmapHeight = matrixParams.scaledHeight,
			topOffsetPx = topOffsetPx,
			blurPx = blurPx,
			viewHeight = viewH,
		)

		bgView.scaleType = ImageView.ScaleType.MATRIX
		bgView.imageMatrix = Matrix().apply {
			setScale(matrixParams.scale, matrixParams.scale)
			postTranslate(matrixParams.dx, matrixParams.dy)
		}
		bgView.alpha = alpha
		bgView.foreground = null

		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			bgView.setImageBitmap(bmp)
			val blurEffect = if (blurPx > 0.5f) {
				RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
			} else {
				null
			}
			val satEffect = if (!isClassic) {
				val cm = ColorMatrix().apply { setSaturation(1.16f) }
				RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm))
			} else {
				null
			}
			val combined = when {
				blurEffect != null && satEffect != null -> RenderEffect.createChainEffect(blurEffect, satEffect)
				blurEffect != null -> blurEffect
				satEffect != null -> satEffect
				else -> null
			}
			bgView.setRenderEffect(combined)
		} else {
			applyLegacyBlurBitmap(bgView, bmp, blurPercent, viewW, viewH, minCoverageRatio, topOffsetPx)
		}

		// Smoothly fade out the cover background on scroll with parallax clamped safely inside
		// the bitmap bounds so scrolling never reveals more cover behind the description/tags.
		val parallaxFactor = if (isClassic) 0.45f else 0.22f
		val fadeDistancePx = max(dp(260).toFloat(), viewH * 0.34f)
		val maxUpwardShiftPx = (
			matrixParams.scaledHeight - topOffsetPx - blurPx * 1.5f - viewH * safeFadeEndRatio
		).coerceAtLeast(0f)

		fun applyScroll(scrollY: Int) {
			val state = CoverBackgroundMath.computeScrollState(
				scrollY = scrollY,
				baseAlpha = alpha,
				fadeDistancePx = fadeDistancePx,
				parallaxFactor = parallaxFactor,
				maxUpwardShiftPx = maxUpwardShiftPx,
			)
			bgView.translationY = state.translationY
			bgView.alpha = state.alpha
		}

		applyScroll(viewBinding.scrollView.scrollY)
		viewBinding.scrollView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
			applyScroll(scrollY)
		}

		overlay.background = CoverOverlayDrawable(
			surfaceColor = surfaceColor,
			dominant = pal.dominant,
			secondary = pal.secondary,
			bottomColor = pal.bottom,
			isDark = isDark,
			isClassic = isClassic,
			fadeEndRatio = safeFadeEndRatio,
			bottomBleed = bottomBleedStrength,
			softEdgeGlow = sideEdgeGlowStrength,
		)

		if (isClassic) {
			restoreCardDefaults()
		} else {
			applyFrostedCardStyle(pal.dominant, isDark)
		}

		bgView.isVisible = true
		overlay.isVisible = true
	}

	private fun applyLegacyBlurBitmap(
		bgView: ImageView,
		source: Bitmap,
		blurPercent: Int,
		viewW: Float,
		viewH: Float,
		minCoverageRatio: Float,
		topOffsetPx: Float,
	) {
		val legacyRadius = ((blurPercent / 100f) * 14f).roundToInt().coerceIn(0, 14)
		if (legacyRadius <= 0) {
			legacyBlurJob?.cancel()
			legacyBlurJob = null
			bgView.setImageBitmap(source)
			return
		}
		val cached = legacyBlurredBitmap
		if (cached != null && !cached.isRecycled && legacyBlurredRadius == legacyRadius) {
			legacyBlurJob?.cancel()
			legacyBlurJob = null
			bindLegacyMatrixAndBitmap(bgView, cached, viewW, viewH, minCoverageRatio, topOffsetPx)
			return
		}
		bgView.setImageBitmap(source)
		legacyBlurJob?.cancel()
		legacyBlurJob = activity.lifecycleScope.launch {
			val blurred = withContext(Dispatchers.Default) {
				if (source.isRecycled) return@withContext null
				val targetW = LEGACY_BLUR_WIDTH
				val targetH = max(1, (source.height.toFloat() * targetW / source.width.coerceAtLeast(1)).roundToInt())
				val downscaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
				val pixels = IntArray(targetW * targetH)
				downscaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
				val outPixels = CoverBackgroundMath.boxBlur(pixels, targetW, targetH, legacyRadius)
				val outBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
				outBmp.setPixels(outPixels, 0, targetW, 0, 0, targetW, targetH)
				if (downscaled != source) {
					downscaled.recycle()
				}
				outBmp
			} ?: return@launch
			if (sourceBitmap !== source || settings.coverBackgroundStyle == CoverBackgroundStyle.OFF || !isActive) {
				blurred.recycle()
				return@launch
			}
			bindLegacyMatrixAndBitmap(bgView, blurred, viewW, viewH, minCoverageRatio, topOffsetPx)
			legacyBlurredBitmap = blurred
			legacyBlurredRadius = legacyRadius
		}
	}

	private fun bindLegacyMatrixAndBitmap(
		bgView: ImageView,
		blurred: Bitmap,
		viewW: Float,
		viewH: Float,
		minCoverageRatio: Float,
		topOffsetPx: Float,
	) {
		val mp = CoverBackgroundMath.computeNaturalCoverMatrix(
			viewWidth = viewW,
			viewHeight = viewH,
			bitmapWidth = blurred.width.toFloat(),
			bitmapHeight = blurred.height.toFloat(),
			minCoverageRatio = minCoverageRatio,
			topOffsetPx = topOffsetPx,
		)
		bgView.setImageBitmap(blurred)
		bgView.imageMatrix = Matrix().apply {
			setScale(mp.scale, mp.scale)
			postTranslate(mp.dx, mp.dy)
		}
	}

	private fun clearLegacyBlur() {
		legacyBlurredBitmap = null
		legacyBlurredRadius = -1
	}

	private fun applyFrostedCardStyle(accentColor: Int, isDark: Boolean) {
		val card = infoBinding.cardDetails
		val baseColor = defaultCardColor.defaultColor
		val tinted = ColorUtils.blendARGB(baseColor, accentColor, if (isDark) 0.11f else 0.05f)
		card.setCardBackgroundColor(ColorUtils.setAlphaComponent(tinted, if (isDark) 206 else 220))
		card.strokeWidth = dp(1)
		card.strokeColor = ColorUtils.setAlphaComponent(
			vividStrokeColor(accentColor, isDark),
			if (isDark) 64 else 48,
		)
	}

	private fun restoreCardDefaults() {
		val card = infoBinding.cardDetails
		card.setCardBackgroundColor(defaultCardColor)
		card.strokeWidth = defaultCardStrokeWidth
		if (defaultCardStrokeColor != null) {
			card.setStrokeColor(defaultCardStrokeColor)
		}
	}

	private fun vividStrokeColor(color: Int, isDark: Boolean): Int {
		val hsl = FloatArray(3)
		ColorUtils.colorToHSL(color, hsl)
		hsl[1] = max(hsl[1], 0.50f).coerceAtMost(0.90f)
		hsl[2] = if (isDark) hsl[2].coerceIn(0.48f, 0.70f) else hsl[2].coerceIn(0.32f, 0.52f)
		return ColorUtils.HSLToColor(hsl)
	}

	private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()

	private class CoverOverlayDrawable(
		private val surfaceColor: Int,
		private val dominant: Int,
		private val secondary: Int,
		private val bottomColor: Int,
		private val isDark: Boolean,
		private val isClassic: Boolean,
		private val fadeEndRatio: Float,
		private val bottomBleed: Float,
		private val softEdgeGlow: Float,
	) : Drawable() {

		private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

		override fun draw(canvas: Canvas) {
			val w = bounds.width().toFloat()
			val h = bounds.height().toFloat()
			if (w <= 0f || h <= 0f) return

			val fadeEnd = h * fadeEndRatio

			if (isClassic) {
				paint.shader = LinearGradient(
					0f, 0f, 0f, fadeEnd,
					intArrayOf(
						surfaceColor,
						ColorUtils.setAlphaComponent(surfaceColor, 128),
						Color.TRANSPARENT,
						Color.TRANSPARENT,
						ColorUtils.setAlphaComponent(surfaceColor, 140),
						surfaceColor,
					),
					floatArrayOf(0.0f, 0.14f, 0.30f, 0.58f, 0.80f, 1.0f),
					Shader.TileMode.CLAMP,
				)
			} else {
				val midTint = ColorUtils.blendARGB(surfaceColor, dominant, if (isDark) 0.12f else 0.06f)
				paint.shader = LinearGradient(
					0f, 0f, 0f, fadeEnd,
					intArrayOf(
						ColorUtils.setAlphaComponent(surfaceColor, if (isDark) 130 else 145),
						ColorUtils.setAlphaComponent(surfaceColor, if (isDark) 16 else 30),
						ColorUtils.setAlphaComponent(surfaceColor, if (isDark) 24 else 40),
						ColorUtils.setAlphaComponent(midTint, if (isDark) 138 else 155),
						ColorUtils.setAlphaComponent(surfaceColor, if (isDark) 225 else 235),
						surfaceColor,
					),
					floatArrayOf(0.0f, 0.14f, 0.36f, 0.68f, 0.88f, 1.0f),
					Shader.TileMode.CLAMP,
				)
			}
			canvas.drawRect(0f, 0f, w, fadeEnd, paint)

			// Solid surface below fadeEnd so blurred pixels can never leak into a horizontal seam
			paint.shader = null
			paint.color = surfaceColor
			canvas.drawRect(0f, fadeEnd - 1f, w, h, paint)

			// Subtle bottom-section mist rising gently behind the bottom sheet
			if (bottomBleed > 0.01f) {
				val peakAlpha = ((if (isDark) 105 else 68) * bottomBleed.coerceIn(0f, 1f)).roundToInt()
				val midAlpha = ((if (isDark) 44 else 28) * bottomBleed.coerceIn(0f, 1f)).roundToInt()
				val startY = h * 0.56f
				val endY = h * 0.96f
				paint.shader = LinearGradient(
					0f, startY, 0f, endY,
					intArrayOf(
						Color.TRANSPARENT,
						ColorUtils.setAlphaComponent(secondary, midAlpha),
						ColorUtils.setAlphaComponent(bottomColor, peakAlpha),
						ColorUtils.setAlphaComponent(dominant, (peakAlpha * 1.1f).roundToInt().coerceAtMost(140)),
					),
					floatArrayOf(0.0f, 0.45f, 0.80f, 1.0f),
					Shader.TileMode.CLAMP,
				)
				canvas.drawRect(0f, startY, w, h, paint)
			}

			// Whisper-soft side edge tint for Framed Glow
			if (softEdgeGlow > 0.01f) {
				val edgeAlpha = ((if (isDark) 95 else 62) * softEdgeGlow).roundToInt()
				val sideW = w * 0.18f
				paint.shader = LinearGradient(
					0f, 0f, sideW, 0f,
					intArrayOf(ColorUtils.setAlphaComponent(dominant, edgeAlpha), Color.TRANSPARENT),
					null,
					Shader.TileMode.CLAMP,
				)
				canvas.drawRect(0f, 0f, sideW, h, paint)

				paint.shader = LinearGradient(
					w, 0f, w - sideW, 0f,
					intArrayOf(ColorUtils.setAlphaComponent(secondary, edgeAlpha), Color.TRANSPARENT),
					null,
					Shader.TileMode.CLAMP,
				)
				canvas.drawRect(w - sideW, 0f, w, h, paint)
			}
		}

		override fun setAlpha(alpha: Int) = Unit
		override fun setColorFilter(colorFilter: ColorFilter?) = Unit

		@Deprecated("Deprecated in Java")
		override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
	}

	companion object {
		private const val PALETTE_SAMPLE_W = 24
		private const val PALETTE_SAMPLE_H = 32
		private const val LEGACY_BLUR_WIDTH = 96
	}
}
