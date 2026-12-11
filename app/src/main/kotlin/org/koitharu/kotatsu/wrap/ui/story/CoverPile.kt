package org.koitharu.kotatsu.wrap.ui.story

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.koitharu.kotatsu.wrap.domain.WrapTitle
import org.koitharu.kotatsu.wrap.ui.common.rememberSpringIn
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** At most this many covers in one pile. */
internal const val MAX_PILE = 4

/** Cover height over width: the usual 2:3 book, slightly taller. */
internal const val COVER_ASPECT = 1.45f

/** Where one cover of a pile sits: its centre's offset from the pile's centre (dp), and its tilt. */
@Immutable
internal data class PileSlot(val x: Float, val y: Float, val rotation: Float)

/**
 * [firstOnTop]: the first cover is drawn over the others (a fan, so the most read is whole). When
 * false each cover is drawn over the one before it (a cascade, so every cover shows its top, where
 * the title and the faces are).
 */
@Immutable
internal data class PileLayout(
	val coverWidth: Float,
	val coverHeight: Float,
	val slots: List<PileSlot>,
	val firstOnTop: Boolean = true,
)

/**
 * Lays out [count] covers in a [width] × [height] dp box, picking whichever of a two-column grid,
 * a fanned row or a cascade down the middle leaves the covers biggest. A cover under [minCover] dp
 * wide is too small to recognise, so the last covers are dropped until the rest reach it (one
 * cover always stays). Every cover stays inside the box, tilt included.
 */
internal fun pileLayout(
	count: Int,
	width: Float,
	height: Float,
	minCover: Float = 44f,
	maxCover: Float = 132f,
): PileLayout {
	if (count <= 0 || width <= 0f || height <= 0f) {
		return PileLayout(0f, 0f, emptyList())
	}
	for (n in count downTo 1) {
		val best = listOf(
			gridPile(n, width, height, maxCover),
			fanPile(n, width, height, maxCover),
			cascadePile(n, width, height, maxCover),
		).maxBy { it.coverWidth }
		val fitted = fitTilted(best, width, height)
		if (fitted.coverWidth >= minCover || n == 1) {
			return fitted
		}
	}
	error("unreachable")
}

/**
 * Half the width and half the height of the box a [w] × [h] cover covers once tilted by
 * [degrees].
 */
internal fun tiltedHalfExtent(w: Float, h: Float, degrees: Float): Pair<Float, Float> {
	val a = degrees / 180f * PI.toFloat()
	val c = abs(cos(a))
	val s = abs(sin(a))
	return (w * c + h * s) / 2f to (w * s + h * c) / 2f
}

/** Shrinks [layout] about the pile's centre until no tilted cover's corner leaves the box. */
private fun fitTilted(layout: PileLayout, width: Float, height: Float): PileLayout {
	var factor = 1f
	for (slot in layout.slots) {
		val (hx, hy) = tiltedHalfExtent(layout.coverWidth, layout.coverHeight, slot.rotation)
		factor = min(factor, width / 2f / (abs(slot.x) + hx))
		factor = min(factor, height / 2f / (abs(slot.y) + hy))
	}
	if (factor >= 1f) {
		return layout
	}
	return layout.copy(
		coverWidth = layout.coverWidth * factor,
		coverHeight = layout.coverHeight * factor,
		slots = layout.slots.map { it.copy(x = it.x * factor, y = it.y * factor) },
	)
}

private const val GAP = 8f

/** Two columns, the right one dropped a little, like a feed being scrolled. */
private fun gridPile(n: Int, width: Float, height: Float, maxCover: Float): PileLayout {
	val cols = if (n == 1) 1 else 2
	val rows = ceil(n / cols.toFloat()).toInt()
	val stagger = if (cols == 2) 0.1f else 0f
	val byWidth = (width * 0.94f - (cols - 1) * GAP) / cols
	val byHeight = (height * 0.94f - (rows - 1) * GAP) / (rows + stagger * 2f) / COVER_ASPECT
	val w = min(min(byWidth, byHeight), maxCover)
	val h = w * COVER_ASPECT
	val slots = List(n) { i ->
		val col = i % cols
		val row = i / cols
		val drop = if (cols == 2) (if (col == 0) -stagger else stagger) * h else 0f
		PileSlot(
			x = (col - (cols - 1) / 2f) * (w + GAP),
			y = (row - (rows - 1) / 2f) * (h + GAP) + drop,
			rotation = if (cols == 1) -3f else if (col == 0) -3f else 3f,
		)
	}
	return PileLayout(w, h, slots)
}

/** One row, each cover over the next and tilted outwards like a hand of cards. */
private fun fanPile(n: Int, width: Float, height: Float, maxCover: Float): PileLayout {
	val step = 0.58f
	val byWidth = width * 0.9f / (1f + (n - 1) * step)
	val byHeight = height * 0.86f / COVER_ASPECT
	val w = min(min(byWidth, byHeight), maxCover)
	val h = w * COVER_ASPECT
	val mid = (n - 1) / 2f
	val slots = List(n) { i ->
		val t = if (n == 1) 0f else (i - mid) / mid
		PileSlot(x = (i - mid) * w * step, y = abs(t) * h * 0.05f, rotation = t * 7f)
	}
	return PileLayout(w, h, slots)
}

/**
 * One column, each cover laid over the bottom of the one before, swaying a little left and right.
 * Covers overlap by at least 56% and spread further apart when the column is taller than needed.
 */
private fun cascadePile(n: Int, width: Float, height: Float, maxCover: Float): PileLayout {
	val minStep = 0.44f
	// Narrower than the column, so a tilted cover's corners stay off the column's curved edges.
	val byWidth = width * 0.8f
	val byHeight = height * 0.92f / (1f + (n - 1) * minStep) / COVER_ASPECT
	val w = min(min(byWidth, byHeight), maxCover)
	val h = w * COVER_ASPECT
	val step = if (n == 1) 0f else ((height * 0.92f / h - 1f) / (n - 1)).coerceIn(minStep, 0.7f)
	val sway = min((width - w) / 2f, w * 0.08f)
	val mid = (n - 1) / 2f
	val slots = List(n) { i ->
		val side = if (n == 1) 0f else if (i % 2 == 0) -1f else 1f
		PileSlot(x = side * sway, y = (i - mid) * h * step, rotation = if (n == 1) -3f else side * 3f)
	}
	return PileLayout(w, h, slots, firstOnTop = false)
}

/**
 * The covers of [titles] (most read first: whole on top of a fan, first down a cascade) piled to
 * fill the space given.
 * [bg] and [fg] colour the initials shown while a cover loads or when it cannot. With no titles,
 * two blank book shapes keep the space from looking empty.
 */
@Composable
internal fun CoverPile(titles: List<WrapTitle>, bg: Color, fg: Color, key: Int, modifier: Modifier = Modifier) {
	BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
		val count = if (titles.isEmpty()) 2 else titles.size.coerceAtMost(MAX_PILE)
		// Blank books stay modest: they hold the space, they are not the point.
		val maxCover = if (titles.isEmpty()) 84f else 132f
		val layout = remember(count, maxWidth, maxHeight) {
			pileLayout(count, maxWidth.value, maxHeight.value, maxCover = maxCover)
		}
		val shape = RoundedCornerShape(12.dp)
		layout.slots.forEachIndexed { i, slot ->
			val pop by rememberSpringIn(key, delayMillis = 450 + i * 90, bouncy = true)
			val placed = Modifier
				.zIndex(if (layout.firstOnTop) (layout.slots.size - i).toFloat() else i.toFloat())
				.offset(slot.x.dp, slot.y.dp)
				.size(layout.coverWidth.dp, layout.coverHeight.dp)
				.graphicsLayer {
					rotationZ = slot.rotation * pop
					// The spring may overshoot; the cover itself never grows past its slot.
					scaleX = (0.6f + 0.4f * pop).coerceAtMost(1f)
					scaleY = (0.6f + 0.4f * pop).coerceAtMost(1f)
					alpha = pop.coerceIn(0f, 1f)
				}
			val title = titles.getOrNull(i)
			if (title != null) {
				TitleCover(title, bg, fg, placed.shadow(6.dp, shape))
			} else {
				Box(placed.background(bg.copy(alpha = 0.16f), shape))
			}
		}
	}
}
