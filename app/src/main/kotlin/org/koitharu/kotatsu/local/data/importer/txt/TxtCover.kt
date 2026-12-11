package org.koitharu.kotatsu.local.data.importer.txt

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** A plain text file has no cover, so one is drawn for it: a calm colour of the title's own, and the title on it. */
object TxtCover {

	const val WIDTH = 600
	const val HEIGHT = 900

	private const val MARGIN = 60
	private const val FRAME = 12
	private const val MAX_TEXT_HEIGHT = 560
	private const val START_SIZE = 72f
	private const val MIN_SIZE = 28f

	/**
	 * The same title always gets the same colour, so that a book keeps its look when it is imported again. Dark and
	 * not very saturated, so that white text reads well on it. The result is an opaque ARGB colour.
	 */
	fun colorFor(title: String): Int {
		val hue = abs(title.trim().lowercase().hashCode().toLong() % 360).toFloat()
		return Color.HSVToColor(floatArrayOf(hue, 0.38f, 0.42f))
	}

	/** The same hue, darker by enough to stand out from the background for the border trimming (more than 20 a channel). */
	private fun frameColorFor(title: String): Int {
		val hsv = FloatArray(3)
		Color.colorToHSV(colorFor(title), hsv)
		hsv[2] = 0.26f
		return Color.HSVToColor(hsv)
	}

	/** The cover as PNG bytes. */
	fun draw(title: String): ByteArray {
		val text = title.trim().ifEmpty { "?" }
		val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
		try {
			val canvas = Canvas(bitmap)
			canvas.drawColor(colorFor(text))
			// A darker frame along the edges. Covers are shown with their plain borders trimmed off (made for scans
			// with white margins); without it the whole plain background counts as border, and the title gets cut
			val frame = Paint().apply { color = frameColorFor(text) }
			canvas.drawRect(0f, 0f, WIDTH.toFloat(), FRAME.toFloat(), frame)
			canvas.drawRect(0f, (HEIGHT - FRAME).toFloat(), WIDTH.toFloat(), HEIGHT.toFloat(), frame)
			canvas.drawRect(0f, 0f, FRAME.toFloat(), HEIGHT.toFloat(), frame)
			canvas.drawRect((WIDTH - FRAME).toFloat(), 0f, WIDTH.toFloat(), HEIGHT.toFloat(), frame)
			val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
				color = Color.WHITE
				typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
			}
			val layout = fit(text, paint)
			val top = (HEIGHT - layout.height) / 2f
			val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
				color = Color.argb(150, 255, 255, 255)
				strokeWidth = 4f
			}
			canvas.drawLine(MARGIN.toFloat(), top - 40f, (WIDTH - MARGIN).toFloat(), top - 40f, rule)
			canvas.drawLine(MARGIN.toFloat(), top + layout.height + 40f, (WIDTH - MARGIN).toFloat(), top + layout.height + 40f, rule)
			canvas.save()
			canvas.translate(MARGIN.toFloat(), top)
			layout.draw(canvas)
			canvas.restore()
			return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
		} finally {
			bitmap.recycle()
		}
	}

	/** The largest size at which the title fits the page; a title too long for even the smallest is cut with dots. */
	private fun fit(text: String, paint: TextPaint): StaticLayout {
		val width = WIDTH - 2 * MARGIN
		var size = START_SIZE
		while (true) {
			paint.textSize = size
			val layout = build(text, paint, width, Int.MAX_VALUE)
			if (layout.height <= MAX_TEXT_HEIGHT) {
				return layout
			}
			if (size <= MIN_SIZE) {
				val lineHeight = (layout.height / layout.lineCount.coerceAtLeast(1)).coerceAtLeast(1)
				return build(text, paint, width, (MAX_TEXT_HEIGHT / lineHeight).coerceAtLeast(1))
			}
			size = (size - 4f).coerceAtLeast(MIN_SIZE)
		}
	}

	private fun build(text: String, paint: TextPaint, width: Int, maxLines: Int): StaticLayout =
		StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
			.setAlignment(Layout.Alignment.ALIGN_CENTER)
			.setEllipsize(TextUtils.TruncateAt.END)
			.setMaxLines(maxLines)
			.setLineSpacing(0f, 1.1f)
			.build()
}
