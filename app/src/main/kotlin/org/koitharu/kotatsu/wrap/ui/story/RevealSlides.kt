package org.koitharu.kotatsu.wrap.ui.story

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.domain.WrapStats
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.Reveal
import org.koitharu.kotatsu.wrap.ui.common.rememberSpringIn
import org.koitharu.kotatsu.wrap.ui.share.WrapShareCard
import org.koitharu.kotatsu.wrap.ui.share.WrapShareImage
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonaSlide(stats: WrapStats, p: Palette, key: Int) {
	val bloom by rememberSpringIn(key, delayMillis = 250, bouncy = true)
	val clock = rememberMinuteClock()
	SlideFrame(
		key,
		listOf(
			Blob(ExpressiveShapes.Cookie12, p.ghost, 1.2f, 0.0f, 0.0f, turns = 1),
			Blob(ExpressiveShapes.Cookie9, p.ghost, 0.9f, 1.1f, 1.0f, turns = -1),
		),
	) {
		Eyebrow("Your reader type", p, key)
		BoxWithConstraints(
			Modifier
				.weight(1f)
				.fillMaxWidth(),
			contentAlignment = Alignment.Center,
		) {
			val d = minOf(maxWidth, maxHeight) * 0.95f
			// Layered medal: a clover turning one way, a sun the other, the crescent on top.
			Box(
				Modifier
					.size(d)
					.graphicsLayer {
						rotationZ = -clock.value * 360f
						val s = 0.3f + 0.7f * bloom
						scaleX = s
						scaleY = s
					}
					.background(p.a3, ExpressiveShapes.Clover8),
			)
			Box(
				Modifier
					.size(d * 0.74f)
					.graphicsLayer {
						rotationZ = clock.value * 720f
						val s = 0.3f + 0.7f * bloom
						scaleX = s
						scaleY = s
					}
					.background(p.a1, ExpressiveShapes.sunny(depth = 0.12f * bloom.coerceIn(0f, 1.3f))),
			)
			Canvas(Modifier.size(d * 0.3f).graphicsLayer { scaleX = bloom; scaleY = bloom }) {
				drawCircle(p.onA1, size.minDimension / 2f)
				drawCircle(p.a1, size.minDimension * 0.42f, center + Offset(size.width * 0.22f, -size.height * 0.16f))
			}
			// Two small shapes orbiting the medal.
			val orbit = with(LocalDensity.current) { (d * 0.5f).toPx() }
			listOf(0f to p.a2, 0.5f to p.onA3).forEachIndexed { i, (phase, color) ->
				Box(
					Modifier
						.offset {
							val a = (clock.value * 2f + phase) * 2f * PI.toFloat()
							IntOffset((orbit * cos(a)).roundToInt(), (orbit * sin(a)).roundToInt())
						}
						.size(d * (if (i == 0) 0.14f else 0.09f))
						.graphicsLayer { scaleX = bloom; scaleY = bloom }
						.background(color, if (i == 0) ExpressiveShapes.Flower else ExpressiveShapes.Cookie4),
				)
			}
		}
		Reveal(key, delayMillis = 600, modifier = Modifier.fillMaxWidth()) {
			Text(stats.persona.name, style = MaterialTheme.typography.displaySmall, color = p.on, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
		}
		Spacer(Modifier.height(8.dp))
		Reveal(key, delayMillis = 750, modifier = Modifier.fillMaxWidth()) {
			Text(stats.persona.tagline, style = MaterialTheme.typography.bodyLarge, color = p.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
		}
		Spacer(Modifier.height(16.dp))
		val fills = listOf(p.a1 to p.onA1, p.a2 to p.onA2, p.a3 to p.onA3)
		FlowRow(
			Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
			verticalArrangement = Arrangement.spacedBy(10.dp),
		) {
			stats.persona.traits.forEachIndexed { i, trait ->
				Reveal(key, delayMillis = 900 + i * 100, fromScale = 0.6f, offsetY = 8.dp) {
					val (bg, fg) = fills[i % 3]
					Sticker(trait, bg, fg, rotation = if (i % 2 == 0) -3f else 3f)
				}
			}
		}
		Spacer(Modifier.height(8.dp))
	}
}

@Composable
internal fun SummarySlide(
	stats: WrapStats,
	p: Palette,
	key: Int,
	image: WrapShareImage,
	onReplay: () -> Unit,
	onShare: () -> Unit,
) {
	val bitmap by produceState<Bitmap?>(null, image) { value = image.bitmap() }
	val clock = rememberMinuteClock()
	SlideFrame(key, listOf(Blob(ExpressiveShapes.Clover8, p.ghost, 1.1f, 0.0f, 1.0f, turns = 1))) {
		Eyebrow("Your ${stats.year}", p, key)
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 60) {
			Text("That was your year. Here's your card.", style = MaterialTheme.typography.headlineSmall, color = p.on)
		}
		Spacer(Modifier.height(14.dp))
		BoxWithConstraints(
			Modifier
				.weight(1f)
				.fillMaxWidth(),
			contentAlignment = Alignment.Center,
		) {
			val ratio = WrapShareCard.WIDTH.toFloat() / WrapShareCard.HEIGHT
			val w = minOf(maxWidth, maxHeight * ratio) * 0.92f
			// Shapes peeking out from behind the card.
			Box(
				Modifier
					.size(w * 0.5f)
					.offset(x = w * 0.48f, y = -w * 0.55f)
					.graphicsLayer { rotationZ = clock.value * 360f }
					.background(p.a3, ExpressiveShapes.Sunny),
			)
			Box(
				Modifier
					.size(w * 0.42f)
					.offset(x = -w * 0.5f, y = w * 0.62f)
					.graphicsLayer { rotationZ = -clock.value * 360f }
					.background(p.a1, ExpressiveShapes.Cookie9),
			)
			val loaded = bitmap
			if (loaded == null) {
				Box(
					Modifier
						.size(72.dp)
						.graphicsLayer { rotationZ = clock.value * 3600f }
						.background(p.a2, ExpressiveShapes.Cookie9),
				)
			} else {
				val tilt = remember(key) { Animatable(-9f) }
				val pop = remember(key) { Animatable(0.7f) }
				LaunchedEffect(key) {
					coroutineScope {
						launch { pop.animateTo(1f, WrapMotion.bouncy()) }
						tilt.animateTo(-2.5f, WrapMotion.bouncy())
					}
				}
				Image(
					bitmap = remember(loaded) { loaded.asImageBitmap() },
					contentDescription = stringResource(R.string.wrap),
					contentScale = ContentScale.Fit,
					modifier = Modifier
						.size(width = w, height = w / ratio)
						.graphicsLayer {
							rotationZ = tilt.value
							scaleX = pop.value
							scaleY = pop.value
						}
						.clip(RoundedCornerShape(28.dp)),
				)
			}
		}
		Spacer(Modifier.height(14.dp))
		Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
			Button(
				onClick = onReplay,
				colors = ButtonDefaults.buttonColors(containerColor = p.a3, contentColor = p.onA3),
				modifier = Modifier
					.weight(1f)
					.height(56.dp),
			) {
				Icon(Icons.Rounded.Refresh, contentDescription = null)
				Spacer(Modifier.width(8.dp))
				Text(stringResource(R.string.wrap_replay))
			}
			Button(
				onClick = onShare,
				colors = ButtonDefaults.buttonColors(containerColor = p.a2, contentColor = p.onA2),
				modifier = Modifier
					.weight(1f)
					.height(56.dp),
			) {
				Icon(Icons.Rounded.Share, contentDescription = null)
				Spacer(Modifier.width(8.dp))
				Text(stringResource(R.string.share))
			}
		}
	}
}
