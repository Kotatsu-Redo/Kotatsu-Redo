package org.koitharu.kotatsu.wrap.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

fun Int.grouped(): String = NumberFormat.getIntegerInstance().format(this)

fun DayOfWeek.displayName(): String = getDisplayName(TextStyle.FULL, Locale.getDefault())

fun monthName(month: Int, style: TextStyle = TextStyle.SHORT): String =
	Month.of(month + 1).getDisplayName(style, Locale.getDefault())

fun hourLabel(hour: Int): String = "%02d:00".format(hour)

/**
 * Counts from 0 to [target] each time [key] changes, on a critically damped spring: it lands
 * without overshooting, so the number never reads higher than the truth.
 */
@Composable
fun rememberCountUp(target: Int, key: Any?, delayMillis: Int = 0, stiffness: Float = 40f): State<Int> {
	val anim = remember(key) { Animatable(0f) }
	LaunchedEffect(key, target) {
		anim.snapTo(0f)
		delay(delayMillis.toLong())
		anim.animateTo(target.toFloat(), spring(dampingRatio = 1f, stiffness = stiffness, visibilityThreshold = 0.5f))
	}
	return remember(anim) { derivedStateOf { anim.value.roundToInt() } }
}

/**
 * 0 → 1 on a spatial spring after [delayMillis], once per [key]. Bars and shapes driven by it
 * overshoot slightly and settle, which is the expressive "bounce" without any keyframes.
 */
@Composable
fun rememberSpringIn(key: Any?, delayMillis: Int = 0, bouncy: Boolean = false): State<Float> {
	val anim = remember(key) { Animatable(0f) }
	LaunchedEffect(key) {
		anim.snapTo(0f)
		delay(delayMillis.toLong())
		anim.animateTo(1f, if (bouncy) WrapMotion.bouncy() else WrapMotion.spatial())
	}
	return anim.asState()
}

/** Fades in (effects spring) while rising and scaling into place (spatial spring), [delayMillis] after [key]. */
@Composable
fun Reveal(
	key: Any?,
	modifier: Modifier = Modifier,
	delayMillis: Int = 0,
	offsetY: Dp = 24.dp,
	fromScale: Float = 0.96f,
	content: @Composable () -> Unit,
) {
	val move = remember(key) { Animatable(0f) }
	val fade = remember(key) { Animatable(0f) }
	LaunchedEffect(key) {
		move.snapTo(0f)
		fade.snapTo(0f)
		delay(delayMillis.toLong())
		coroutineScope {
			launch { fade.animateTo(1f, WrapMotion.slowEffects()) }
			move.animateTo(1f, WrapMotion.spatial())
		}
	}
	val offsetPx = with(LocalDensity.current) { offsetY.toPx() }
	Box(
		modifier.graphicsLayer {
			alpha = fade.value
			translationY = (1f - move.value) * offsetPx
			val s = fromScale + (1f - fromScale) * move.value
			scaleX = s
			scaleY = s
		},
	) {
		content()
	}
}

/** Hours and minutes, "4h 12m". */
fun durationLabel(minutes: Int): String = when {
	minutes < 60 -> "${minutes}m"
	minutes % 60 == 0 -> "${minutes / 60}h"
	else -> "${minutes / 60}h ${minutes % 60}m"
}
