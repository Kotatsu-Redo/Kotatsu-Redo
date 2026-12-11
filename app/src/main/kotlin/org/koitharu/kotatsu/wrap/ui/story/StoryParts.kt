package org.koitharu.kotatsu.wrap.ui.story

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.koitharu.kotatsu.wrap.domain.WrapTitle
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.Reveal
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import org.koitharu.kotatsu.wrap.ui.common.rememberCover
import org.koitharu.kotatsu.wrap.ui.common.rememberSpringIn
import org.koitharu.kotatsu.wrap.ui.heroNumber
import org.koitharu.kotatsu.wrap.ui.share.WrapShareCard
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One slide's colours: a vivid surface with its ink, and three accents that stand out against it,
 * each with its own ink. The first accent is the slide's own family, the other two come from
 * contrasting families, so a slide reads as one clear colour with a couple of playful pops.
 */
@Immutable
internal data class Palette(
	val bg: Color,
	val on: Color,
	val a1: Color,
	val onA1: Color,
	val a2: Color,
	val onA2: Color,
	val a3: Color,
	val onA3: Color,
) {
	val muted: Color get() = on.copy(alpha = 0.84f)
	val faint: Color get() = on.copy(alpha = 0.12f)
	val ghost: Color get() = on.copy(alpha = 0.07f)
}

/**
 * The slide palette for this family. Dark mode swaps the vivid surface for the deep one. Accents
 * are pastels on a dark-inked surface; on a light surface (marigold in light mode) pastels would
 * wash out, so the accents switch to the strong tones instead.
 */
internal fun WrapHue.palette(dark: Boolean): Palette {
	val bg = Color(surface(dark))
	val lightSurface = bg.luminance() > 0.5f
	val (second, third) = partners
	fun accent(hue: WrapHue, own: Boolean): Pair<Color, Color> = when {
		!lightSurface -> Color(hue.pastel) to Color(hue.onPastel)
		own -> Color(hue.deep) to Color(hue.onDeep)
		else -> Color(hue.vivid) to Color(hue.onVivid)
	}
	val (a1, onA1) = accent(this, own = true)
	val (a2, onA2) = accent(second, own = false)
	val (a3, onA3) = accent(third, own = false)
	return Palette(bg, Color(onSurface(dark)), a1, onA1, a2, onA2, a3, onA3)
}

/** A decorative shape behind a slide. Position and size are fractions of the slide's width/height. */
@Immutable
internal data class Blob(
	val shape: Shape,
	val color: Color,
	val size: Float,
	val x: Float,
	val y: Float,
	/** Whole turns per minute, so the loop is seamless; negative turns the other way. */
	val turns: Int = 0,
	val rotation: Float = 0f,
)

/** Slow shared clock for every looping motion on a slide: 0 → 1 once a minute. */
@Composable
internal fun rememberMinuteClock(): State<Float> = rememberInfiniteTransition(label = "clock").animateFloat(
	initialValue = 0f,
	targetValue = 1f,
	animationSpec = infiniteRepeatable(tween(60_000, easing = LinearEasing), RepeatMode.Restart),
	label = "minute",
)

/**
 * The slide body: oversized shapes bleeding off the edges behind, then the content column.
 * Shapes spring in with the slide, then turn and breathe slowly.
 */
@Composable
internal fun SlideFrame(
	key: Int,
	blobs: List<Blob>,
	content: @Composable ColumnScope.() -> Unit,
) {
	val clock = rememberMinuteClock()
	val enter by rememberSpringIn(key, bouncy = true)
	BoxWithConstraints(
		Modifier
			.fillMaxSize()
			.clipToBounds(),
	) {
		blobs.forEachIndexed { i, blob ->
			val d = maxWidth * blob.size
			Box(
				Modifier
					.offset(x = maxWidth * blob.x - d / 2, y = maxHeight * blob.y - d / 2)
					.size(d)
					.graphicsLayer {
						val t = clock.value
						rotationZ = blob.rotation + t * 360f * blob.turns
						val breathe = 1f + 0.03f * sin((t * 4f + i * 0.25f) * 2f * PI.toFloat())
						val s = (0.6f + 0.4f * enter) * breathe
						scaleX = s
						scaleY = s
					}
					.background(blob.color, blob.shape),
			)
		}
		Column(
			Modifier
				.fillMaxSize()
				.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
			content = content,
		)
	}
}

/** Filled chip naming the slide, with a small cookie mark. */
@Composable
internal fun Eyebrow(text: String, p: Palette, key: Int) {
	Reveal(key) {
		Row(
			Modifier
				.background(p.a1, CircleShape)
				.padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Box(
				Modifier
					.size(14.dp)
					.background(p.onA1, ExpressiveShapes.Cookie9),
			)
			Spacer(Modifier.width(8.dp))
			Text(text, style = MaterialTheme.typography.labelLarge, color = p.onA1)
		}
	}
}

/** A slanted label stuck on at an angle: the playful annotations. */
@Composable
internal fun Sticker(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier, rotation: Float = -3f) {
	Text(
		text,
		style = MaterialTheme.typography.labelLarge,
		color = fg,
		maxLines = 1,
		overflow = TextOverflow.Ellipsis,
		modifier = modifier
			.graphicsLayer { rotationZ = rotation }
			.background(bg, ExpressiveShapes.Slanted)
			.padding(horizontal = 16.dp, vertical = 8.dp),
	)
}

/** A plain filled pill. */
@Composable
internal fun Pill(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
	Text(
		text,
		style = MaterialTheme.typography.labelLarge,
		color = fg,
		maxLines = 1,
		overflow = TextOverflow.Ellipsis,
		modifier = modifier
			.background(bg, CircleShape)
			.padding(horizontal = 14.dp, vertical = 8.dp),
	)
}

/** A stat sub-card: clean label over value, without random corner shapes. */
@Composable
internal fun Tile(
	label: String,
	value: String,
	bg: Color,
	fg: Color,
	modifier: Modifier = Modifier,
	@Suppress("UNUSED_PARAMETER") glyph: Shape? = null,
	valueStyle: TextStyle = MaterialTheme.typography.headlineMedium,
) {
	Column(
		modifier
			.background(bg, RoundedCornerShape(24.dp))
			.padding(horizontal = 16.dp, vertical = 14.dp),
	) {
		Text(
			label,
			style = MaterialTheme.typography.labelLarge,
			color = fg.copy(alpha = 0.92f),
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
		Text(
			value,
			style = valueStyle.copy(fontFeatureSettings = "tnum"),
			color = fg,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
	}
}

/** The poster numeral, a size step down for long numbers so they never wrap. */
@Composable
internal fun heroStyle(target: String): TextStyle {
	val hero = MaterialTheme.typography.heroNumber
	return when {
		target.length <= 3 -> hero.copy(fontSize = 128.sp, lineHeight = 120.sp)
		target.length <= 5 -> hero.copy(fontSize = 96.sp, lineHeight = 94.sp, letterSpacing = (-3).sp)
		else -> hero.copy(fontSize = 72.sp, lineHeight = 74.sp, letterSpacing = (-2).sp)
	}
}

/**
 * A series cover with book-like rounded corners. The title's initials on [bg] hold the place while
 * the cover loads, and stay if there is no cover or it cannot load (offline); the cover fades in
 * over them.
 */
@Composable
internal fun TitleCover(title: WrapTitle, bg: Color, fg: Color, modifier: Modifier = Modifier, large: Boolean = false) {
	val cover by rememberCover(title.coverUrl, title.mangaSource)
	val shown by animateFloatAsState(
		targetValue = if (cover != null) 1f else 0f,
		animationSpec = tween(durationMillis = 450),
		label = "cover",
	)
	Box(
		modifier
			.clip(RoundedCornerShape(if (large) 28.dp else 12.dp))
			.background(bg),
		contentAlignment = Alignment.Center,
	) {
		if (shown < 1f) {
			Text(
				WrapShareCard.initials(title.title),
				style = if (large) MaterialTheme.typography.displayMedium else MaterialTheme.typography.titleMedium,
				color = fg,
			)
		}
		cover?.let {
			Image(
				bitmap = it,
				contentDescription = title.title,
				contentScale = ContentScale.Crop,
				filterQuality = FilterQuality.High,
				modifier = Modifier
					.matchParentSize()
					.graphicsLayer { alpha = shown },
			)
		}
	}
}

/** Centered text that can sit inside a shape. */
@Composable
internal fun CenterText(text: String, style: TextStyle, color: Color, maxLines: Int = 2) {
	Text(
		text,
		style = style,
		color = color,
		textAlign = TextAlign.Center,
		maxLines = maxLines,
		overflow = TextOverflow.Ellipsis,
	)
}

/** Rows of square-ish cells for [count] items: picks the column count that makes cells biggest. */
internal fun gridFor(count: Int, width: Dp, height: Dp, gap: Dp, maxCell: Dp): Pair<Int, Dp> {
	var best = 1 to 0.dp
	for (cols in 4..20) {
		val rows = ceil(count / cols.toFloat()).toInt()
		val cell = min(
			((width - gap * (cols - 1)) / cols).value,
			((height - gap * (rows - 1)) / rows).value,
		).dp
		if (cell > best.second) best = cols to cell
	}
	return best.first to min(best.second.value, maxCell.value).dp
}

/**
 * Packs circles of the given radii into a box, biggest first, each at the first free spot on a
 * spiral out from the centre. Shrinks everything until all fit; returns centres and the scale used.
 */
internal fun packBubbles(radii: List<Float>, width: Float, height: Float, gap: Float): Pair<List<Offset>, Float> {
	var scale = 1f
	repeat(40) {
		val placed = ArrayList<Offset>(radii.size)
		var ok = true
		for (i in radii.indices) {
			val r = radii[i] * scale
			var found: Offset? = null
			var step = 0
			while (step < 4000 && found == null) {
				val a = step * 0.35f
				val dist = step * 0.9f
				val c = Offset(width / 2 + dist * cos(a) * (width / height).coerceAtLeast(1f), height / 2 + dist * sin(a))
				val inside = c.x - r >= 0 && c.x + r <= width && c.y - r >= 0 && c.y + r <= height
				if (inside && placed.indices.none { j ->
						hypot(c.x - placed[j].x, c.y - placed[j].y) < r + radii[j] * scale + gap
					}
				) {
					found = c
				}
				step++
			}
			if (found == null) {
				ok = false
				break
			}
			placed += found
		}
		if (ok) return placed to scale
		scale *= 0.93f
	}
	return radii.map { Offset(width / 2, height / 2) } to scale
}

/** Radius for a share of the whole so circle areas follow the shares and fill about [fill] of the box. */
internal fun bubbleRadii(shares: List<Float>, width: Float, height: Float, fill: Float, minRadius: Float): List<Float> {
	val total = shares.sum().coerceAtLeast(0.0001f)
	val k = sqrt(fill * width * height / (PI.toFloat() * total))
	return shares.map { (k * sqrt(it)).coerceAtLeast(minRadius) }
}
