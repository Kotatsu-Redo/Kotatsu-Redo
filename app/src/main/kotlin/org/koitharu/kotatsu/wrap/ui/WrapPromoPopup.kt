package org.koitharu.kotatsu.wrap.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.Reveal
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import org.koitharu.kotatsu.wrap.ui.common.rememberSpringIn
import kotlin.coroutines.cancellation.CancellationException

/** At most this many covers are dealt into the header. */
private const val MAX_PROMO_COVERS = 3

/**
 * How long the header waits for covers before settling on what it has. Library covers are almost
 * always in the image loader's cache, so this only matters offline or on a slow source.
 */
private const val COVER_BUDGET_MS = 1500L

private val CoverWidth = 84.dp
private val CoverHeight = 122.dp
private val CoverShape = RoundedCornerShape(14.dp)
private val CoverInnerShape = RoundedCornerShape(11.dp)

/** The header's art area keeps this height whatever fills it, so nothing below jumps. */
private val HeroArtHeight = 156.dp

/** Where one dealt cover lands: offset of its centre from the art area's centre (dp), and its tilt. */
private data class FanSlot(val x: Float, val y: Float, val rotation: Float)

/**
 * The one-time launch popup for the Reading Wrap: a centred card whose violet header deals the
 * reader's own most-read covers (or, with none, blooms the Wrap emblem), over a surface with the
 * title, the pitch, three previews of what's inside and the way in.
 *
 * Tapping the dimmed space around the card dismisses it, as does the close button and "Not now".
 * [coverSources] lines up with [coverUrls] so covers that need a source's headers still load.
 */
@Composable
fun WrapPromoPopup(
	year: Int,
	coverUrls: List<String>,
	onOpenWrap: () -> Unit,
	onDismiss: () -> Unit,
	modifier: Modifier = Modifier,
	coverSources: List<MangaSource?> = emptyList(),
) {
	val cs = MaterialTheme.colorScheme
	// By the real surface rather than the system flag, so AMOLED and forced themes are right too.
	val dark = cs.surface.luminance() < 0.5f
	val covers by rememberPromoCovers(coverUrls, coverSources)
	Box(
		modifier
			.fillMaxWidth()
			.verticalScroll(rememberScrollState())
			// The window spans the screen's width, so the margin beside the card counts as "outside".
			.pointerInput(onDismiss) { detectTapGestures(onTap = { onDismiss() }) }
			.padding(horizontal = 20.dp, vertical = 24.dp),
		contentAlignment = Alignment.Center,
	) {
		Reveal(Unit, offsetY = 48.dp, fromScale = 0.88f) {
			Surface(
				shape = RoundedCornerShape(32.dp),
				color = cs.surfaceContainerHigh,
				contentColor = cs.onSurface,
				shadowElevation = 8.dp,
				// On AMOLED the card's container can be as black as the dimmed screen behind it.
				border = if (dark) BorderStroke(1.dp, cs.outlineVariant) else null,
				modifier = Modifier
					.widthIn(max = 380.dp)
					.fillMaxWidth()
					// Swallow taps on the card itself so only the space around it dismisses.
					.pointerInput(Unit) { detectTapGestures { } },
			) {
				Column {
					PromoHero(year = year, covers = covers, dark = dark, onClose = onDismiss)
					PromoBody(year = year, dark = dark, onOpenWrap = onOpenWrap, onDismiss = onDismiss)
				}
			}
		}
	}
}

// region Header

@Composable
private fun PromoHero(year: Int, covers: List<ImageBitmap>?, dark: Boolean, onClose: () -> Unit) {
	val hue = WrapHue.VIOLET
	val band = Color(hue.surface(dark))
	val ink = Color(hue.onSurface(dark))
	Column(
		Modifier
			.fillMaxWidth()
			.background(band)
			.padding(bottom = 20.dp),
	) {
		Row(
			Modifier
				.fillMaxWidth()
				.padding(start = 20.dp, end = 8.dp, top = 8.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Reveal(Unit, delayMillis = 140, offsetY = 8.dp, fromScale = 0.7f) {
				YearPill(year)
			}
			Spacer(Modifier.weight(1f))
			IconButton(onClick = onClose) {
				Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = ink)
			}
		}
		Box(
			Modifier
				.fillMaxWidth()
				.height(HeroArtHeight),
			contentAlignment = Alignment.Center,
		) {
			when {
				covers == null -> Unit // Still loading: the band stays clean rather than flashing a stand-in.
				covers.isEmpty() -> YearEmblem()
				else -> CoverFan(covers, edge = band)
			}
		}
	}
}

/** The year as a bold marigold pill, the Wrap's mark beside it. */
@Composable
private fun YearPill(year: Int) {
	val sun = WrapHue.MARIGOLD
	Surface(shape = CircleShape, color = Color(sun.pastel), contentColor = Color(sun.onPastel)) {
		Row(
			Modifier.padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Icon(painterResource(R.drawable.ic_wrap), contentDescription = null, modifier = Modifier.size(18.dp))
			Spacer(Modifier.width(6.dp))
			Text(
				year.toString(),
				style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
				maxLines = 1,
			)
		}
	}
}

/** Without covers: the Wrap's emblem on a marigold cookie that blooms in, as the announcement's badge does. */
@Composable
private fun YearEmblem() {
	val sun = WrapHue.MARIGOLD
	val bloom by rememberSpringIn(Unit, delayMillis = 120, bouncy = true)
	Box(
		Modifier
			.size(120.dp)
			.graphicsLayer {
				rotationZ = (1f - bloom) * -120f
				val s = 0.5f + 0.5f * bloom
				scaleX = s
				scaleY = s
				alpha = bloom.coerceIn(0f, 1f)
			}
			.background(Color(sun.pastel), ExpressiveShapes.cookie(depth = 0.16f * bloom.coerceIn(0f, 1.3f))),
		contentAlignment = Alignment.Center,
	) {
		Icon(
			painterResource(R.drawable.ic_wrap),
			contentDescription = null,
			tint = Color(sun.onPastel),
			modifier = Modifier
				.size(52.dp)
				.graphicsLayer { rotationZ = (1f - bloom) * 120f },
		)
	}
}

/**
 * The reader's covers dealt from the centre into a fan, most read on top. They start stacked and
 * spread on a bouncy spring, one after another. A thin rim in the band's colour keeps the
 * overlapping edges crisp.
 */
@Composable
private fun CoverFan(covers: List<ImageBitmap>, edge: Color) {
	val slots = fanSlots(covers.size)
	Box(contentAlignment = Alignment.Center) {
		covers.forEachIndexed { i, cover ->
			val slot = slots[i]
			val dealt by rememberSpringIn(cover, delayMillis = 60 + i * 90, bouncy = true)
			Image(
				bitmap = cover,
				contentDescription = null,
				contentScale = ContentScale.Crop,
				modifier = Modifier
					.zIndex((covers.size - i).toFloat())
					.graphicsLayer {
						translationX = slot.x.dp.toPx() * dealt
						translationY = (slot.y + (1f - dealt) * 36f).dp.toPx()
						rotationZ = slot.rotation * dealt
						val s = 0.7f + 0.3f * dealt
						scaleX = s
						scaleY = s
						alpha = dealt.coerceIn(0f, 1f)
					}
					.size(CoverWidth, CoverHeight)
					.shadow(10.dp, CoverShape)
					.background(edge, CoverShape)
					.padding(3.dp)
					.clip(CoverInnerShape),
			)
		}
	}
}

private fun fanSlots(count: Int): List<FanSlot> = when (count) {
	1 -> listOf(FanSlot(0f, 0f, -4f))
	2 -> listOf(FanSlot(-30f, 4f, -8f), FanSlot(30f, 8f, 8f))
	else -> listOf(FanSlot(0f, 0f, 0f), FanSlot(-64f, 12f, -11f), FanSlot(64f, 12f, 11f))
}

/**
 * Loads up to [MAX_PROMO_COVERS] covers together through the Wrap's loader and hands them over as
 * one list, so the fan is dealt once instead of re-laying out as each cover arrives. Null while
 * loading; covers that fail or miss [COVER_BUDGET_MS] are left out, and none at all gives the emblem.
 */
@Composable
private fun rememberPromoCovers(urls: List<String>, sources: List<MangaSource?>): State<List<ImageBitmap>?> {
	val loader = LocalWrapCovers.current
	return produceState<List<ImageBitmap>?>(null, urls, sources, loader) {
		value = null
		val wanted = urls.take(MAX_PROMO_COVERS)
		if (loader == null || wanted.isEmpty()) {
			value = emptyList()
			return@produceState
		}
		val loaded = arrayOfNulls<ImageBitmap>(wanted.size)
		withTimeoutOrNull(COVER_BUDGET_MS) {
			coroutineScope {
				wanted.forEachIndexed { i, url ->
					launch {
						loaded[i] = try {
							loader.load(url, sources.getOrNull(i))?.asImageBitmap()
						} catch (e: CancellationException) {
							throw e
						} catch (_: Exception) {
							null
						}
					}
				}
			}
		}
		value = loaded.filterNotNull()
	}
}

// endregion

// region Body

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PromoBody(year: Int, dark: Boolean, onOpenWrap: () -> Unit, onDismiss: () -> Unit) {
	val cs = MaterialTheme.colorScheme
	val hue = WrapHue.VIOLET
	// Vivid on the light surface, pastel on the dark one: both pairs pass 4.5:1 by construction.
	val accent = Color(if (dark) hue.pastel else hue.vivid)
	val onAccent = Color(if (dark) hue.onPastel else hue.onVivid)
	Column(
		Modifier
			.fillMaxWidth()
			.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 12.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		Reveal(Unit, modifier = Modifier.fillMaxWidth(), delayMillis = 180, offsetY = 12.dp) {
			Text(
				stringResource(R.string.wrap_banner_title, year),
				style = MaterialTheme.typography.headlineSmall,
				color = cs.onSurface,
				textAlign = TextAlign.Center,
				modifier = Modifier.fillMaxWidth(),
			)
		}
		Spacer(Modifier.height(8.dp))
		Reveal(Unit, modifier = Modifier.fillMaxWidth(), delayMillis = 240, offsetY = 12.dp) {
			Text(
				stringResource(R.string.wrap_popup_text),
				style = MaterialTheme.typography.bodyMedium,
				color = cs.onSurfaceVariant,
				textAlign = TextAlign.Center,
				modifier = Modifier.fillMaxWidth(),
			)
		}
		Spacer(Modifier.height(18.dp))
		FlowRow(
			horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
			verticalArrangement = Arrangement.spacedBy(8.dp),
			modifier = Modifier.fillMaxWidth(),
		) {
			FeaturePill(0, stringResource(R.string.wrap_promo_hours), Icons.Rounded.DateRange, WrapHue.MARIGOLD, dark)
			FeaturePill(1, stringResource(R.string.wrap_promo_top_series), Icons.Rounded.Star, WrapHue.TEAL, dark)
			FeaturePill(2, stringResource(R.string.wrap_promo_reader_type), Icons.Rounded.Face, WrapHue.BERRY, dark)
		}
		Spacer(Modifier.height(24.dp))
		Reveal(Unit, modifier = Modifier.fillMaxWidth(), delayMillis = 460, offsetY = 16.dp, fromScale = 0.9f) {
			StartButton(container = accent, content = onAccent, onClick = onOpenWrap)
		}
		Spacer(Modifier.height(4.dp))
		TextButton(onClick = onDismiss) {
			Text(
				stringResource(R.string.wrap_not_now),
				style = MaterialTheme.typography.labelLarge,
				color = accent,
			)
		}
	}
}

/**
 * One preview of what's inside, on a family's accent tone: vivid in light mode, pastel in dark,
 * each with the ink its family guarantees at 4.5:1.
 */
@Composable
private fun FeaturePill(index: Int, label: String, icon: ImageVector, hue: WrapHue, dark: Boolean) {
	val container = Color(if (dark) hue.pastel else hue.vivid)
	val content = Color(if (dark) hue.onPastel else hue.onVivid)
	Reveal(Unit, delayMillis = 320 + index * 80, offsetY = 10.dp, fromScale = 0.7f) {
		Surface(shape = CircleShape, color = container, contentColor = content) {
			Row(
				Modifier.padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
				Spacer(Modifier.width(6.dp))
				Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
			}
		}
	}
}

/** The tall pill into the story; it gives a little under the finger, as the Wrap banner does. */
@Composable
private fun StartButton(container: Color, content: Color, onClick: () -> Unit) {
	val interaction = remember { MutableInteractionSource() }
	val pressed by interaction.collectIsPressedAsState()
	val scale by animateFloatAsState(if (pressed) 0.96f else 1f, WrapMotion.fastSpatial(), label = "press")
	Button(
		onClick = onClick,
		shape = CircleShape,
		colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
		contentPadding = PaddingValues(horizontal = 24.dp),
		interactionSource = interaction,
		modifier = Modifier
			.fillMaxWidth()
			.height(54.dp)
			.graphicsLayer {
				scaleX = scale
				scaleY = scale
			},
	) {
		Icon(painterResource(R.drawable.ic_wrap), contentDescription = null, modifier = Modifier.size(20.dp))
		Spacer(Modifier.width(8.dp))
		Text(
			stringResource(R.string.wrap_start),
			style = MaterialTheme.typography.titleMedium,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
	}
}

// endregion
