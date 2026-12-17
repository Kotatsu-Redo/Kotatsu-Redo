package org.koitharu.kotatsu.sourcescore.ui.avatar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.PathParser
import java.util.concurrent.ConcurrentHashMap

private val Ink = Color(0xFF1E1B24)
private val WarmWhite = Color(0xFFFFF9E9)
private val Pink = Color(0xFFFF899E)
private val Gold = Color(0xFFFFCF60)
private val VelvetPlum = Color(0xFF682D55)
private val IceBlue = Color(0xFFA6DFFF)
private val LavenderRim = Color(0xFFBAA4FA)
private val MintRim = Color(0xFF78E3CF)
private val AvatarStroke = Stroke(
	width = 2.8f,
	cap = StrokeCap.Round,
	join = StrokeJoin.Round,
)

private val pathCache = ConcurrentHashMap<String, Path>()

private fun cachedPath(data: String): Path = pathCache.getOrPut(data) {
	PathParser.createPathFromPathData(data).asComposePath()
}

private val badgeClipPath: Path by lazy {
	Path().apply { addOval(Rect(2f, 2f, 98f, 98f)) }
}

private val fullClipPath: Path by lazy {
	Path().apply { addOval(Rect(0f, 0f, 100f, 100f)) }
}

@Composable
fun CommunityAvatar(
	spec: AvatarSpec,
	modifier: Modifier = Modifier,
	showBorder: Boolean = true,
) {
	Canvas(modifier = modifier) {
		drawAvatar(spec = spec, showBorder = showBorder)
	}
}

/**
 * Renders an [AvatarSpec] onto a cached [BitmapDrawable] using the exact same Compose [DrawScope]
 * drawing engine — zero duplicated paths, zero RecyclerView ComposeView overhead.
 */
object AvatarDrawableCache {

	private val bitmaps = object : LruCache<String, Bitmap>(128) {}

	fun getDrawable(context: Context, spec: AvatarSpec, sizeDp: Int): BitmapDrawable {
		val density = context.resources.displayMetrics.density
		val sizePx = (sizeDp * density).toInt().coerceAtLeast(1)
		val key = "${spec.encode()}@$sizePx"
		val bitmap = bitmaps.get(key) ?: renderBitmap(spec, sizePx, density).also { bitmaps.put(key, it) }
		return BitmapDrawable(context.resources, bitmap)
	}

	private fun renderBitmap(spec: AvatarSpec, sizePx: Int, density: Float): Bitmap {
		val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
		val imageBitmap: ImageBitmap = bmp.asImageBitmap()
		val canvas = ComposeCanvas(imageBitmap)
		CanvasDrawScope().draw(
			density = Density(density),
			layoutDirection = LayoutDirection.Ltr,
			canvas = canvas,
			size = Size(sizePx.toFloat(), sizePx.toFloat()),
		) {
			drawAvatar(spec = spec, showBorder = true)
		}
		return bmp
	}
}

fun DrawScope.drawAvatar(spec: AvatarSpec, showBorder: Boolean = true) {
	val side = size.minDimension
	if (side <= 0f) return
	val factor = side / 100f
	translate(
		left = (size.width - side) / 2f,
		top = (size.height - side) / 2f,
	) {
		scale(scaleX = factor, scaleY = factor, pivot = Offset.Zero) {
			when (spec.family) {
				AvatarFamily.KOTOTORO -> drawKototoro(spec.state)
				AvatarFamily.GEOMETRIC_CAT -> drawGeometricCat(spec.state)
				AvatarFamily.FANTASY_FOLK -> drawFantasyFolk(spec.state)
				AvatarFamily.FANTASY_CREATURES -> drawFamiliar(spec.state)
			}
			if (spec.hasCrown) {
				clipPath(badgeClipPath) {
					drawUniversalCrown(spec)
				}
			}
			if (spec.frame != AvatarFrame.NONE) {
				drawAvatarFrame(spec.frame)
			} else if (showBorder) {
				drawCircle(
					color = Ink.copy(alpha = 0.16f),
					radius = 48.5f,
					center = Offset(50f, 50f),
					style = Stroke(width = 1.4f),
				)
			}
		}
	}
}

// -- Shared drawing helpers (100x100 logical coordinates) ---------------------------------------

private fun DrawScope.drawSvgPath(
	d: String,
	fill: Color? = null,
	stroke: Color? = Ink,
) {
	val path = cachedPath(d)
	if (fill != null) drawPath(path, fill)
	if (stroke != null) drawPath(path, stroke, style = AvatarStroke)
}

private fun DrawScope.drawFlatPath(d: String, fill: Color = Ink) = drawSvgPath(d, fill = fill, stroke = null)

private fun DrawScope.drawOvalShape(
	cx: Float,
	cy: Float,
	rx: Float,
	ry: Float = rx,
	fill: Color? = Ink,
	stroke: Color? = null,
) {
	val topLeft = Offset(cx - rx, cy - ry)
	val sz = Size(rx * 2f, ry * 2f)
	if (fill != null) drawOval(fill, topLeft, sz)
	if (stroke != null) drawOval(stroke, topLeft, sz, style = AvatarStroke)
}

private fun DrawScope.drawRoundRectShape(
	x: Float,
	y: Float,
	w: Float,
	h: Float,
	rx: Float,
	fill: Color? = null,
	stroke: Color? = Ink,
) {
	val topLeft = Offset(x, y)
	val sz = Size(w, h)
	val radius = CornerRadius(rx, rx)
	if (fill != null) drawRoundRect(fill, topLeft, sz, radius)
	if (stroke != null) drawRoundRect(stroke, topLeft, sz, radius, style = AvatarStroke)
}

private inline fun DrawScope.mirrored(block: DrawScope.() -> Unit) {
	block()
	scale(scaleX = -1f, scaleY = 1f, pivot = Offset(50f, 0f)) {
		block()
	}
}

private fun DrawScope.drawFourPointStar(cx: Float, cy: Float, fill: Color) {
	translate(cx, cy) {
		drawSvgPath("M0 -9L3 -3L9 0L3 3L0 9L-3 3L-9 0L-3 -3Z", fill = fill, stroke = Ink)
	}
}

private fun DrawScope.drawKotoEye(type: Int, fill: Color, highlight: Color) {
	when (type) {
		0 -> drawFlatPath("M4 -5A6.5 6.5 0 1 0 4 5L0 0Z", fill)
		1 -> {
			drawOvalShape(0f, 0f, 6f, 6f, fill = fill)
			drawOvalShape(2f, -2f, 2f, 2f, fill = highlight)
		}
		2 -> drawSvgPath("M-6 2Q0 -8 6 2", fill = null, stroke = fill)
		3 -> drawSvgPath("M-6 -1Q0 5 6 -1", fill = null, stroke = fill)
	}
}

private fun DrawScope.drawSharedEyes(type: Int, x: Float = 33f, y: Float = 50f) {
	val xs = floatArrayOf(x, 100f - x)
	for (i in xs.indices) {
		translate(xs[i], y) {
			when (type) {
				0 -> {
					drawOvalShape(0f, 0f, 5f, 6.6f, fill = Ink)
					drawOvalShape(-1.3f, -2.5f, 1.9f, 1.9f, fill = WarmWhite)
				}
				1 -> drawSvgPath("M-5 1Q0 -6 5 1", fill = null, stroke = Ink)
				2 -> drawSvgPath("M-5 -1Q0 5 5 -1", fill = null, stroke = Ink)
				3 -> {
					if (i == 1) {
						drawSvgPath("M-5 1Q0 -6 5 1", fill = null, stroke = Ink)
					} else {
						drawOvalShape(0f, 0f, 5f, 6.6f, fill = Ink)
						drawOvalShape(-1.3f, -2.5f, 1.9f, 1.9f, fill = WarmWhite)
					}
				}
			}
		}
	}
}

private fun DrawScope.drawCheeks(x: Float, y: Float) {
	mirrored { drawOvalShape(x, y, 5.3f, 2.8f, fill = Pink) }
}

private fun DrawScope.drawNose() {
	drawFlatPath("M46 0Q50 -2 54 0Q54 3 50 5Q46 3 46 0", Ink)
}

private fun DrawScope.drawCurlMouth() {
	drawSvgPath("M42 3Q46 9 50 3Q54 9 58 3")
}

private fun DrawScope.drawBlep() {
	drawSvgPath("M45 3V7C45 14 55 14 55 7V3Z", fill = Pink)
}

private fun DrawScope.drawLaugh() {
	drawSvgPath("M42 1H58C57 15 43 15 42 1Z", fill = Pink)
}

private fun DrawScope.drawKittyMouth(type: Int) {
	drawNose()
	when (type) {
		0 -> drawCurlMouth()
		1 -> translate(0f, 3f) { drawLaugh() }
		2 -> translate(0f, 2f) {
			drawBlep()
			drawCurlMouth()
		}
		3 -> drawOvalShape(50f, 10f, 3.2f, 3.5f, fill = Ink)
	}
}

private fun DrawScope.drawCatCoat(type: Int, shadow: Color, highlight: Color) {
	when (type) {
		0 -> Unit
		1 -> {
			mirrored {
				drawFlatPath("M35 14L39 37L43 14M8 46L26 51L8 54M10 58L24 60L11 66", shadow)
			}
			drawFlatPath("M44 13L50 40L56 13", shadow)
		}
		2 -> {
			drawFlatPath("M8 8H53Q47 15 43 31Q36 47 14 47Z", shadow)
			drawOvalShape(76f, 68f, 16f, 16f, fill = highlight)
		}
		3 -> drawFlatPath("M50 32Q44 54 16 66V92H84V66Q56 54 50 32", highlight)
	}
}

private fun DrawScope.drawCollar(type: Int, accent: Color, shadow: Color, highlight: Color) {
	drawSvgPath("M24 105Q25 72 50 71Q75 72 76 105", fill = shadow)
	when (type) {
		0 -> {
			drawSvgPath("M29 77Q50 84 71 77L69 87Q50 94 31 87Z", fill = accent)
			drawOvalShape(50f, 90f, 6.4f, 6.4f, fill = Gold, stroke = Ink)
			drawSvgPath("M48 91H52")
		}
		1 -> {
			drawSvgPath("M32 89L28 75Q50 82 72 75L68 89Q50 96 32 89Z", fill = accent)
			drawSvgPath("M58 90L68 87L71 103H59Z", fill = highlight)
		}
		2 -> {
			drawSvgPath("M50 86L33 79Q28 85 33 94L50 88L67 94Q72 85 67 79Z", fill = accent)
			drawOvalShape(50f, 87f, 4f, 4f, fill = Gold, stroke = Ink)
		}
		3 -> {
			drawSvgPath("M27 81L50 96L73 81L67 74H33Z", fill = accent)
			drawSvgPath("M44 84L50 79L56 84L50 91Z", fill = Gold)
		}
		// 4 = Starlight Halo (drawn above head after species/cat drawing)
		// 5 = Velvet Cloak (supporter)
		5 -> {
			drawSvgPath("M21 91L28 74L50 84L72 74L79 91L50 99Z", fill = VelvetPlum, stroke = Ink)
			drawSvgPath("M28 78L50 90L72 78", fill = null, stroke = Gold)
			drawSvgPath("M44 87L50 82L56 87L50 93Z", fill = Gold, stroke = Ink)
		}
	}
}

private fun DrawScope.drawStarlightHalo(bg: Color) {
	drawOvalShape(50f, 16f, 17f, 6f, fill = Gold, stroke = Ink)
	drawOvalShape(50f, 16f, 11f, 2.4f, fill = bg, stroke = null)
}

// -- 1. KOTOTORO (faithful launcher-icon silhouette + rotated reading items) --------------------

private fun DrawScope.drawKototoro(state: List<Int>) {
	val tone = state[0]
	val coatType = state[1]
	val eyeType = state[2]
	val readingType = state[3]
	val skyType = state[4]

	val pal = KOTO_PALETTES[tone]
	val dark = tone == 0
	val featureInk = if (dark) pal.bg else Ink
	val markColor = if (dark) pal.accent else pal.shade

	clipPath(badgeClipPath) {
		drawCircle(color = pal.bg, radius = 48f, center = Offset(50f, 50f))

		// Sky
		when (skyType) {
			0 -> Unit
			1 -> drawFlatPath("M46 9A11 11 0 1 0 60 23Q44 26 46 9Z", if (dark) pal.light else pal.shade)
			2 -> {
				drawFourPointStar(49f, 20f, pal.accent)
				drawFourPointStar(67f, 27f, pal.light)
			}
			3 -> {
				drawOvalShape(52f, 20f, 10f, 10f, fill = pal.accent, stroke = Ink)
				drawSvgPath("M36 26L68 14", fill = null, stroke = if (dark) pal.light else pal.shade)
			}
			// 4 = Solar Eclipse (supporter)
			4 -> {
				drawOvalShape(50f, 21f, 12f, 12f, fill = Gold, stroke = Ink)
				drawOvalShape(51f, 20f, 7.8f, 7.8f, fill = Ink, stroke = null)
			}
		}

		// Iconic Kotatsu-Redo launcher silhouette
		drawSvgPath(
			d = "M-5 21Q30 24 57 42Q69 36 76 39Q81 42 67 54Q74 66 68 81Q82 86 87 101H-5Z",
			fill = pal.main,
			stroke = if (dark) null else Ink,
		)

		// Coat markings
		when (coatType) {
			0 -> Unit
			1 -> drawFlatPath("M13 26L21 28L19 44Z M26 29L34 32L29 46Z M61 57L70 61L71 67Z", markColor)
			2 -> {
				drawOvalShape(18f, 44f, 9f, 9f, fill = markColor)
				drawOvalShape(31f, 35f, 5f, 5f, fill = markColor)
				drawOvalShape(58f, 72f, 6f, 6f, fill = markColor)
			}
			3 -> drawFlatPath(
				"M1 27Q40 35 23 44Q10 49 1 47Z M47 92Q46 79 56 81Q68 82 73 97H47Z",
				pal.light,
			)
		}

		// Eyes (opposing half-moons from the launcher icon, or rotated expressions)
		if (eyeType == 0) {
			drawFlatPath(
				"M47 48A6 6 0 1 0 46 58L43 53L48 54Z M47 82A6 6 0 1 1 46 72L43 77L48 76Z",
				featureInk,
			)
		} else {
			translate(43f, 65f) {
				rotate(90f, pivot = Offset.Zero) {
					val eyeHighlight = if (dark) pal.accent else pal.light
					translate(-12f, 0f) { drawKotoEye(eyeType, featureInk, eyeHighlight) }
					translate(12f, 0f) { drawKotoEye(eyeType, featureInk, eyeHighlight) }
				}
			}
		}

		// Sideways triangular nose pointing toward the reading item
		drawFlatPath("M30 65L37 60Q40 65 37 70Z", featureInk)

		// Reading item: Phone is already landscape like the icon; Manga, E-reader & Spellbook
		// rotate +90 degrees clockwise around (15, 72) to match Kototoro's sideways gaze.
		when (readingType) {
			0 -> {
				drawRoundRectShape(1f, 64f, 26f, 19f, 1f, fill = featureInk, stroke = if (dark) null else Ink)
				drawOvalShape(22f, 68f, 1.9f, 1.9f, fill = pal.main)
				drawOvalShape(16.5f, 68f, 1.6f, 1.6f, fill = pal.main)
			}
			1 -> rotate(90f, pivot = Offset(15f, 72f)) {
				drawSvgPath(
					"M3 62Q9 59 15 65Q21 59 27 62V82Q21 80 15 85Q9 80 3 82Z",
					fill = pal.light,
					stroke = Ink,
				)
				drawSvgPath("M15 65V84")
				drawSvgPath("M19 69L23 67M19 75L23 73")
			}
			2 -> rotate(90f, pivot = Offset(15f, 72f)) {
				drawRoundRectShape(6f, 59f, 18f, 26f, 3f, fill = featureInk, stroke = Ink)
				drawRoundRectShape(9f, 62f, 12f, 17f, 1f, fill = pal.light, stroke = null)
				drawOvalShape(15f, 82f, 1.5f, 1.5f, fill = pal.light)
			}
			3 -> rotate(90f, pivot = Offset(15f, 72f)) {
				drawSvgPath("M4 62L15 66L26 62V83L15 87L4 83Z", fill = pal.shade, stroke = Ink)
				drawFourPointStar(15f, 74f, pal.accent)
				drawSvgPath("M11 58L9 53M19 58L21 53", fill = null, stroke = if (dark) pal.light else pal.shade)
			}
		}
	}
}

// -- 2. GEOMETRIC CAT (cuter seamless silhouette + 4 face forms + 4 mouths) ---------------------

private fun DrawScope.drawGeometricCat(state: List<Int>) {
	val pal = SHARED_PALETTES[state[0]]
	val faceForm = state[1]
	val earsType = state[2]
	val coatType = state[3]
	val eyeType = state[4]
	val mouthType = state[5]
	val accessoryType = state[6]

	val rightEar = when (earsType) {
		0 -> "L78 11Q88 4 84 44"
		1 -> "Q86 5 84 44"
		2 -> "Q89 5 91 29L84 44"
		else -> "L81 18Q96 17 84 44"
	}
	val cheeksPath = when (faceForm) {
		0 -> "C98 95 2 95 16 44"
		1 -> "L92 49L84 53L91 61L82 63Q80 82 50 82Q20 82 18 63L9 61L16 53L8 49L16 44"
		2 -> "C80 95 20 95 16 44"
		else -> "C108 75 78 83 50 83C22 83 -8 75 16 44"
	}
	val leftEar = when (earsType) {
		0 -> "Q12 4 22 11Z"
		1 -> "Q14 5 36 25Z"
		2 -> "L9 29Q11 5 36 25Z"
		else -> "Q4 17 19 18Z"
	}
	val headData = "M36 25Q50 21 64 25$rightEar$cheeksPath$leftEar"
	val innerEar = when (earsType) {
		0 -> "M22 18L32 29L21 35Z"
		1 -> "M23 25L31 30L22 36Z"
		2 -> "M15 27Q17 18 30 29L19 36Z"
		else -> "M14 25L30 29L19 36Z"
	}
	val whiskers = if (faceForm == 1) "M9 55L21 58M12 69L21 65" else "M8 55L20 58M9 67L20 64"

	clipPath(fullClipPath) {
		drawCircle(color = pal.bg, radius = 50f, center = Offset(50f, 50f))
		drawCollar(accessoryType, pal.accent, pal.shadow, pal.highlight)

		val headPath = cachedPath(headData)
		drawPath(headPath, pal.primary)
		clipPath(headPath) {
			drawCatCoat(coatType, pal.shadow, pal.highlight)
		}
		drawPath(headPath, Ink, style = AvatarStroke)

		mirrored { drawFlatPath(innerEar, Pink) }
		mirrored { drawOvalShape(45f, 63f, 9f, 7f, fill = pal.highlight) }
		drawSharedEyes(eyeType, 34f, 51f)
		drawCheeks(28f, 61f)
		translate(0f, 57f) { drawKittyMouth(mouthType) }
		mirrored { drawSvgPath(whiskers) }
		if (accessoryType == 4) {
			drawStarlightHalo(pal.bg)
		}
	}
}

// -- 3. FANTASY FOLK (Human, Neko-mimi, Elf, Mage, Kitsune — Oni removed) -----------------------

private fun DrawScope.drawFantasyFolk(state: List<Int>) {
	val pal = SHARED_PALETTES[state[0]]
	val heritage = state[1]
	val faceForm = state[2]
	val fringeType = state[3]
	val eyeType = state[4]
	val mouthType = state[5]
	val outfitType = state[6]

	val faceData = "M20 43Q19 17 50 17Q81 17 80 43" + when (faceForm) {
		0 -> "C85 93 15 93 20 43Z"
		1 -> "L77 61Q72 71 50 82Q28 71 23 61Z"
		2 -> "Q99 82 50 82Q1 82 20 43Z"
		else -> "L72 63L50 84L28 63Z"
	}
	val fringeData = "M19 45Q14 13 50 12Q86 13 81 45" + when (fringeType) {
		0 -> "L69 32L64 42L51 32L43 44L38 33Z"
		1 -> "Q61 44 57 28Q46 45 19 45Z"
		2 -> "L74 41H54L50 33L46 41H26Z"
		3 -> "L66 29L65 40L54 35L46 46L41 34L29 40L31 30Z"
		else -> "Q71 46 64 33Q59 44 50 31Q43 46 33 34Q31 45 19 45Z"
	}

	clipPath(fullClipPath) {
		drawCircle(color = pal.bg, radius = 50f, center = Offset(50f, 50f))

		// Back hair
		drawSvgPath("M12 79L14 38C15 -4 85 -4 86 38L88 79Z", fill = pal.shadow)

		// Ears (Elf elongated vs standard)
		if (heritage == 2) {
			mirrored {
				drawSvgPath("M28 52L4 42Q8 64 26 62Z", fill = pal.skin)
				drawSvgPath("M13 51L21 56")
			}
		} else {
			mirrored { drawOvalShape(20f, 54f, 7f, 8f, fill = pal.skin, stroke = Ink) }
		}

		// Shoulders & outfit
		drawSvgPath("M16 104Q18 73 50 73Q82 73 84 104", fill = pal.accent)
		when (outfitType) {
			0, 4, 5 -> {
				drawSvgPath("M26 79L50 95L74 79L63 72H37Z", fill = pal.highlight)
				drawOvalShape(50f, 89f, 4f, 4f, fill = Gold, stroke = Ink)
			}
			1 -> {
				drawSvgPath("M26 76Q50 81 74 76L72 89Q50 96 28 89Z", fill = pal.primary)
				drawSvgPath("M41 88L60 83")
			}
			2 -> {
				drawSvgPath("M28 77L60 104H72L38 75Z", fill = pal.highlight)
				drawSvgPath("M72 77L40 104H28L62 75Z", fill = pal.shadow)
			}
			3 -> {
				mirrored { drawSvgPath("M25 81L32 71L50 81L39 94Z", fill = WarmWhite) }
				drawSvgPath("M45 87H55L53 100H47Z", fill = pal.shadow)
			}
			// 6 = Noble Mantle (supporter)
			6 -> {
				drawSvgPath("M17 104Q17 82 29 74L50 85L71 74Q83 82 83 104Z", fill = VelvetPlum, stroke = Ink)
				drawSvgPath("M28 77L50 91L72 77", fill = null, stroke = Gold)
				drawSvgPath("M44 87L50 81L56 87L50 94Z", fill = Gold, stroke = Ink)
			}
		}

		// Face & fringe
		drawSvgPath(faceData, fill = pal.skin)
		drawSvgPath(fringeData, fill = pal.primary)

		// Heritage overlays: 0=Human, 1=Neko-mimi, 2=Elf, 3=Mage, 4=Kitsune-mimi
		when (heritage) {
			1 -> mirrored {
				drawSvgPath("M14 36Q12 10 21 13L37 21Z", fill = pal.primary)
				drawFlatPath("M19 28L19 18L29 22Z", Pink)
			}
			3 -> {
				drawSvgPath("M6 38L19 24L39 3L68 6L59 13L78 24L94 38Q50 28 6 38Z", fill = pal.shadow)
				drawSvgPath("M17 27Q50 17 83 27L94 38Q50 28 6 38Z", fill = pal.accent)
				drawOvalShape(50f, 27f, 5f, 5f, fill = Gold, stroke = Ink)
			}
			4 -> mirrored {
				drawSvgPath("M13 35L20 11L35 17Z", fill = pal.primary)
				drawFlatPath("M18 27L22 16L29 18Z", pal.highlight)
				drawFlatPath("M23 51L31 57L23 55Z", pal.shadow)
			}
		}

		// Supporter head ornaments for outfits 4 (Sovereign Tiara) & 5 (Astral Crown)
		if (outfitType == 4 || outfitType == 5) {
			val yOffset = if (heritage == 3) 5f else 0f
			translate(0f, yOffset) {
				if (outfitType == 4) {
					drawSvgPath("M29 17L43 22L50 10L57 22L71 17L62 29H38Z", fill = Gold, stroke = Ink)
					drawOvalShape(50f, 23f, 3f, 4f, fill = pal.accent, stroke = null)
				} else {
					drawSvgPath("M29 18L50 25L71 18L64 28H36Z", fill = pal.shadow, stroke = Ink)
					drawFourPointStar(50f, 20f, Gold)
				}
			}
		}

		// Expression
		drawSharedEyes(eyeType, 36f, 53f)
		drawCheeks(30f, 62f)
		translate(0f, 63f) {
			when (mouthType) {
				0 -> drawSvgPath("M43 2Q50 10 57 2")
				1 -> drawLaugh()
				2 -> drawSvgPath("M46 4H54")
				3 -> {
					drawSvgPath("M43 2Q50 7 58 1")
					drawSvgPath("M49 4L54 11L59 2Z", fill = WarmWhite)
				}
				4 -> drawOvalShape(50f, 5f, 3.8f, 4.6f, fill = Ink)
			}
		}
	}
}

// -- 4. FAMILIARS (Kitsune, Owl, Wolf, Frog — Dragon & Slime removed) ---------------------------

private fun DrawScope.drawFamiliar(state: List<Int>) {
	val pal = SHARED_PALETTES[state[0]]
	val species = state[1]
	val eyeType = state[2]
	val mouthType = state[3]
	val accessoryType = state[4]

	clipPath(fullClipPath) {
		drawCircle(color = pal.bg, radius = 50f, center = Offset(50f, 50f))
		drawCollar(accessoryType, pal.accent, pal.shadow, pal.highlight)

		when (species) {
			// 0 = Kitsune, 2 = Wolf
			0, 2 -> {
				val fox = species == 0
				mirrored {
					drawSvgPath(
						if (fox) "M21 45L14 7L44 28Z" else "M16 48L21 12L43 34Z",
						fill = pal.shadow,
					)
					drawFlatPath(
						if (fox) "M24 37L21 20L34 30Z" else "M22 39L25 24L35 33Z",
						Pink,
					)
				}
				drawSvgPath(
					if (fox) {
						"M9 58L28 30L50 21L72 30L91 58L50 83Z"
					} else {
						"M12 64L18 37L39 23H61L82 37L88 64L78 62L80 70L50 82L20 70L22 62Z"
					},
					fill = pal.primary,
				)
				drawFlatPath(
					if (fox) {
						"M13 57L36 60L50 54L64 60L87 57L50 81Z"
					} else {
						"M19 56L33 60L50 42L67 60L81 56L71 70L50 80L29 70Z"
					},
					pal.highlight,
				)
				mirrored {
					drawFlatPath(
						if (fox) "M23 46L38 38L34 33Z" else "M20 39L41 40L30 33Z",
						if (fox) pal.accent else pal.shadow,
					)
				}
				drawSharedEyes(eyeType)
				translate(0f, 59f) {
					drawNose()
					translate(0f, 2f) {
						when (mouthType) {
							0 -> drawSvgPath("M43 4Q50 11 57 4")
							1 -> drawCurlMouth()
							2 -> drawLaugh()
							3 -> {
								drawBlep()
								drawCurlMouth()
							}
						}
					}
				}
			}

			// 1 = Owl
			1 -> {
				drawSvgPath("M14 16L37 24Q50 20 63 24L86 16L82 39C100 95 0 95 18 39Z", fill = pal.shadow)
				mirrored { drawOvalShape(34f, 50f, 18f, 20f, fill = pal.highlight, stroke = Ink) }
				drawSharedEyes(eyeType)
				when (mouthType) {
					0 -> drawSvgPath("M42 55L50 49L58 55L50 65Z", fill = Gold)
					1 -> {
						drawSvgPath("M39 54Q50 44 61 54L50 61Z", fill = Gold)
						drawSvgPath("M42 55Q50 60 58 55")
					}
					2 -> {
						drawSvgPath("M40 54L50 48L60 54L50 69Z", fill = Gold)
						drawFlatPath("M43 55H57L50 64Z", Ink)
					}
					3 -> {
						drawSvgPath("M45 55L50 49L55 55L50 65Z", fill = Gold)
						drawOvalShape(50f, 56f, 2.8f, 2.8f, fill = Ink)
					}
				}
				mirrored { drawSvgPath("M38 72L42 75L45 72") }
			}

			// 3 = Frog
			3 -> {
				drawSvgPath("M12 57Q14 39 50 39Q86 39 88 57C95 90 5 90 12 57Z", fill = pal.primary)
				mirrored {
					drawOvalShape(31f, 39f, 16f, 17f, fill = pal.primary, stroke = Ink)
					drawOvalShape(31f, 40f, 11f, 11f, fill = pal.highlight)
				}
				drawSharedEyes(eyeType, 31f, 40f)
				drawCheeks(23f, 58f)
				mirrored { drawOvalShape(46f, 53f, 1.6f, 1.6f, fill = Ink) }
				when (mouthType) {
					0 -> drawSvgPath("M26 61Q50 78 74 61")
					1 -> drawSvgPath("M26 61Q40 73 50 62Q60 73 74 61")
					2 -> drawSvgPath("M29 60H71Q50 88 29 60Z", fill = Pink)
					3 -> {
						translate(0f, 59f) { drawBlep() }
						drawSvgPath("M28 61Q50 66 72 61")
					}
				}
			}
		}

		if (accessoryType == 4) {
			drawStarlightHalo(pal.bg)
		}
	}
}

// -- Universal Supporter Head Crown (fits cleanly on ANY character's head) ----------------------

private const val CURVED_CROWN_PATH = "M34 14L43 19L50 8L57 19L66 14L62 28Q50 25 38 28Z"

private fun DrawScope.drawUniversalCrown(spec: AvatarSpec) {
	when (spec.family) {
		AvatarFamily.KOTOTORO -> {
			// Kototoro lies sideways facing left; forehead curve between ears sits at x=68..71, y=54..81.
			// Seated snugly into the forehead (base at x=66.6, zero floating gap), tips pointing right.
			translate(73.5f, 67f) {
				rotate(90f, pivot = Offset.Zero) {
					scale(0.86f, 0.86f, pivot = Offset.Zero) {
						translate(-50f, -20f) {
							drawSvgPath(CURVED_CROWN_PATH, fill = Gold, stroke = Ink)
						}
					}
				}
			}
		}
		AvatarFamily.GEOMETRIC_CAT -> {
			drawSvgPath("M34 13L43 18L50 8L57 18L66 13L62 27Q50 24 38 27Z", fill = Gold, stroke = Ink)
		}
		AvatarFamily.FANTASY_FOLK -> {
			val yOffset = if (spec.state[1] == 3) 6f else 0f // Mage hat band
			translate(0f, yOffset) {
				drawSvgPath("M33 12L43 17L50 7L57 17L67 12L62 25Q50 23 38 25Z", fill = Gold, stroke = Ink)
			}
		}
		AvatarFamily.FANTASY_CREATURES -> {
			val isFrog = spec.state[1] == 3
			if (isFrog) {
				translate(10f, 6f) {
					scale(0.8f, 0.8f, pivot = Offset.Zero) {
						drawSvgPath("M34 13L43 18L50 8L57 18L66 13L62 27Q50 24 38 27Z", fill = Gold, stroke = Ink)
					}
				}
			} else {
				drawSvgPath("M34 13L43 18L50 8L57 18L66 13L62 27Q50 24 38 27Z", fill = Gold, stroke = Ink)
			}
		}
	}
}

// -- Clean Supporter Edge Frames ----------------------------------------------------------------

private fun DrawScope.drawAvatarFrame(frame: AvatarFrame) {
	val ringColor = when (frame) {
		AvatarFrame.NONE -> return
		AvatarFrame.GILDED_EDGE -> Gold
		AvatarFrame.NORTH_STAR -> IceBlue
		AvatarFrame.TWILIGHT_ORBIT -> LavenderRim
	}
	drawCircle(color = Ink, radius = 48.2f, center = Offset(50f, 50f), style = AvatarStroke)
	drawCircle(color = Ink, radius = 45.4f, center = Offset(50f, 50f), style = AvatarStroke)
	drawCircle(color = ringColor, radius = 46.8f, center = Offset(50f, 50f), style = AvatarStroke)
	when (frame) {
		AvatarFrame.NORTH_STAR -> drawFourPointStar(78f, 22f, WarmWhite)
		AvatarFrame.TWILIGHT_ORBIT -> drawSvgPath("M3.2 50A46.8 46.8 0 0 0 96.8 50", fill = null, stroke = MintRim)
		else -> Unit
	}
}
