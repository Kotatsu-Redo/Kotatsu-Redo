package org.koitharu.kotatsu.wrap.ui.common

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * Outlines of Material 3 Expressive shapes as points in the unit square (x0, y0, x1, y1, ...).
 * Compose shapes and the share card's Canvas both draw from these, so the PNG uses the very same
 * cookies and clovers as the story.
 */
object ShapeGeometry {

	private const val STEPS = 240

	/**
	 * Polar outline whose radius dips [depth] of the way in between each of the [lobes]
	 * (cookie, clover, sunny). depth 0 is a circle. [petal] makes the dips sharp notches and the
	 * lobes round, which reads as a flower rather than a cookie.
	 */
	fun lobed(lobes: Int, depth: Float, rotationDegrees: Float = 0f, petal: Boolean = false): FloatArray =
		morph(lobes, depth, lobes, depth, 0f, rotationDegrees, petal)

	/** Radial blend of two lobed outlines sampled at the same angles; [t] 0 is A, 1 is B. */
	fun morph(
		lobesA: Int,
		depthA: Float,
		lobesB: Int,
		depthB: Float,
		t: Float,
		rotationDegrees: Float = 0f,
		petal: Boolean = false,
	): FloatArray {
		val out = FloatArray(STEPS * 2)
		val rotation = rotationDegrees / 180f * PI.toFloat()
		for (i in 0 until STEPS) {
			val a = i.toFloat() / STEPS * 2f * PI.toFloat()
			val ra = radius(lobesA, depthA, a, petal)
			val rb = radius(lobesB, depthB, a, petal)
			val r = 0.5f * (ra + (rb - ra) * t)
			out[i * 2] = 0.5f + r * cos(a + rotation)
			out[i * 2 + 1] = 0.5f + r * sin(a + rotation)
		}
		return out
	}

	private fun radius(lobes: Int, depth: Float, a: Float, petal: Boolean): Float = if (petal) {
		1f - depth * (1f - abs(cos(lobes * a / 2f)))
	} else {
		1f - depth * (1f - cos(lobes * a)) / 2f
	}

	/** |x|^n + |y|^n = 1: n 4 is a squircle, n between 1 and 2 a puffy diamond. */
	fun superellipse(exponent: Float, rotationDegrees: Float = 0f): FloatArray {
		val out = FloatArray(STEPS * 2)
		val rotation = rotationDegrees / 180.0 * PI
		val e = 2.0 / exponent
		for (i in 0 until STEPS) {
			val t = i.toDouble() / STEPS * 2 * PI
			val ct = cos(t)
			val st = sin(t)
			val x = abs(ct).pow(e) * sign(ct)
			val y = abs(st).pow(e) * sign(st)
			out[i * 2] = (x * cos(rotation) - y * sin(rotation)).toFloat()
			out[i * 2 + 1] = (x * sin(rotation) + y * cos(rotation)).toFloat()
		}
		return fit(out)
	}

	/**
	 * A polygon through [vertices] (unit-square x, y pairs) with every corner rounded by
	 * [rounding] (0 sharp, 1 as round as the shorter edge allows).
	 */
	fun roundedPolygon(vertices: FloatArray, rounding: Float): FloatArray {
		val n = vertices.size / 2
		val perCorner = 24
		val out = FloatArray(n * perCorner * 2)
		var k = 0
		for (i in 0 until n) {
			val px = vertices[((i + n - 1) % n) * 2]
			val py = vertices[((i + n - 1) % n) * 2 + 1]
			val cx = vertices[i * 2]
			val cy = vertices[i * 2 + 1]
			val nx = vertices[((i + 1) % n) * 2]
			val ny = vertices[((i + 1) % n) * 2 + 1]
			val lenIn = hypot(cx - px, cy - py)
			val lenOut = hypot(nx - cx, ny - cy)
			val cut = rounding * min(lenIn, lenOut) / 2f
			val ax = cx + (px - cx) / lenIn * cut
			val ay = cy + (py - cy) / lenIn * cut
			val bx = cx + (nx - cx) / lenOut * cut
			val by = cy + (ny - cy) / lenOut * cut
			for (s in 0 until perCorner) {
				val t = s.toFloat() / (perCorner - 1)
				val u = 1f - t
				// Quadratic Bézier with the sharp corner as its control point.
				out[k++] = u * u * ax + 2 * u * t * cx + t * t * bx
				out[k++] = u * u * ay + 2 * u * t * cy + t * t * by
			}
		}
		return out
	}

	/** Regular polygon with rounded corners, first vertex at the top. */
	fun regular(sides: Int, rounding: Float, rotationDegrees: Float = 0f): FloatArray {
		val v = FloatArray(sides * 2)
		for (i in 0 until sides) {
			val a = (rotationDegrees - 90f + 360f * i / sides) / 180f * PI.toFloat()
			v[i * 2] = 0.5f + 0.5f * cos(a)
			v[i * 2 + 1] = 0.5f + 0.5f * sin(a)
		}
		return fit(roundedPolygon(v, rounding))
	}

	/** Tall arch: a semicircle on top, softly rounded feet. */
	fun arch(): FloatArray {
		val top = 60
		val out = ArrayList<Float>(top * 2 + 100)
		for (i in 0..top) {
			val a = PI + PI * i / top
			out += (0.5 + 0.5 * cos(a)).toFloat()
			out += (0.5 + 0.5 * sin(a)).toFloat()
		}
		// Bottom-right then bottom-left corner of a rounded rectangle under the semicircle.
		val feet = roundedPolygon(floatArrayOf(1f, 0.5f, 1f, 1f, 0f, 1f, 0f, 0.5f), 0.35f)
		for (i in 24 until 72) {
			out += feet[i * 2]
			out += feet[i * 2 + 1]
		}
		return out.toFloatArray()
	}

	/** Scales and centres [points] uniformly so they touch the unit square. */
	fun fit(points: FloatArray): FloatArray {
		var minX = Float.MAX_VALUE
		var minY = Float.MAX_VALUE
		var maxX = -Float.MAX_VALUE
		var maxY = -Float.MAX_VALUE
		for (i in points.indices step 2) {
			minX = min(minX, points[i])
			maxX = max(maxX, points[i])
			minY = min(minY, points[i + 1])
			maxY = max(maxY, points[i + 1])
		}
		val scale = 1f / max(maxX - minX, maxY - minY)
		val offX = (1f - (maxX - minX) * scale) / 2f
		val offY = (1f - (maxY - minY) * scale) / 2f
		return FloatArray(points.size) { i ->
			if (i % 2 == 0) (points[i] - minX) * scale + offX else (points[i] - minY) * scale + offY
		}
	}
}

/** A Compose [Shape] stretched from unit-square [points] to whatever size it is drawn at. */
class OutlineShape(private val points: FloatArray) : Shape {

	override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
		val path = Path()
		for (i in points.indices step 2) {
			val x = points[i] * size.width
			val y = points[i + 1] * size.height
			if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
		}
		path.close()
		return Outline.Generic(path)
	}
}

/** The same outline as an android.graphics.Path in the given box, for the share card. */
fun FloatArray.toAndroidPath(left: Float, top: Float, width: Float, height: Float): android.graphics.Path {
	val path = android.graphics.Path()
	for (i in indices step 2) {
		val x = left + this[i] * width
		val y = top + this[i + 1] * height
		if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
	}
	path.close()
	return path
}

/** Squircle (superellipse, exponent 4): softer than a rounded rectangle, for covers and frames. */
val SquircleShape: Shape = OutlineShape(ShapeGeometry.superellipse(4f))

/** The Material 3 Expressive shape set the Wrap draws with. */
object ExpressiveShapes {

	/** 9-sided cookie: badges and small heroes. */
	fun cookie(depth: Float = 0.14f, rotation: Float = 0f): Shape = OutlineShape(ShapeGeometry.lobed(9, depth, rotation))

	/** 4-leaf clover. */
	fun clover(depth: Float = 0.42f, rotation: Float = 45f): Shape = OutlineShape(ShapeGeometry.lobed(4, depth, rotation))

	/** 12-point soft sun: medals. */
	fun sunny(depth: Float = 0.1f, rotation: Float = 0f): Shape = OutlineShape(ShapeGeometry.lobed(12, depth, rotation))

	/** Two lobed shapes blended, for spring morphs (clover into cookie and back). */
	fun morph(lobesA: Int, depthA: Float, lobesB: Int, depthB: Float, t: Float, rotation: Float = 0f): Shape =
		OutlineShape(ShapeGeometry.morph(lobesA, depthA, lobesB, depthB, t, rotation))

	val Cookie4: Shape = OutlineShape(ShapeGeometry.lobed(4, 0.1f, 45f))
	val Cookie6: Shape = OutlineShape(ShapeGeometry.lobed(6, 0.12f))
	val Cookie9: Shape = OutlineShape(ShapeGeometry.lobed(9, 0.14f))
	val Cookie12: Shape = OutlineShape(ShapeGeometry.lobed(12, 0.08f))
	val Clover4: Shape = OutlineShape(ShapeGeometry.lobed(4, 0.42f, 45f))
	val Clover8: Shape = OutlineShape(ShapeGeometry.lobed(8, 0.3f))
	val Sunny: Shape = OutlineShape(ShapeGeometry.lobed(12, 0.1f))
	val SoftBurst: Shape = OutlineShape(ShapeGeometry.lobed(14, 0.2f))
	val Flower: Shape = OutlineShape(ShapeGeometry.lobed(8, 0.3f, petal = true))
	val PuffyDiamond: Shape = OutlineShape(ShapeGeometry.superellipse(1.4f))
	val Pentagon: Shape = OutlineShape(ShapeGeometry.regular(5, 0.45f))
	val Triangle: Shape = OutlineShape(ShapeGeometry.regular(3, 0.5f))
	val Arch: Shape = OutlineShape(ShapeGeometry.arch())

	/** Slanted badge: a parallelogram with soft corners, for stickers and annotations. */
	val Slanted: Shape = OutlineShape(
		ShapeGeometry.roundedPolygon(floatArrayOf(0.08f, 0f, 1f, 0f, 0.92f, 1f, 0f, 1f), 0.7f),
	)
}
