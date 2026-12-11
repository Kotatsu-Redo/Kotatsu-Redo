package org.koitharu.kotatsu.wrap.ui.story

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.domain.WrapStats
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import org.koitharu.kotatsu.wrap.ui.share.ShareCardColors
import org.koitharu.kotatsu.wrap.ui.share.WrapShareImage
import kotlin.math.abs

/** The slides in order, each with the colour family its whole screen is painted in. Neighbours always differ in hue. */
internal enum class Slide(val hue: WrapHue) {
	INTRO(WrapHue.COBALT),
	HOURS(WrapHue.CORAL),
	SEASONS(WrapHue.EMERALD),
	VOLUME(WrapHue.MARIGOLD),
	TOP_TITLE(WrapHue.VIOLET),
	TOP_FIVE(WrapHue.TEAL),
	FORMAT(WrapHue.BERRY),
	GENRES(WrapHue.TANGERINE),
	SOURCES(WrapHue.TEAL),
	CLOCK(WrapHue.VIOLET),
	BINGE(WrapHue.CORAL),
	STREAK(WrapHue.EMERALD),
	PERSONA(WrapHue.COBALT),
	SUMMARY(WrapHue.MARIGOLD),
}

private const val SLIDE_MILLIS = 7000f

/**
 * The Reading Wrap as story slides, each a full screen in one of the theme's colour roles.
 * Auto-advances; tap the right or left of the screen to step, hold to pause, swipe sideways to
 * step, swipe down to close. [onBarsLight] tells the window whether the slide is light enough
 * for dark system-bar icons.
 */
@Composable
fun WrapStory(
	stats: WrapStats,
	onClose: () -> Unit,
	onBarsLight: (Boolean) -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val slides = Slide.entries
	var index by rememberSaveable { mutableIntStateOf(0) }
	var paused by remember { mutableStateOf(false) }
	var sharing by remember { mutableStateOf(false) }
	var showPaused by remember { mutableStateOf(false) }
	var progress by remember { mutableFloatStateOf(0f) }
	// Behind the share sheet or with the screen off the story waits rather than playing on unseen.
	// Read as State inside the frame loop below: a plain value would be captured once at launch.
	val lifecycle = LocalLifecycleOwner.current.lifecycle.currentStateAsState()
	val holdMillis = LocalViewConfiguration.current.longPressTimeoutMillis
	val dark = cs.surface.luminance() < 0.5f
	val covers = LocalWrapCovers.current
	val shareImage = remember(stats, dark, covers) {
		val topTitle = stats.topTitles.firstOrNull()
		val topCover = topTitle?.coverUrl
		WrapShareImage(
			context = context,
			stats = stats,
			colors = ShareCardColors.vivid(dark),
			cover = if (covers != null && topCover != null) suspend { covers.load(topCover, topTitle.mangaSource) } else null,
		)
	}

	fun go(delta: Int) {
		index = (index + delta).coerceIn(0, slides.lastIndex)
	}

	fun share() {
		if (sharing) return
		sharing = true
		scope.launch {
			try {
				shareImage.share()
			} finally {
				sharing = false
			}
		}
	}

	// Frame-driven, so holding a finger down just stops the clock instead of cancelling anything.
	LaunchedEffect(index) {
		progress = 0f
		if (index == slides.lastIndex) {
			progress = 1f
			return@LaunchedEffect
		}
		var last = withFrameNanos { it }
		while (progress < 1f) {
			val now = withFrameNanos { it }
			if (!paused && !sharing && lifecycle.value.isAtLeast(Lifecycle.State.RESUMED)) {
				// Capped so a long gap between frames (app resumed) cannot skip the slide in one step.
				val step = ((now - last) / 1_000_000f).coerceAtMost(100f)
				progress = (progress + step / SLIDE_MILLIS).coerceAtMost(1f)
			}
			last = now
		}
		go(1)
	}
	// Every tap presses the content for a moment; "Paused" appears only once the press can no
	// longer end as a tap, which is the system long-press timeout.
	LaunchedEffect(paused) {
		if (paused) {
			delay(holdMillis)
			showPaused = true
		} else {
			showPaused = false
		}
	}
	val pressScale by animateFloatAsState(
		targetValue = if (paused) 0.96f else 1f,
		animationSpec = WrapMotion.fastSpatial(),
		label = "press",
	)
	val palette = slides[index].hue.palette(dark)
	val bg by animateColorAsState(palette.bg, WrapMotion.slowEffects(), label = "bg")
	val on by animateColorAsState(palette.on, WrapMotion.slowEffects(), label = "on")
	LaunchedEffect(palette.bg) { onBarsLight(palette.bg.luminance() > 0.5f) }

	Column(
		modifier
			.fillMaxSize()
			.background(bg)
			.statusBarsPadding()
			.navigationBarsPadding(),
	) {
		StoryProgress(
			count = slides.size,
			current = index,
			progress = progress,
			track = on.copy(alpha = 0.24f),
			fill = on,
			modifier = Modifier
				.fillMaxWidth()
				.padding(horizontal = 16.dp, vertical = 8.dp),
		)
		CompositionLocalProvider(LocalContentColor provides on) {
			Row(
				Modifier
					.fillMaxWidth()
					.padding(horizontal = 4.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				IconButton(onClick = onClose) {
					Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close))
				}
				Column(Modifier.weight(1f)) {
					Text(stringResource(R.string.wrap), style = MaterialTheme.typography.titleMedium)
					Text(
						"${stats.year} · ${index + 1} of ${slides.size}",
						style = MaterialTheme.typography.labelMedium,
						color = on.copy(alpha = 0.9f),
					)
				}
				IconButton(onClick = ::share, enabled = !sharing) {
					Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.share), tint = on)
				}
			}
		}
		Box(
			Modifier
				.weight(1f)
				.fillMaxWidth()
				.graphicsLayer {
					scaleX = pressScale
					scaleY = pressScale
				}
				.pointerInput(Unit) {
					detectTapGestures(
						onPress = {
							paused = true
							tryAwaitRelease()
							paused = false
						},
						// Without a long-press handler a hold of any length ends in onTap.
						onLongPress = {},
						onTap = { offset -> go(if (offset.x < size.width * 0.3f) -1 else 1) },
					)
				}
				.pointerInput(Unit) {
					// One detector for both axes, decided by the dominant direction at the end.
					var total = Offset.Zero
					detectDragGestures(
						onDragStart = { total = Offset.Zero },
						onDragEnd = {
							if (abs(total.x) >= abs(total.y)) {
								val step = 32.dp.toPx()
								if (total.x < -step) go(1) else if (total.x > step) go(-1)
							} else if (total.y > 80.dp.toPx()) {
								onClose()
							}
						},
					) { change, amount ->
						change.consume()
						total += amount
					}
				},
		) {
			AnimatedContent(
				targetState = index,
				transitionSpec = {
					val forward = targetState > initialState
					(
						slideInHorizontally(WrapMotion.spatial()) { w -> if (forward) w / 2 else -w / 2 } +
							scaleIn(WrapMotion.spatial(), initialScale = 0.9f) +
							fadeIn(WrapMotion.effects())
						).togetherWith(
						slideOutHorizontally(WrapMotion.spatial()) { w -> if (forward) -w / 3 else w / 3 } +
							scaleOut(WrapMotion.spatial(), targetScale = 0.9f) +
							fadeOut(WrapMotion.effects()),
					)
				},
				label = "slides",
				modifier = Modifier.fillMaxSize(),
			) { page ->
				val slide = slides[page]
				val p = slide.hue.palette(dark)
				when (slide) {
					Slide.INTRO -> IntroSlide(stats, p, page)
					Slide.HOURS -> HoursSlide(stats, p, page)
					Slide.SEASONS -> SeasonsSlide(stats, p, page)
					Slide.VOLUME -> VolumeSlide(stats, p, page)
					Slide.TOP_TITLE -> TopTitleSlide(stats, p, page)
					Slide.TOP_FIVE -> TopFiveSlide(stats, p, page)
					Slide.FORMAT -> FormatSlide(stats, p, page)
					Slide.GENRES -> GenresSlide(stats, p, page)
					Slide.SOURCES -> SourcesSlide(stats, p, page)
					Slide.CLOCK -> ClockSlide(stats, p, page)
					Slide.BINGE -> BingeSlide(stats, p, page)
					Slide.STREAK -> StreakSlide(stats, p, page)
					Slide.PERSONA -> PersonaSlide(stats, p, page)
					Slide.SUMMARY -> SummarySlide(stats, p, page, shareImage, onReplay = { index = 0 }, onShare = ::share)
				}
			}
			androidx.compose.animation.AnimatedVisibility(
				visible = showPaused,
				enter = scaleIn(WrapMotion.fastSpatial(), initialScale = 0.6f) + fadeIn(WrapMotion.effects()),
				exit = scaleOut(WrapMotion.fastSpatial(), targetScale = 0.6f) + fadeOut(WrapMotion.effects()),
				modifier = Modifier
					.align(Alignment.BottomCenter)
					.padding(bottom = 20.dp),
			) {
				Surface(shape = CircleShape, color = on, contentColor = bg) {
					Row(
						Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						PauseGlyph(Modifier.size(14.dp))
						Spacer(Modifier.width(8.dp))
						Text(stringResource(R.string.wrap_paused), style = MaterialTheme.typography.labelLarge)
					}
				}
			}
		}
	}
}

/** Pill segments in the slide's content colour; the current one fills as the slide plays. */
@Composable
private fun StoryProgress(
	count: Int,
	current: Int,
	progress: Float,
	track: androidx.compose.ui.graphics.Color,
	fill: androidx.compose.ui.graphics.Color,
	modifier: Modifier = Modifier,
) {
	Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
		repeat(count) { i ->
			val amount = when {
				i < current -> 1f
				i == current -> progress
				else -> 0f
			}
			Box(
				Modifier
					.weight(1f)
					.height(4.dp)
					.background(track, CircleShape),
			) {
				Box(
					Modifier
						.fillMaxHeight()
						.fillMaxWidth(amount)
						.background(fill, CircleShape),
				)
			}
		}
	}
}

@Composable
private fun PauseGlyph(modifier: Modifier) {
	val color = LocalContentColor.current
	Canvas(modifier) {
		val w = size.width * 0.3f
		drawRoundRect(color, topLeft = Offset(size.width * 0.1f, 0f), size = Size(w, size.height), cornerRadius = CornerRadius(w / 2))
		drawRoundRect(color, topLeft = Offset(size.width * 0.6f, 0f), size = Size(w, size.height), cornerRadius = CornerRadius(w / 2))
	}
}
