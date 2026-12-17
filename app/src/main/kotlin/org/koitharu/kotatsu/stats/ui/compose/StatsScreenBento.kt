package org.koitharu.kotatsu.stats.ui.compose

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.format.TextStyle as DateTextStyle

/**
 * Version 1, "Expressive Bento": a segmented range pill and category chips over an asymmetric
 * grid of vivid tiles (reading time with a scalloped badge, streak, pages, three small facts),
 * a capsule bar chart of the last seven days with the peak day in coral, the Reading Wrap
 * shortcut and the top series as cards.
 */
@Composable
fun StatsScreenBento(
	state: StatsUiState = sampleStatsUiState(StatsRange.MONTH),
	modifier: Modifier = Modifier,
	onRangeSelect: (StatsRange) -> Unit = {},
	onAllCategoriesClick: () -> Unit = {},
	onCategoryToggle: (CategoryChip) -> Unit = {},
	onSeriesClick: (TopSeriesItem) -> Unit = {},
	onWrapClick: () -> Unit = {},
	onBackClick: (() -> Unit)? = null,
	onSeedDebugClick: (() -> Unit)? = null,
	onResetDebugClick: (() -> Unit)? = null,
	applyStatusBarsPadding: Boolean = true,
	extraBottomPadding: Dp = 0.dp,
) {
	WrapTheme {
		BentoContent(
			state = state,
			modifier = modifier,
			onRangeSelect = onRangeSelect,
			onAllCategoriesClick = onAllCategoriesClick,
			onCategoryToggle = onCategoryToggle,
			onSeriesClick = onSeriesClick,
			onWrapClick = onWrapClick,
			onBackClick = onBackClick,
			onSeedDebugClick = onSeedDebugClick,
			onResetDebugClick = onResetDebugClick,
			applyStatusBarsPadding = applyStatusBarsPadding,
			extraBottomPadding = extraBottomPadding,
		)
	}
}

@Composable
private fun BentoContent(
	state: StatsUiState,
	modifier: Modifier,
	onRangeSelect: (StatsRange) -> Unit,
	onAllCategoriesClick: () -> Unit,
	onCategoryToggle: (CategoryChip) -> Unit,
	onSeriesClick: (TopSeriesItem) -> Unit,
	onWrapClick: () -> Unit,
	onBackClick: (() -> Unit)?,
	onSeedDebugClick: (() -> Unit)?,
	onResetDebugClick: (() -> Unit)?,
	applyStatusBarsPadding: Boolean,
	extraBottomPadding: Dp,
) {
	val cs = MaterialTheme.colorScheme
	val dark = isDarkSurface()
	val nestedScroll = rememberNestedScrollInteropConnection()
	Column(
		modifier
			.fillMaxSize()
			.background(cs.surface)
			.nestedScroll(nestedScroll)
			.verticalScroll(rememberScrollState())
			.then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
			.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
			.padding(bottom = 12.dp + extraBottomPadding),
	) {
		BentoHeader(state, onBackClick, onSeedDebugClick, onResetDebugClick, isEmbedded = !applyStatusBarsPadding)
		Spacer(Modifier.height(10.dp))
		RangeSegments(
			selected = state.range,
			onSelect = onRangeSelect,
			modifier = Modifier.padding(horizontal = 16.dp),
		)
		Spacer(Modifier.height(12.dp))
		CategoryChips(state.categories, state.isUnfiltered, onAllCategoriesClick, onCategoryToggle)
		Spacer(Modifier.height(16.dp))
		if (state.isEmpty) {
			StatsEmptyCard(Modifier.padding(horizontal = 16.dp))
			if (state.showWrapBanner) {
				Spacer(Modifier.height(12.dp))
				WrapShortcut(state.wrapYear, dark, onWrapClick)
			}
		} else {
			BentoBody(state, dark, onSeriesClick, onWrapClick)
		}
	}
}

@Composable
private fun BentoBody(
	state: StatsUiState,
	dark: Boolean,
	onSeriesClick: (TopSeriesItem) -> Unit,
	onWrapClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	Column {
		HeroBento(state, dark)
		Spacer(Modifier.height(10.dp))
		FactsRow(state, dark)
		Spacer(Modifier.height(12.dp))
		WeekChart(state, dark)
		if (state.showWrapBanner) {
			Spacer(Modifier.height(12.dp))
			WrapShortcut(state.wrapYear, dark, onWrapClick)
		}
		Spacer(Modifier.height(24.dp))
		SectionTitle(
			title = "Top series",
			trailing = "${state.seriesCount} series read",
		)
		Spacer(Modifier.height(12.dp))
		Column(
			Modifier.padding(horizontal = 16.dp),
			verticalArrangement = Arrangement.spacedBy(10.dp),
		) {
			val shown = state.topSeries.take(5)
			shown.forEachIndexed { i, item ->
				SeriesCard(item, seriesHue(i), dark) { onSeriesClick(item) }
			}
			val more = state.seriesCount - shown.size
			val moreMinutes = state.otherMinutes + state.topSeries.drop(shown.size).sumOf { it.minutes }
			if (more > 0 && moreMinutes > 0) {
				Text(
					text = "+ $more more series · ${formatDuration(moreMinutes)}",
					style = MaterialTheme.typography.labelLarge,
					color = cs.onSurfaceVariant,
					modifier = Modifier.padding(start = 8.dp, top = 4.dp),
				)
			}
		}
	}
}

@Composable
private fun BentoHeader(
	state: StatsUiState,
	onBackClick: (() -> Unit)?,
	onSeedDebugClick: (() -> Unit)?,
	onResetDebugClick: (() -> Unit)?,
	isEmbedded: Boolean,
) {
	val cs = MaterialTheme.colorScheme
	Row(
		Modifier
			.fillMaxWidth()
			.padding(
				start = if (onBackClick != null) 8.dp else 18.dp,
				end = 16.dp,
				top = if (isEmbedded) 0.dp else 10.dp,
			),
		verticalAlignment = Alignment.CenterVertically,
	) {
		if (onBackClick != null) {
			IconButton(onClick = onBackClick) {
				Icon(
					imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
					contentDescription = stringResource(R.string.back),
					tint = cs.onSurface,
				)
			}
			Spacer(Modifier.width(4.dp))
		}
		Text(
			text = stringResource(R.string.reading_stats),
			style = if (BuildConfig.DEBUG && onSeedDebugClick != null) {
				MaterialTheme.typography.headlineSmall
			} else {
				MaterialTheme.typography.headlineMedium
			},
			color = cs.onSurface,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.weight(1f),
		)
		if (BuildConfig.DEBUG && onSeedDebugClick != null) {
			Spacer(Modifier.width(8.dp))
			val action = if (state.isEmpty || onResetDebugClick == null) onSeedDebugClick else onResetDebugClick
			val label = if (state.isEmpty || onResetDebugClick == null) "Seed" else "Reset"
			Surface(
				onClick = action,
				shape = CircleShape,
				color = cs.tertiaryContainer,
				contentColor = cs.onTertiaryContainer,
			) {
				Text(
					text = label,
					style = MaterialTheme.typography.labelMedium,
					modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
				)
			}
		}
	}
}

/** Day · Week · Month · Year · All as one pill with a sliding, springy selection. */
@Composable
private fun RangeSegments(selected: StatsRange, onSelect: (StatsRange) -> Unit, modifier: Modifier = Modifier) {
	val cs = MaterialTheme.colorScheme
	val ranges = StatsRange.entries
	BoxWithConstraints(
		modifier
			.fillMaxWidth()
			.height(52.dp)
			.background(cs.surfaceContainerHigh, CircleShape)
			.padding(4.dp),
	) {
		val segment = maxWidth / ranges.size
		val offset by animateDpAsState(
			targetValue = segment * selected.ordinal,
			animationSpec = WrapMotion.spatial(),
			label = "segment",
		)
		Box(
			Modifier
				.offset(x = offset)
				.width(segment)
				.fillMaxHeight()
				.background(cs.primary, CircleShape),
		)
		Row(Modifier.fillMaxSize()) {
			ranges.forEach { range ->
				val isSelected = range == selected
				val textColor by animateColorAsState(
					targetValue = if (isSelected) cs.onPrimary else cs.onSurfaceVariant,
					animationSpec = WrapMotion.effects(),
					label = "segmentText",
				)
				Box(
					Modifier
						.weight(1f)
						.fillMaxHeight()
						.clip(CircleShape)
						.selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(range) }),
					contentAlignment = Alignment.Center,
				) {
					val label = stringResource(range.titleResId)
					Text(
						text = label,
						style = when {
							label.length > 9 -> MaterialTheme.typography.labelSmall.copy(
								fontSize = 10.5.sp,
								letterSpacing = (-0.3).sp,
							)

							label.length > 6 -> MaterialTheme.typography.labelMedium.copy(
								letterSpacing = (-0.2).sp,
							)

							else -> MaterialTheme.typography.labelLarge
						},
						color = textColor,
						maxLines = 1,
						softWrap = false,
						overflow = TextOverflow.Ellipsis,
						modifier = Modifier.padding(horizontal = 2.dp),
					)
				}
			}
		}
	}
}

@Composable
private fun CategoryChips(
	categories: List<CategoryChip>,
	isUnfiltered: Boolean,
	onAllClick: () -> Unit,
	onToggle: (CategoryChip) -> Unit,
) {
	Row(
		Modifier
			.fillMaxWidth()
			.horizontalScroll(rememberScrollState())
			.padding(horizontal = 16.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
	) {
		BentoChip("All", isUnfiltered, onAllClick)
		categories.forEach { chip ->
			BentoChip(chip.title, chip.isSelected) { onToggle(chip) }
		}
	}
}

@Composable
private fun BentoChip(text: String, selected: Boolean, onClick: () -> Unit) {
	val cs = MaterialTheme.colorScheme
	Surface(
		onClick = onClick,
		shape = RoundedCornerShape(12.dp),
		color = if (selected) cs.secondaryContainer else Color.Transparent,
		contentColor = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant,
		border = if (selected) null else BorderStroke(1.dp, cs.outlineVariant),
	) {
		Row(
			Modifier
				.height(36.dp)
				.padding(start = if (selected) 10.dp else 16.dp, end = 16.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			if (selected) {
				Icon(
					painter = painterResource(R.drawable.ic_check),
					contentDescription = null,
					modifier = Modifier.size(18.dp),
				)
				Spacer(Modifier.width(6.dp))
			}
			Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
		}
	}
}

/** The big asymmetric pair: reading time on the left, streak over pages on the right. */
@Composable
private fun HeroBento(state: StatsUiState, dark: Boolean) {
	Row(
		Modifier
			.fillMaxWidth()
			.height(304.dp)
			.padding(horizontal = 16.dp),
		horizontalArrangement = Arrangement.spacedBy(10.dp),
	) {
		TimeTile(
			state = state,
			tones = WrapHue.COBALT.tones(dark),
			badge = WrapHue.MARIGOLD.tones(dark),
			modifier = Modifier
				.weight(1.12f)
				.fillMaxHeight(),
		)
		Column(
			Modifier
				.weight(1f)
				.fillMaxHeight(),
			verticalArrangement = Arrangement.spacedBy(10.dp),
		) {
			StreakTile(
				state = state,
				tones = WrapHue.CORAL.tones(dark),
				modifier = Modifier
					.weight(1f)
					.fillMaxWidth(),
			)
			PagesTile(
				state = state,
				tones = WrapHue.EMERALD.tones(dark),
				modifier = Modifier
					.weight(1f)
					.fillMaxWidth(),
			)
		}
	}
}

@Composable
private fun TimeTile(state: StatsUiState, tones: HueTones, badge: HueTones, modifier: Modifier) {
	val hours = state.totalMinutes / 60
	val minutes = state.totalMinutes % 60
	val digits = hours.toString().length
	val numberSize = when {
		digits <= 2 -> 56.sp
		digits == 3 -> 44.sp
		else -> 36.sp
	}
	Column(
		modifier
			.background(tones.container, RoundedCornerShape(topStart = 44.dp, topEnd = 16.dp, bottomEnd = 44.dp, bottomStart = 16.dp))
			.padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 20.dp),
	) {
		Row(verticalAlignment = Alignment.CenterVertically) {
			Box(
				Modifier
					.size(56.dp)
					.graphicsLayer { rotationZ = 12f }
					.background(badge.mark, ExpressiveShapes.Clover8),
				contentAlignment = Alignment.Center,
			) {
				Icon(
					painter = painterResource(R.drawable.ic_timer),
					contentDescription = null,
					tint = badge.onMark,
					modifier = Modifier
						.size(26.dp)
						.graphicsLayer { rotationZ = -12f },
				)
			}
		}
		Spacer(Modifier.weight(1f))
		Text(
			text = "Reading time",
			style = MaterialTheme.typography.titleSmall,
			color = tones.onContainer.copy(alpha = 0.86f),
		)
		Text(
			text = buildAnnotatedString {
				append(hours.toString())
				withStyle(SpanStyle(fontSize = numberSize * 0.42f, letterSpacing = 0.sp)) {
					append("h ")
				}
				withStyle(
					SpanStyle(
						fontSize = numberSize * 0.42f,
						letterSpacing = 0.sp,
						color = tones.onContainer.copy(alpha = 0.86f),
					),
				) {
					append(minutes.toString().padStart(2, '0'))
					append("m")
				}
			},
			style = MaterialTheme.typography.displayLarge.copy(
				fontSize = numberSize,
				lineHeight = numberSize,
				letterSpacing = (-2).sp,
				fontFeatureSettings = "tnum",
			),
			color = tones.onContainer,
			maxLines = 1,
			softWrap = false,
		)
		Spacer(Modifier.height(10.dp))
		Row(
			Modifier
				.background(tones.onContainer.copy(alpha = 0.16f), CircleShape)
				.padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			val falling = (state.trendPercent ?: 0) < 0
			Icon(
				painter = painterResource(R.drawable.ic_trending_small),
				contentDescription = null,
				tint = tones.onContainer,
				modifier = Modifier
					.size(14.dp)
					.graphicsLayer { scaleY = if (falling) -1f else 1f },
			)
			Spacer(Modifier.width(4.dp))
			Text(
				text = state.trendText(),
				style = MaterialTheme.typography.labelSmall,
				color = tones.onContainer,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
		Spacer(Modifier.height(8.dp))
		val sublabel = if (state.range == StatsRange.DAY) {
			val prev = state.previousMinutes ?: 0
			if (prev > 0) "Yesterday ${formatDuration(prev)}" else "Today's total"
		} else {
			"≈ ${formatDuration(state.dailyAverageMinutes)} a day"
		}
		Text(
			text = sublabel,
			style = MaterialTheme.typography.bodySmall,
			color = tones.onContainer.copy(alpha = 0.86f),
		)
	}
}

@Composable
private fun StreakTile(state: StatsUiState, tones: HueTones, modifier: Modifier) {
	Column(
		modifier
			.background(tones.container, RoundedCornerShape(topStart = 16.dp, topEnd = 44.dp, bottomEnd = 16.dp, bottomStart = 16.dp))
			.padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
	) {
		Text(
			text = "Day streak",
			style = MaterialTheme.typography.labelLarge,
			color = tones.onContainer.copy(alpha = 0.9f),
		)
		Spacer(Modifier.weight(1f))
		Text(
			text = buildAnnotatedString {
				append(state.currentStreak.toString())
				withStyle(SpanStyle(fontSize = 16.sp, color = tones.onContainer.copy(alpha = 0.86f))) {
					append(" days")
				}
			},
			style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
			color = tones.onContainer,
			maxLines = 1,
		)
		Spacer(Modifier.height(6.dp))
		Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
			state.lastSevenDays.forEach { day ->
				Box(
					Modifier
						.size(10.dp)
						.background(
							tones.onContainer.copy(alpha = if (day.minutes > 0) 1f else 0.25f),
							CircleShape,
						),
				)
			}
		}
		Spacer(Modifier.height(6.dp))
		Text(
			text = "Best ${state.longestStreak} days",
			style = MaterialTheme.typography.labelMedium,
			color = tones.onContainer.copy(alpha = 0.86f),
		)
	}
}

@Composable
private fun PagesTile(state: StatsUiState, tones: HueTones, modifier: Modifier) {
	Column(
		modifier
			.background(tones.container, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 44.dp, bottomStart = 16.dp))
			.padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
	) {
		Text(
			text = stringResource(R.string.pages),
			style = MaterialTheme.typography.labelLarge,
			color = tones.onContainer.copy(alpha = 0.9f),
		)
		Spacer(Modifier.weight(1f))
		Text(
			text = formatShortCount(state.pagesRead),
			style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
			color = tones.onContainer,
			maxLines = 1,
			softWrap = false,
			overflow = TextOverflow.Ellipsis,
		)
		Spacer(Modifier.height(8.dp))
		Text(
			text = "${formatShortCount(state.chaptersRead)} chapters",
			style = MaterialTheme.typography.labelLarge,
			color = tones.onContainer,
			maxLines = 1,
			softWrap = false,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier
				.background(tones.onContainer.copy(alpha = 0.16f), CircleShape)
				.padding(horizontal = 12.dp, vertical = 6.dp),
		)
	}
}

/** Three small facts in a row, each in its own vibrant hue. */
@Composable
private fun FactsRow(state: StatsUiState, dark: Boolean) {
	Row(
		Modifier
			.fillMaxWidth()
			.height(96.dp)
			.padding(horizontal = 16.dp),
		horizontalArrangement = Arrangement.spacedBy(10.dp),
	) {
		FactTile(
			value = formatShortCount(state.seriesCount),
			label = "series",
			tones = WrapHue.MARIGOLD.tones(dark),
			shape = RoundedCornerShape(topStart = 28.dp, topEnd = 12.dp, bottomEnd = 12.dp, bottomStart = 28.dp),
			modifier = Modifier.weight(1f),
		)
		FactTile(
			value = formatShortCount(state.sessions),
			label = "sessions",
			tones = WrapHue.VIOLET.tones(dark),
			shape = RoundedCornerShape(12.dp),
			modifier = Modifier.weight(1f),
		)
		FactTile(
			value = formatDuration(state.minutesPerSession),
			label = "per session",
			tones = WrapHue.TEAL.tones(dark),
			shape = RoundedCornerShape(topStart = 12.dp, topEnd = 28.dp, bottomEnd = 28.dp, bottomStart = 12.dp),
			modifier = Modifier.weight(1f),
		)
	}
}

@Composable
private fun FactTile(
	value: String,
	label: String,
	tones: HueTones,
	shape: Shape,
	modifier: Modifier,
) {
	Column(
		modifier
			.fillMaxHeight()
			.background(tones.soft, shape)
			.padding(horizontal = 14.dp, vertical = 14.dp),
		verticalArrangement = Arrangement.Bottom,
	) {
		Text(
			text = value,
			style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
			color = tones.onSoft,
			maxLines = 1,
			softWrap = false,
			overflow = TextOverflow.Ellipsis,
		)
		Text(
			text = label,
			style = MaterialTheme.typography.labelMedium,
			color = tones.onSoft.copy(alpha = 0.86f),
			maxLines = 1,
		)
	}
}

/** Seven capsule bars, the busiest day in coral with its minutes inside. */
@Composable
private fun WeekChart(state: StatsUiState, dark: Boolean) {
	val cs = MaterialTheme.colorScheme
	val week = state.lastSevenDays
	val max = week.maxOfOrNull { it.minutes }?.coerceAtLeast(1) ?: 1
	val peakIndex = week.indices.maxByOrNull { week[it].minutes } ?: -1
	val normal = WrapHue.COBALT.tones(dark)
	val peak = WrapHue.CORAL.tones(dark)
	Column(
		Modifier
			.padding(horizontal = 16.dp)
			.fillMaxWidth()
			.background(cs.surfaceContainerLow, RoundedCornerShape(32.dp))
			.padding(20.dp),
	) {
		Row(verticalAlignment = Alignment.CenterVertically) {
			Column(Modifier.weight(1f)) {
				Text(
					text = "Last 7 days",
					style = MaterialTheme.typography.titleMedium,
					color = cs.onSurface,
				)
				Text(
					text = "${formatDuration(week.sumOf { it.minutes })} · ${week.count { it.minutes > 0 }} of 7 days",
					style = MaterialTheme.typography.bodySmall,
					color = cs.onSurfaceVariant,
				)
			}
			if (peakIndex >= 0) {
				Text(
					text = "Peak · " + week[peakIndex].date.dayOfWeek.getDisplayName(DateTextStyle.SHORT, Locale.getDefault()),
					style = MaterialTheme.typography.labelLarge,
					color = peak.onSoft,
					modifier = Modifier
						.background(peak.soft, CircleShape)
						.padding(horizontal = 12.dp, vertical = 6.dp),
				)
			}
		}
		Spacer(Modifier.height(18.dp))
		Row(
			Modifier
				.fillMaxWidth()
				.height(176.dp),
			horizontalArrangement = Arrangement.spacedBy(8.dp),
		) {
			week.forEachIndexed { i, day ->
				val isToday = day.date == state.today
				val tones = if (i == peakIndex) peak else normal
				val fraction = if (day.minutes > 0) (day.minutes.toFloat() / max).coerceAtLeast(0.08f) else 0f
				Column(
					Modifier
						.weight(1f)
						.fillMaxHeight(),
					horizontalAlignment = Alignment.CenterHorizontally,
				) {
					Box(
						Modifier
							.weight(1f)
							.fillMaxWidth()
							.background(cs.surfaceContainerHighest, CircleShape),
						contentAlignment = Alignment.BottomCenter,
					) {
						if (fraction > 0f) {
							Box(
								Modifier
									.fillMaxWidth()
									.fillMaxHeight(fraction)
									.background(tones.mark, CircleShape),
								contentAlignment = Alignment.TopCenter,
							) {
								if (fraction >= 0.3f) {
									Text(
										text = day.minutes.toString(),
										style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
										color = tones.onMark,
										maxLines = 1,
										modifier = Modifier.padding(top = 10.dp),
									)
								}
							}
						}
					}
					Spacer(Modifier.height(8.dp))
					Text(
						text = day.date.dayOfWeek.getDisplayName(DateTextStyle.NARROW, Locale.getDefault()),
						style = MaterialTheme.typography.labelLarge,
						color = if (isToday) cs.onPrimary else cs.onSurfaceVariant,
						modifier = Modifier
							.background(if (isToday) cs.primary else Color.Transparent, CircleShape)
							.padding(horizontal = 9.dp, vertical = 3.dp),
					)
				}
			}
		}
		Spacer(Modifier.height(10.dp))
		Text(
			text = "minutes read per day",
			style = MaterialTheme.typography.labelSmall,
			color = cs.onSurfaceVariant,
		)
	}
}

/** The Reading Wrap entry: clean, legible violet card with zero overlapping shapes. */
@Composable
private fun WrapShortcut(year: Int, dark: Boolean, onClick: () -> Unit) {
	val violet = WrapHue.VIOLET.tones(dark)
	val sun = WrapHue.MARIGOLD
	Surface(
		onClick = onClick,
		shape = RoundedCornerShape(32.dp),
		color = violet.container,
		contentColor = violet.onContainer,
		modifier = Modifier
			.padding(horizontal = 16.dp)
			.fillMaxWidth()
			.height(108.dp),
	) {
		Row(
			Modifier
				.fillMaxSize()
				.padding(start = 18.dp, end = 18.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Box(
				Modifier
					.size(54.dp)
					.background(violet.onContainer, CircleShape),
				contentAlignment = Alignment.Center,
			) {
				Icon(
					painter = painterResource(R.drawable.ic_wrap),
					contentDescription = null,
					tint = violet.container,
					modifier = Modifier.size(26.dp),
				)
			}
			Spacer(Modifier.width(14.dp))
			Column(Modifier.weight(1f)) {
				Text(
					text = stringResource(R.string.wrap_banner_title, year),
					style = MaterialTheme.typography.titleMedium,
					color = violet.onContainer,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
				Spacer(Modifier.height(2.dp))
				Text(
					text = stringResource(R.string.wrap_banner_text),
					style = MaterialTheme.typography.bodySmall,
					color = violet.onContainer.copy(alpha = 0.88f),
					maxLines = 2,
					overflow = TextOverflow.Ellipsis,
				)
			}
			Spacer(Modifier.width(12.dp))
			Box(
				Modifier
					.size(44.dp)
					.background(Color(sun.pastel), CircleShape),
				contentAlignment = Alignment.Center,
			) {
				Icon(
					imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
					contentDescription = null,
					tint = Color(sun.onPastel),
				)
			}
		}
	}
}

@Composable
private fun SectionTitle(title: String, trailing: String) {
	val cs = MaterialTheme.colorScheme
	Row(
		Modifier
			.fillMaxWidth()
			.padding(horizontal = 20.dp),
		verticalAlignment = Alignment.Bottom,
	) {
		Text(
			text = title,
			style = MaterialTheme.typography.titleLarge,
			color = cs.onSurface,
			modifier = Modifier.weight(1f),
		)
		Text(
			text = trailing,
			style = MaterialTheme.typography.labelLarge,
			color = cs.onSurfaceVariant,
		)
	}
}

@Composable
private fun SeriesCard(item: TopSeriesItem, hue: WrapHue, dark: Boolean, onClick: () -> Unit) {
	val cs = MaterialTheme.colorScheme
	val tones = hue.tones(dark)
	Surface(
		onClick = onClick,
		shape = RoundedCornerShape(24.dp),
		color = cs.surfaceContainer,
		contentColor = cs.onSurface,
		modifier = Modifier.fillMaxWidth(),
	) {
		Row(
			Modifier
				.height(124.dp)
				.padding(10.dp),
		) {
			StatsCover(
				title = item.title,
				coverUrl = item.coverUrl,
				hue = hue,
				caption = item.source,
				source = item.mangaSource,
				fallbackCoverUrl = item.fallbackCoverUrl,
				shape = RoundedCornerShape(16.dp),
				modifier = Modifier
					.width(74.dp)
					.fillMaxHeight(),
			)
			Spacer(Modifier.width(14.dp))
			Column(
				Modifier
					.weight(1f)
					.fillMaxHeight()
					.padding(top = 4.dp, bottom = 4.dp, end = 4.dp),
			) {
				Row(verticalAlignment = Alignment.Top) {
					Text(
						text = item.title,
						style = MaterialTheme.typography.titleMedium,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
						modifier = Modifier.weight(1f),
					)
					Spacer(Modifier.width(8.dp))
					Text(
						text = formatDuration(item.minutes),
						style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
						color = tones.onSoft,
						maxLines = 1,
						modifier = Modifier
							.background(tones.soft, CircleShape)
							.padding(horizontal = 10.dp, vertical = 5.dp),
					)
				}
				Spacer(Modifier.height(2.dp))
				Text(
					text = "${item.source} · ${formatShortCount(item.chaptersRead)} ch · ${formatShortCount(item.pagesRead)} pages",
					style = MaterialTheme.typography.bodySmall,
					color = cs.onSurfaceVariant,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
				Spacer(Modifier.weight(1f))
				Row(verticalAlignment = Alignment.CenterVertically) {
					Box(
						Modifier
							.weight(1f)
							.height(10.dp)
							.background(cs.surfaceContainerHighest, CircleShape),
					) {
						Box(
							Modifier
								.fillMaxWidth(item.progress.coerceIn(0.04f, 1f))
								.fillMaxHeight()
								.background(tones.mark, CircleShape),
						)
					}
					Spacer(Modifier.width(10.dp))
					Text(
						text = if (item.isFinished) "Finished" else formatPercent(item.progress),
						style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
						color = cs.onSurfaceVariant,
						maxLines = 1,
					)
				}
			}
		}
	}
}
