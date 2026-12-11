package org.koitharu.kotatsu.wrap.ui.story

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.wrap.domain.WrapStats
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.Reveal
import org.koitharu.kotatsu.wrap.ui.common.durationLabel
import org.koitharu.kotatsu.wrap.ui.common.grouped
import org.koitharu.kotatsu.wrap.ui.common.rememberCountUp
import org.koitharu.kotatsu.wrap.ui.common.rememberSpringIn
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun VolumeSlide(stats: WrapStats, p: Palette, key: Int) {
	val chapters by rememberCountUp(stats.chaptersRead, key)
	val pages by rememberCountUp(stats.pagesRead, key, delayMillis = 300)
	SlideFrame(
		key,
		listOf(
			Blob(ExpressiveShapes.Clover8, p.ghost, 1.0f, 1.05f, 0.1f, turns = 1),
			Blob(ExpressiveShapes.Cookie9, p.ghost, 0.8f, -0.2f, 0.75f, turns = -1),
		),
	) {
		Eyebrow("Chapters & pages", p, key)
		Text(chapters.grouped(), style = heroStyle(stats.chaptersRead.grouped()), color = p.on)
		Text("chapters read", style = MaterialTheme.typography.headlineSmall, color = p.muted)
		Spacer(Modifier.height(8.dp))
		Reveal(key, delayMillis = 250, fromScale = 0.85f) {
			Column(
				Modifier
					.fillMaxWidth()
					.background(p.a1, RoundedCornerShape(28.dp))
					.padding(20.dp),
			) {
				Text(pages.grouped(), style = MaterialTheme.typography.displayMedium, color = p.onA1)
				Text("pages turned · about ${stats.pagesPerChapter} a chapter", style = MaterialTheme.typography.bodyLarge, color = p.onA1)
			}
		}
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 400) {
			Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
				// A tenth of a millimetre per printed page.
				Tile("Paper stack", "%.1f m".format(stats.pagesRead * 0.0001f), p.a2, p.onA2, Modifier.weight(1f), ExpressiveShapes.PuffyDiamond)
				Tile("Speed", "${stats.pagesPerMinute} p/min", p.a3, p.onA3, Modifier.weight(1f), ExpressiveShapes.SoftBurst)
			}
		}
		Spacer(Modifier.height(16.dp))
		Text("${stats.titlesFinished} of ${stats.titlesStarted} series finished", style = MaterialTheme.typography.titleMedium, color = p.on)
		Spacer(Modifier.height(10.dp))
		// One cookie per series started; the finished ones light up first.
		BoxWithConstraints(
			Modifier
				.weight(1f)
				.heightIn(min = 60.dp)
				.fillMaxWidth(),
		) {
			val gap = 6.dp
			val (cols, cell) = gridFor(stats.titlesStarted, maxWidth, maxHeight, gap, 44.dp)
			val lit by rememberCountUp(stats.titlesFinished, key, delayMillis = 700, stiffness = 30f)
			Column(verticalArrangement = Arrangement.spacedBy(gap)) {
				(0 until stats.titlesStarted).chunked(cols).forEach { row ->
					Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
						row.forEach { i ->
							val pop by rememberSpringIn(key, delayMillis = 300 + i * 12, bouncy = true)
							Box(
								Modifier
									.size(cell)
									.graphicsLayer { scaleX = pop; scaleY = pop }
									.background(if (i < lit) p.a1 else p.on.copy(alpha = 0.16f), ExpressiveShapes.Cookie9),
							)
						}
					}
				}
			}
		}
	}
}

@Composable
internal fun TopTitleSlide(stats: WrapStats, p: Palette, key: Int) {
	val top = stats.topTitles.first()
	val clock = rememberMinuteClock()
	val tilt = remember(key) { Animatable(-16f) }
	LaunchedEffect(key) {
		tilt.snapTo(-16f)
		tilt.animateTo(-5f, WrapMotion.bouncy())
	}
	val badge by rememberSpringIn(key, delayMillis = 450, bouncy = true)
	val sun by rememberSpringIn(key, delayMillis = 50, bouncy = true)
	SlideFrame(key, listOf(Blob(ExpressiveShapes.Cookie12, p.ghost, 0.8f, -0.1f, 0.95f, turns = -1))) {
		Eyebrow("Your number one", p, key)
		BoxWithConstraints(
			Modifier
				.weight(1f)
				.fillMaxWidth(),
			contentAlignment = Alignment.Center,
		) {
			val d = minOf(maxWidth, maxHeight * 1.05f)
			Box(
				Modifier
					.size(d)
					.graphicsLayer {
						rotationZ = clock.value * 360f
						scaleX = sun
						scaleY = sun
					}
					.background(p.a1, ExpressiveShapes.Sunny),
			)
			Box {
				TitleCover(
					top, p.a3, p.onA3, large = true,
					modifier = Modifier
						.size(width = d * 0.46f, height = d * 0.62f)
						.graphicsLayer { rotationZ = tilt.value },
				)
				Box(
					Modifier
						.offset(x = -d * 0.07f, y = -d * 0.06f)
						.size(d * 0.2f)
						.graphicsLayer {
							scaleX = badge
							scaleY = badge
							rotationZ = (1f - badge) * 90f
						}
						.background(p.a2, ExpressiveShapes.Cookie9),
					contentAlignment = Alignment.Center,
				) {
					Text("#1", style = MaterialTheme.typography.headlineSmall, color = p.onA2)
				}
			}
		}
		Reveal(key, delayMillis = 400) {
			Text(
				top.title,
				style = MaterialTheme.typography.headlineMedium,
				color = p.on,
				textAlign = TextAlign.Center,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
				modifier = Modifier.fillMaxWidth(),
			)
		}
		Spacer(Modifier.height(12.dp))
		Reveal(key, delayMillis = 550) {
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				Tile("Chapters", top.chapters.toString(), p.a1, p.onA1, Modifier.weight(1f))
				Tile("Time", durationLabel(top.minutes).substringBefore(' '), p.a2, p.onA2, Modifier.weight(1f))
				Tile("Of your year", "${top.minutes * 100 / stats.totalMinutes.coerceAtLeast(1)}%", p.a3, p.onA3, Modifier.weight(1f))
			}
		}
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 700) {
			Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
				Pill(top.source, p.faint, p.on)
				Pill(top.genre, p.faint, p.on)
				Pill(if (top.isWebtoon) "Webtoon" else "Manga", p.faint, p.on)
			}
		}
	}
}

/** Segmented list item shape: outer corners round, inner corners tight, as in M3 Expressive lists. */
private fun segmentShape(index: Int, count: Int) = RoundedCornerShape(
	topStart = if (index == 0) 28.dp else 8.dp,
	topEnd = if (index == 0) 28.dp else 8.dp,
	bottomStart = if (index == count - 1) 28.dp else 8.dp,
	bottomEnd = if (index == count - 1) 28.dp else 8.dp,
)

@Composable
internal fun TopFiveSlide(stats: WrapStats, p: Palette, key: Int) {
	val maxMinutes = stats.topTitles.maxOf { it.minutes }.coerceAtLeast(1).toFloat()
	val badges = listOf(p.a1 to p.onA1, p.a2 to p.onA2, p.a3 to p.onA3)
	SlideFrame(key, listOf(Blob(ExpressiveShapes.Flower, p.ghost, 0.9f, 1.1f, 0.0f, turns = 1))) {
		Eyebrow("Your top five", p, key)
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 80) {
			Text("The series you couldn't put down.", style = MaterialTheme.typography.headlineMedium, color = p.on)
		}
		Spacer(Modifier.height(14.dp))
		Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
			stats.topTitles.forEachIndexed { i, title ->
				val lead = i == 0
				val rowBg = if (lead) p.a1 else p.on.copy(alpha = 0.08f)
				val rowFg = if (lead) p.onA1 else p.on
				val grow by rememberSpringIn(key, delayMillis = 400 + i * 90)
				Reveal(key, delayMillis = 200 + i * 90, offsetY = 32.dp, modifier = Modifier.weight(1f).heightIn(min = 60.dp)) {
					Row(
						Modifier
							.fillMaxSize()
							.background(rowBg, segmentShape(i, stats.topTitles.size))
							.padding(horizontal = 12.dp, vertical = 8.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						val (badgeBg, badgeFg) = if (lead) p.onA1 to p.a1 else badges[i % 3]
						Box(
							Modifier
								.size(36.dp)
								.background(badgeBg, ExpressiveShapes.Cookie9),
							contentAlignment = Alignment.Center,
						) {
							Text("${i + 1}", style = MaterialTheme.typography.titleMedium, color = badgeFg)
						}
						Spacer(Modifier.width(10.dp))
						val (coverBg, coverFg) = if (lead) p.a2 to p.onA2 else badges[(i + 1) % 3]
						TitleCover(title, coverBg, coverFg, Modifier.size(width = 40.dp, height = 54.dp))
						Spacer(Modifier.width(12.dp))
						Column(Modifier.weight(1f)) {
							Text(title.title, style = MaterialTheme.typography.titleMedium, color = rowFg, maxLines = 1, overflow = TextOverflow.Ellipsis)
							Text(
								"${title.chapters} chapters · ${title.genre}",
								style = MaterialTheme.typography.bodyMedium,
								color = rowFg.copy(alpha = 0.9f),
								maxLines = 1,
							)
							Spacer(Modifier.height(6.dp))
							Box(
								Modifier
									.fillMaxWidth(grow * title.minutes / maxMinutes)
									.height(6.dp)
									.background(if (lead) p.onA1 else p.a1, CircleShape),
							)
						}
						Spacer(Modifier.width(10.dp))
						Text(durationLabel(title.minutes).substringBefore(' '), style = MaterialTheme.typography.labelLarge, color = rowFg)
					}
				}
			}
		}
		Spacer(Modifier.height(12.dp))
		Reveal(key, delayMillis = 800) {
			Sticker(
				"Together: ${stats.topTitlesMinutes / 60}h, ${stats.topTitlesMinutes * 100 / stats.totalMinutes.coerceAtLeast(1)}% of your year",
				p.a2, p.onA2,
			)
		}
	}
}

@Composable
internal fun FormatSlide(stats: WrapStats, p: Palette, key: Int) {
	val share = stats.formats.webtoonShare
	val webtoonPercent = (share * 100).toInt()
	// Each side counts up from zero on its own, so neither ever shows a wide "100%" mid-count.
	val webtoon = rememberCountUp(webtoonPercent, key, delayMillis = 300, stiffness = 60f)
	val manga = rememberCountUp(100 - webtoonPercent, key, delayMillis = 300, stiffness = 60f)
	val grow by rememberSpringIn(key, delayMillis = 200, bouncy = true)
	// Real stats may list nothing for a format; the top titles of that format stand in, and an
	// empty pile still draws two blank books.
	val webtoonTitles = remember(stats) {
		stats.formats.webtoonTitles.ifEmpty { stats.topTitles.filter { it.isWebtoon } }
	}
	val mangaTitles = remember(stats) {
		stats.formats.mangaTitles.ifEmpty { stats.topTitles.filter { !it.isWebtoon } }
	}
	SlideFrame(
		key,
		listOf(
			Blob(ExpressiveShapes.Cookie6, p.ghost, 0.9f, 1.05f, 0.05f, turns = 1),
			Blob(ExpressiveShapes.Triangle, p.ghost, 0.6f, -0.1f, 0.9f, turns = -1),
		),
	) {
		Eyebrow("How you read", p, key)
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 80) {
			Text(
				if (share >= 0.5f) "A webtoon scroller\nat heart." else "A page-turner\nat heart.",
				style = MaterialTheme.typography.displaySmall,
				color = p.on,
			)
		}
		Spacer(Modifier.height(16.dp))
		Row(
			Modifier
				.weight(1f)
				.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(10.dp),
		) {
			// Webtoon: a tall rounded screen, the share on top and the series' covers piled below.
			BoxWithConstraints(
				Modifier
					.weight(share.coerceIn(0.25f, 0.75f))
					.fillMaxHeight()
					.graphicsLayer {
						transformOrigin = TransformOrigin(0.5f, 1f)
						scaleY = grow
					}
					.clip(RoundedCornerShape(40.dp))
					.background(p.a1),
			) {
				val width = maxWidth
				val narrow = width < 120.dp
				Column(
					Modifier
						.fillMaxSize()
						.padding(horizontal = if (narrow) 8.dp else 14.dp, vertical = 22.dp),
					horizontalAlignment = Alignment.CenterHorizontally,
				) {
					FormatHeader({ webtoon.value }, "Webtoon", width, big = true, color = p.onA1)
					Spacer(Modifier.height(12.dp))
					CoverPile(
						webtoonTitles, p.onA1, p.a1, key,
						Modifier
							.weight(1f)
							.fillMaxWidth(),
					)
				}
			}
			// Manga: an arch, like a page with a rounded top. The share sits high under the curve and
			// the covers fill the rest, both kept narrower than the curve where they meet it.
			BoxWithConstraints(
				Modifier
					.weight((1f - share).coerceIn(0.25f, 0.75f))
					.fillMaxHeight()
					.graphicsLayer {
						transformOrigin = TransformOrigin(0.5f, 1f)
						scaleY = grow
					}
					.clip(ExpressiveShapes.Arch)
					.background(p.a2),
			) {
				val archWidth = maxWidth
				Column(
					Modifier
						.fillMaxSize()
						.padding(start = 8.dp, end = 8.dp, top = maxHeight * 0.18f, bottom = 14.dp),
					horizontalAlignment = Alignment.CenterHorizontally,
				) {
					// The arch is narrower than the column up where the header sits (80% at 18% down).
					FormatHeader({ manga.value }, "Manga", archWidth * 0.8f, big = false, color = p.onA2)
					Spacer(Modifier.height(10.dp))
					// The pile's top is about a third of the way down, where the curve is still a little
					// narrower than the column. Only a wide arch (manga well over half) reaches it.
					CoverPile(
						mangaTitles, p.onA2, p.a2, key,
						Modifier
							.weight(1f)
							.fillMaxWidth(if (archWidth > 200.dp) 0.88f else 1f),
					)
				}
			}
		}
		Spacer(Modifier.height(12.dp))
		Reveal(key, delayMillis = 500) {
			Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
				Tile("Sessions", stats.sessions.grouped(), p.a3, p.onA3, Modifier.weight(1f), ExpressiveShapes.Pentagon)
				Tile("Per session", durationLabel(stats.minutesPerSession), p.a2, p.onA2, Modifier.weight(1f), ExpressiveShapes.Cookie6)
			}
		}
	}
}

/**
 * A format's share and name, sized to the room it gets so a minority format's thin column never
 * clips it. [percent] is read here only, so the count-up recomposes just this text.
 */
@Composable
private fun FormatHeader(percent: () -> Int, label: String, width: Dp, big: Boolean, color: Color) {
	val type = MaterialTheme.typography
	val number = when {
		big && width >= 150.dp -> type.displayMedium
		width >= 110.dp -> type.headlineLarge
		width >= 80.dp -> type.headlineMedium
		else -> type.headlineSmall
	}
	Text("${percent()}%", style = number, color = color, maxLines = 1, softWrap = false)
	Text(
		label,
		style = if (width >= 90.dp) type.titleMedium else type.titleSmall,
		color = color,
		maxLines = 1,
		softWrap = false,
	)
}

@Composable
internal fun GenresSlide(stats: WrapStats, p: Palette, key: Int) {
	val top = stats.topGenres.first()
	val clock = rememberMinuteClock()
	val shapes = listOf(
		ExpressiveShapes.Cookie9, ExpressiveShapes.Sunny, ExpressiveShapes.Flower,
		ExpressiveShapes.Cookie6, ExpressiveShapes.PuffyDiamond, ExpressiveShapes.Cookie12,
	)
	val fills = listOf(p.a1 to p.onA1, p.a2 to p.onA2, p.a3 to p.onA3)
	SlideFrame(key, listOf(Blob(ExpressiveShapes.Clover8, p.ghost, 1.1f, 1.0f, 1.0f, turns = 1))) {
		Eyebrow("What you read", p, key)
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 80) {
			Text(
				stats.topGenres.getOrNull(1)?.let { "Mostly ${top.name.lowercase()}, with a soft spot for ${it.name.lowercase()}." }
					?: "Mostly ${top.name.lowercase()}.",
				style = MaterialTheme.typography.headlineMedium,
				color = p.on,
			)
		}
		// Genre constellation: one shape per genre, area by share, packed round the biggest.
		BoxWithConstraints(
			Modifier
				.weight(1f)
				.fillMaxWidth(),
		) {
			val density = LocalDensity.current
			val w = with(density) { maxWidth.toPx() }
			val h = with(density) { maxHeight.toPx() }
			val genres = stats.topGenres.take(shapes.size)
			val (centres, radii) = remember(genres, w, h) {
				val base = bubbleRadii(genres.map { it.share }, w, h, 0.5f, with(density) { 46.dp.toPx() })
				val (c, scale) = packBubbles(base, w, h, with(density) { 6.dp.toPx() })
				c to base.map { it * scale }
			}
			genres.forEachIndexed { i, genre ->
				val pop by rememberSpringIn(key, delayMillis = 200 + i * 90, bouncy = true)
				val r = radii[i]
				val (bg, fg) = fills[i % 3]
				val sizeDp = with(density) { (r * 2).toDp() }
				Box(
					Modifier
						.offset { androidx.compose.ui.unit.IntOffset((centres[i].x - r).toInt(), (centres[i].y - r).toInt()) }
						.size(sizeDp)
						.graphicsLayer {
							translationY = sin((clock.value * 6f + i * 0.17f) * 2f * PI.toFloat()) * 4.dp.toPx()
							scaleX = pop
							scaleY = pop
						},
					contentAlignment = Alignment.Center,
				) {
					Box(
						Modifier
							.fillMaxSize()
							.graphicsLayer { rotationZ = clock.value * 360f * (if (i % 2 == 0) 1 else -1) }
							.background(bg, shapes[i]),
					)
					Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(10.dp)) {
						CenterText(
							genre.name,
							if (i == 0) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
							fg,
						)
						Text(
							"${(genre.share * 100).toInt()}%",
							style = (if (i == 0) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleMedium)
								.copy(fontFeatureSettings = "tnum"),
							color = fg,
						)
					}
				}
			}
		}
		Reveal(key, delayMillis = 800) {
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				Pill("${stats.topGenres.size} genres", p.faint, p.on)
				Sticker("${top.name}: ${(top.share * 100).toInt()}% of your time", p.a3, p.onA3, rotation = 2f)
			}
		}
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourcesSlide(stats: WrapStats, p: Palette, key: Int) {
	val podium = stats.topSources.take(3)
	val maxCh = podium.first().chapters.coerceAtLeast(1).toFloat()
	val fills = listOf(p.a1 to p.onA1, p.a2 to p.onA2, p.a3 to p.onA3)
	SlideFrame(key, listOf(Blob(ExpressiveShapes.Sunny, p.ghost, 1.0f, 1.05f, 0.05f, turns = 1))) {
		Eyebrow("Source spotlight", p, key)
		Spacer(Modifier.height(10.dp))
		Reveal(key, delayMillis = 80) {
			Text("${stats.topSource} carried\nyour year.", style = MaterialTheme.typography.displaySmall, color = p.on)
		}
		Spacer(Modifier.height(12.dp))
		// Podium of arches: second, first, third.
		Row(
			Modifier
				.weight(1f)
				.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(10.dp),
			verticalAlignment = Alignment.Bottom,
		) {
			val order = listOf(1, 0, 2).filter { it < podium.size }
			order.forEach { rank ->
				val source = podium[rank]
				val grow by rememberSpringIn(key, delayMillis = 200 + rank * 120, bouncy = true)
				val frac = (0.35f + 0.65f * source.chapters / maxCh).coerceIn(0.3f, 1f)
				val (bg, fg) = fills[rank]
				Column(
					Modifier
						.weight(1f)
						.fillMaxHeight(),
					horizontalAlignment = Alignment.CenterHorizontally,
				) {
					Spacer(Modifier.weight((1f - frac * grow).coerceAtLeast(0.001f)))
					Box(
						Modifier
							.size(44.dp)
							.graphicsLayer { scaleX = grow; scaleY = grow }
							.background(bg, ExpressiveShapes.Cookie9),
						contentAlignment = Alignment.Center,
					) {
						Text("${rank + 1}", style = MaterialTheme.typography.titleLarge, color = fg)
					}
					Spacer(Modifier.height(6.dp))
					CenterText(source.name, MaterialTheme.typography.titleSmall, p.on)
					Spacer(Modifier.height(6.dp))
					Box(
						Modifier
							.weight((frac * grow).coerceAtLeast(0.001f))
							.fillMaxWidth()
							.background(bg, ExpressiveShapes.Arch),
						contentAlignment = Alignment.TopCenter,
					) {
						Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 28.dp)) {
							Text(source.chapters.grouped(), style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"), color = fg)
							Text("chapters", style = MaterialTheme.typography.labelMedium, color = fg)
						}
					}
				}
			}
		}
		Spacer(Modifier.height(12.dp))
		Reveal(key, delayMillis = 600) {
			FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				stats.topSources.drop(3).forEach { Pill("${it.name} · ${it.chapters}", p.faint, p.on) }
				Sticker("${stats.sourcesUsed} sources in total", p.a2, p.onA2, rotation = -3f)
			}
		}
	}
}
