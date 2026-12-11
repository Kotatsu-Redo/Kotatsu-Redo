package org.koitharu.kotatsu.wrap.ui.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.domain.WrapStats
import org.koitharu.kotatsu.wrap.ui.common.ShapeGeometry
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import org.koitharu.kotatsu.wrap.ui.common.grouped
import org.koitharu.kotatsu.wrap.ui.common.toAndroidPath

/** The colours the card is painted in, named after the Material roles they play, as plain ARGB. */
data class ShareCardColors(
	val primary: Int,
	val onPrimary: Int,
	val primaryContainer: Int,
	val onPrimaryContainer: Int,
	val secondaryContainer: Int,
	val onSecondaryContainer: Int,
	val tertiary: Int,
	val onTertiary: Int,
	val tertiaryContainer: Int,
	val onTertiaryContainer: Int,
) {

	companion object {

		/**
		 * The Wrap's own vivid set: a cobalt card (deep cobalt in dark mode) with marigold, coral and
		 * emerald pastel tiles and a berry badge, matching the story rather than the app theme.
		 */
		fun vivid(dark: Boolean) = ShareCardColors(
			primary = WrapHue.COBALT.surface(dark),
			onPrimary = WrapHue.COBALT.onSurface(dark),
			primaryContainer = WrapHue.MARIGOLD.pastel,
			onPrimaryContainer = WrapHue.MARIGOLD.onPastel,
			secondaryContainer = WrapHue.CORAL.pastel,
			onSecondaryContainer = WrapHue.CORAL.onPastel,
			tertiary = WrapHue.BERRY.vivid,
			onTertiary = WrapHue.BERRY.onVivid,
			tertiaryContainer = WrapHue.EMERALD.pastel,
			onTertiaryContainer = WrapHue.EMERALD.onPastel,
		)
	}
}

/**
 * Draws the shareable Wrap card: 1080 × 1350 (4:5, the size feeds and chats show uncropped), on
 * the card's primary colour with the story's own shapes. Plain Canvas, so it renders off the
 * main thread and the summary slide can show the exact bitmap that gets shared. [cover] is the #1
 * series' cover (a software bitmap); without it the row shows the title's initials.
 */
object WrapShareCard {

	const val WIDTH = 1080
	const val HEIGHT = 1350
	private const val PAD = 64f

	fun render(context: Context, stats: WrapStats, colors: ShareCardColors, cover: Bitmap? = null): Bitmap {
		val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val font = runCatching { ResourcesCompat.getFont(context, R.font.google_sans) }.getOrNull() ?: Typeface.DEFAULT
		val text = Texts(font)
		val fill = Paint(Paint.ANTI_ALIAS_FLAG)
		val on = colors.onPrimary
		canvas.drawColor(colors.primary)

		// Backdrop: big soft shapes bleeding off the edges, in the content colour at low alpha.
		fill.color = alpha(on, 0.10f)
		canvas.drawPath(ShapeGeometry.lobed(8, 0.3f, 12f).toAndroidPath(WIDTH - 340f, -180f, 600f, 600f), fill)
		fill.color = alpha(on, 0.07f)
		canvas.drawPath(ShapeGeometry.lobed(9, 0.14f).toAndroidPath(-220f, HEIGHT - 300f, 520f, 520f), fill)

		// Header: sparkle badge, title, year.
		fill.color = colors.primaryContainer
		canvas.drawPath(ShapeGeometry.lobed(9, 0.16f).toAndroidPath(PAD, 60f, 104f, 104f), fill)
		ContextCompat.getDrawable(context, R.drawable.ic_wrap)?.mutate()?.let {
			it.setTint(colors.onPrimaryContainer)
			it.setBounds((PAD + 26).toInt(), 86, (PAD + 78).toInt(), 138)
			it.draw(canvas)
		}
		text.draw(canvas, "Reading Wrap", PAD + 132, 108f, 50f, 700, on)
		text.draw(canvas, "${stats.year} · Kotatsu-Redo", PAD + 132, 152f, 34f, 500, alpha(on, 0.9f))

		// Hero: hours, with a sun badge naming them.
		val hours = stats.totalHours.grouped()
		val heroSize = if (hours.length <= 3) 300f else 230f
		text.draw(canvas, hours, PAD - 10, 470f, heroSize, 700, on, tabular = true)
		fill.color = colors.tertiaryContainer
		val sunX = WIDTH - 360f
		canvas.drawPath(ShapeGeometry.lobed(12, 0.1f, 8f).toAndroidPath(sunX, 196f, 300f, 300f), fill)
		text.drawCentered(canvas, "hours", sunX + 150, 336f, 52f, 700, colors.onTertiaryContainer)
		text.drawCentered(canvas, "of reading", sunX + 150, 384f, 34f, 500, colors.onTertiaryContainer)
		text.draw(
			canvas,
			"That's %.1f days of nonstop reading".format(stats.totalMinutes / 1440f),
			PAD, 548f, 38f, 500, alpha(on, 0.9f),
		)

		// Four stat tiles in the container colours.
		val tileW = (WIDTH - PAD * 2 - 24) / 2
		val tileH = 178f
		val tiles = listOf(
			Tile("Chapters", stats.chaptersRead.grouped(), colors.primaryContainer, colors.onPrimaryContainer, ShapeGeometry.lobed(9, 0.14f)),
			Tile("Pages", stats.pagesRead.grouped(), colors.secondaryContainer, colors.onSecondaryContainer, ShapeGeometry.lobed(4, 0.42f, 45f)),
			Tile("Longest streak", "${stats.longestStreakDays} days", colors.tertiaryContainer, colors.onTertiaryContainer, ShapeGeometry.lobed(12, 0.1f)),
			Tile("Top genre", stats.topGenres.first().name, alpha(on, 0.14f), on, ShapeGeometry.lobed(8, 0.3f, petal = true)),
		)
		tiles.forEachIndexed { i, tile ->
			val left = PAD + (i % 2) * (tileW + 24)
			val top = 590f + (i / 2) * (tileH + 24)
			fill.color = tile.bg
			canvas.drawRoundRect(RectF(left, top, left + tileW, top + tileH), 56f, 56f, fill)
			fill.color = alpha(tile.fg, 0.22f)
			canvas.drawPath(tile.glyph.toAndroidPath(left + tileW - 92, top + 26, 64f, 64f), fill)
			text.draw(canvas, tile.label, left + 36, top + 64, 34f, 600, alpha(tile.fg, 0.92f), maxWidth = tileW - 140)
			text.draw(canvas, tile.value, left + 36, top + 146, 76f, 700, tile.fg, maxWidth = tileW - 64, tabular = true)
		}

		// Most read and reader type rows.
		val rowTop1 = 998f
		val rowH = 124f
		val top = stats.topTitles.first()
		row(canvas, fill, rowTop1, rowH, alpha(on, 0.12f))
		if (cover != null) {
			drawCover(canvas, cover, RectF(PAD + 22, rowTop1 + 8, PAD + 106, rowTop1 + rowH - 8), 22f)
		} else {
			fill.color = colors.tertiary
			canvas.drawPath(ShapeGeometry.superellipse(4f).toAndroidPath(PAD + 18, rowTop1 + 16, 92f, 92f), fill)
			text.drawCentered(canvas, initials(top.title), PAD + 64, rowTop1 + 77, 38f, 700, colors.onTertiary)
		}
		text.draw(canvas, "Most read", PAD + 136, rowTop1 + 50, 30f, 500, alpha(on, 0.9f))
		text.draw(canvas, top.title, PAD + 136, rowTop1 + 98, 44f, 700, on, maxWidth = WIDTH - PAD * 2 - 160)

		val rowTop2 = rowTop1 + rowH + 18
		row(canvas, fill, rowTop2, rowH, alpha(on, 0.12f))
		fill.color = colors.secondaryContainer
		canvas.drawPath(ShapeGeometry.lobed(12, 0.1f).toAndroidPath(PAD + 18, rowTop2 + 16, 92f, 92f), fill)
		// The night owl's crescent, as on the persona slide.
		fill.color = colors.onSecondaryContainer
		canvas.drawCircle(PAD + 64, rowTop2 + 62, 24f, fill)
		fill.color = colors.secondaryContainer
		canvas.drawCircle(PAD + 75, rowTop2 + 53, 20f, fill)
		text.draw(canvas, "Reader type", PAD + 136, rowTop2 + 50, 30f, 500, alpha(on, 0.9f))
		text.draw(canvas, stats.persona.name, PAD + 136, rowTop2 + 98, 44f, 700, on, maxWidth = WIDTH - PAD * 2 - 160)

		// Footer.
		text.draw(canvas, "Kotatsu-Redo · ${stats.year} Reading Wrap", PAD, HEIGHT - 44f, 30f, 600, alpha(on, 0.9f))
		listOf(colors.primaryContainer, colors.secondaryContainer, colors.tertiaryContainer).forEachIndexed { i, c ->
			fill.color = c
			canvas.drawCircle(WIDTH - PAD - 12 - i * 40f, HEIGHT - 54f, 14f, fill)
		}
		return bitmap
	}

	private fun row(canvas: Canvas, fill: Paint, top: Float, height: Float, color: Int) {
		fill.color = color
		canvas.drawRoundRect(RectF(PAD, top, WIDTH - PAD, top + height), 48f, 48f, fill)
	}

	private class Tile(val label: String, val value: String, val bg: Int, val fg: Int, val glyph: FloatArray)

	private class Texts(private val font: Typeface) {

		private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)

		private fun prepare(size: Float, weight: Int, color: Int, tabular: Boolean) {
			paint.textSize = size
			paint.color = color
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
				paint.typeface = font
				paint.fontVariationSettings = "'wght' $weight"
				paint.isFakeBoldText = false
			} else {
				paint.typeface = Typeface.create(font, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
			}
			paint.fontFeatureSettings = if (tabular) "tnum" else null
			paint.letterSpacing = if (size > 120f) -0.04f else 0f
		}

		fun draw(
			canvas: Canvas,
			value: String,
			x: Float,
			baseline: Float,
			size: Float,
			weight: Int,
			color: Int,
			maxWidth: Float = Float.MAX_VALUE,
			tabular: Boolean = false,
		) {
			prepare(size, weight, color, tabular)
			val fitted = if (maxWidth < Float.MAX_VALUE) {
				TextUtils.ellipsize(value, paint, maxWidth, TextUtils.TruncateAt.END).toString()
			} else {
				value
			}
			canvas.drawText(fitted, x, baseline, paint)
		}

		fun drawCentered(canvas: Canvas, value: String, cx: Float, baseline: Float, size: Float, weight: Int, color: Int) {
			prepare(size, weight, color, false)
			canvas.drawText(value, cx - paint.measureText(value) / 2f, baseline, paint)
		}
	}

	/**
	 * Draws [cover] centre-cropped into [dst] with anti-aliased rounded corners (a shader, since
	 * clipPath is not anti-aliased on a software canvas). Halved first until it is near the target
	 * size: one bilinear step from a full cover down to a thumbnail would shimmer.
	 */
	private fun drawCover(canvas: Canvas, cover: Bitmap, dst: RectF, radius: Float) {
		var art = cover
		while (art.width >= dst.width() * 2 && art.height >= dst.height() * 2) {
			art = Bitmap.createScaledBitmap(art, art.width / 2, art.height / 2, true)
		}
		val scale = maxOf(dst.width() / art.width, dst.height() / art.height)
		val matrix = Matrix().apply {
			setScale(scale, scale)
			postTranslate(dst.left - (art.width * scale - dst.width()) / 2f, dst.top - (art.height * scale - dst.height()) / 2f)
		}
		val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
			shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
		}
		canvas.drawRoundRect(dst, radius, radius, paint)
	}

	private fun alpha(color: Int, alpha: Float): Int =
		ColorUtils.setAlphaComponent(color, (android.graphics.Color.alpha(color) * alpha).toInt())

	/** Up to two initials, skipping lowercase small words ("Tower of God" gives "TG", not "To"). */
	fun initials(title: String): String {
		val words = title.split(' ', ':').filter { it.isNotBlank() }
		return words.filter { !it.first().isLowerCase() }.ifEmpty { words }.take(2).joinToString("") { it.take(1) }
	}
}
