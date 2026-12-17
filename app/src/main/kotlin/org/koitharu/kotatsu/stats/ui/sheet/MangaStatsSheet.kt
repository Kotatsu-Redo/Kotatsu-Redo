package org.koitharu.kotatsu.stats.ui.sheet

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import coil3.ImageLoader
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.sheet.BaseAdaptiveSheet
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.databinding.SheetStatsMangaBinding
import org.koitharu.kotatsu.details.ui.DetailsActivity
import org.koitharu.kotatsu.stats.ui.compose.HueTones
import org.koitharu.kotatsu.stats.ui.compose.StatsCover
import org.koitharu.kotatsu.stats.ui.compose.StatsEmptyCard
import org.koitharu.kotatsu.stats.ui.compose.formatCount
import org.koitharu.kotatsu.stats.ui.compose.formatDuration
import org.koitharu.kotatsu.stats.ui.compose.formatPercent
import org.koitharu.kotatsu.stats.ui.compose.formatShortCount
import org.koitharu.kotatsu.stats.ui.compose.isDarkSurface
import org.koitharu.kotatsu.stats.ui.compose.seriesHue
import org.koitharu.kotatsu.stats.ui.compose.tones
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class MangaStatsSheet : BaseAdaptiveSheet<SheetStatsMangaBinding>() {

	private val viewModel: MangaStatsViewModel by viewModels()

	@Inject
	lateinit var imageLoader: ImageLoader

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?): SheetStatsMangaBinding {
		return SheetStatsMangaBinding.inflate(inflater, container, false)
	}

	override fun onViewBindingCreated(binding: SheetStatsMangaBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		val appContext = requireContext().applicationContext
		val showOpenButton = activity !is DetailsActivity
		binding.composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		binding.composeView.setContent {
			val state by viewModel.uiState.collectAsState()
			val covers = remember(imageLoader) { WrapCovers(appContext, imageLoader) }
			CompositionLocalProvider(LocalWrapCovers provides covers) {
				WrapTheme {
					MangaStatsSheetContent(
						state = state,
						showOpenButton = showOpenButton,
						onOpenDetails = {
							dismissAllowingStateLoss()
							router.openDetails(state.manga)
						},
					)
				}
			}
		}
	}

	override fun onStart() {
		super.onStart()
		(dialog as? BottomSheetDialog)?.behavior?.apply {
			skipCollapsed = true
			state = BottomSheetBehavior.STATE_EXPANDED
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		viewBinding?.scrollView?.updatePadding(
			bottom = insets.getInsets(typeMask).bottom,
		)
		return insets.consume(v, typeMask, bottom = true)
	}
}

@Composable
private fun MangaStatsSheetContent(
	state: MangaStatsUiState,
	showOpenButton: Boolean,
	onOpenDetails: () -> Unit,
) {
	val dark = isDarkSurface()
	val coverHue = remember(state.manga.id) { seriesHue((state.manga.id % 8L).toInt()) }
	Column(
		modifier = Modifier
			.fillMaxWidth()
			.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
		verticalArrangement = Arrangement.spacedBy(12.dp),
	) {
		MangaHeroHeader(
			state = state,
			hue = coverHue,
			dark = dark,
			showOpenButton = showOpenButton,
			onOpenDetails = onOpenDetails,
		)
		if (state.isEmpty && !state.isLoading) {
			StatsEmptyCard()
		} else if (!state.isEmpty) {
			PrimaryMetricRow(state = state, dark = dark)
			SecondaryFactsRow(state = state, dark = dark)
			if (state.recentDays.isNotEmpty()) {
				ReadingActivityCard(state = state, dark = dark)
			}
		}
	}
}

@Composable
private fun MangaHeroHeader(
	state: MangaStatsUiState,
	hue: WrapHue,
	dark: Boolean,
	showOpenButton: Boolean,
	onOpenDetails: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val tones = hue.tones(dark)
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.clip(RoundedCornerShape(24.dp))
			.background(cs.surfaceContainer)
			.then(if (showOpenButton) Modifier.clickable(onClick = onOpenDetails) else Modifier)
			.padding(12.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		StatsCover(
			title = state.title,
			coverUrl = state.coverUrl,
			fallbackCoverUrl = state.fallbackCoverUrl,
			hue = hue,
			caption = state.sourceTitle,
			source = state.manga.source,
			manga = state.manga,
			shape = RoundedCornerShape(16.dp),
			modifier = Modifier
				.width(82.dp)
				.height(118.dp),
		)
		Spacer(Modifier.width(14.dp))
		Column(
			modifier = Modifier
				.weight(1f)
				.heightIn(min = 118.dp)
				.padding(vertical = 2.dp),
			verticalArrangement = Arrangement.SpaceBetween,
		) {
			Column {
				Row(
					modifier = Modifier.fillMaxWidth(),
					verticalAlignment = Alignment.Top,
				) {
					Text(
						text = state.title,
						style = MaterialTheme.typography.titleMedium,
						color = cs.onSurface,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
						modifier = Modifier.weight(1f),
					)
					if (showOpenButton) {
						Spacer(Modifier.width(8.dp))
						FilledTonalIconButton(
							onClick = onOpenDetails,
							modifier = Modifier.size(34.dp),
						) {
							Icon(
								imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
								contentDescription = stringResource(R.string.details),
								modifier = Modifier.size(20.dp),
							)
						}
					}
				}
				Spacer(Modifier.height(4.dp))
				val dateSummary = remember(state.firstReadDate, state.lastReadDate) {
					formatDateRange(state.firstReadDate, state.lastReadDate)
				}
				val subtitle = if (dateSummary != null) {
					"${state.sourceTitle} · $dateSummary"
				} else {
					state.sourceTitle
				}
				Text(
					text = subtitle,
					style = MaterialTheme.typography.bodySmall,
					color = cs.onSurfaceVariant,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
			if (state.progress > 0f || state.totalChapters > 0) {
				Column(Modifier.padding(top = 10.dp)) {
					Row(
						modifier = Modifier.fillMaxWidth(),
						horizontalArrangement = Arrangement.SpaceBetween,
						verticalAlignment = Alignment.CenterVertically,
					) {
						Text(
							text = if (state.isFinished) "Finished" else formatPercent(state.progress),
							style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
							color = tones.mark,
						)
						if (state.totalChapters > 0) {
							Text(
								text = "${formatCount(state.chaptersRead)} / ${formatCount(state.totalChapters)} ch",
								style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
								color = cs.onSurfaceVariant,
							)
						}
					}
					Spacer(Modifier.height(6.dp))
					Box(
						Modifier
							.fillMaxWidth()
							.height(8.dp)
							.background(cs.surfaceContainerHighest, CircleShape),
					) {
						if (state.progress > 0f) {
							Box(
								Modifier
									.fillMaxWidth(state.progress.coerceIn(0.05f, 1f))
									.fillMaxHeight()
									.background(tones.mark, CircleShape),
							)
						}
					}
				}
			}
		}
	}
}

@Composable
private fun PrimaryMetricRow(state: MangaStatsUiState, dark: Boolean) {
	val cobalt = WrapHue.COBALT.tones(dark)
	val emerald = WrapHue.EMERALD.tones(dark)
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.height(IntrinsicSize.Min)
			.heightIn(min = 108.dp),
		horizontalArrangement = Arrangement.spacedBy(10.dp),
	) {
		val timeText = when {
			state.totalDurationMs <= 0L -> "—"
			state.totalDurationMs < 60_000L -> "< 1m"
			else -> formatDuration(state.totalMinutes)
		}
		val timeSub = when {
			state.avgMinutesPerSession > 0 -> "≈ ${formatDuration(state.avgMinutesPerSession)} / session"
			state.activeDays > 0 -> "Across ${state.activeDays} ${if (state.activeDays == 1) "day" else "days"}"
			else -> null
		}
		MetricBentoTile(
			label = "Reading time",
			value = timeText,
			badge = timeSub,
			tones = cobalt,
			shape = RoundedCornerShape(topStart = 28.dp, topEnd = 14.dp, bottomEnd = 28.dp, bottomStart = 14.dp),
			modifier = Modifier
				.weight(1f)
				.fillMaxHeight(),
		)
		val pagesSub = if (state.avgPagesPerDay > 0) {
			"≈ ${formatShortCount(state.avgPagesPerDay)} / day"
		} else {
			null
		}
		MetricBentoTile(
			label = stringResource(R.string.pages),
			value = formatShortCount(state.totalPages),
			badge = pagesSub,
			tones = emerald,
			shape = RoundedCornerShape(topStart = 14.dp, topEnd = 28.dp, bottomEnd = 14.dp, bottomStart = 28.dp),
			modifier = Modifier
				.weight(1f)
				.fillMaxHeight(),
		)
	}
}

@Composable
private fun MetricBentoTile(
	label: String,
	value: String,
	badge: String?,
	tones: HueTones,
	shape: Shape,
	modifier: Modifier = Modifier,
) {
	Column(
		modifier = modifier
			.background(tones.container, shape)
			.padding(horizontal = 16.dp, vertical = 14.dp),
	) {
		Text(
			text = label,
			style = MaterialTheme.typography.labelLarge,
			color = tones.onContainer.copy(alpha = 0.88f),
			maxLines = 1,
		)
		Spacer(Modifier.weight(1f))
		Text(
			text = value,
			style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
			color = tones.onContainer,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
		if (badge != null) {
			Spacer(Modifier.height(4.dp))
			Text(
				text = badge,
				style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
				color = tones.onContainer.copy(alpha = 0.85f),
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
	}
}

@Composable
private fun SecondaryFactsRow(state: MangaStatsUiState, dark: Boolean) {
	val thirdValue = if (state.avgMinutesPerSession > 0) {
		formatDuration(state.avgMinutesPerSession)
	} else if (state.avgPagesPerSession > 0) {
		formatCompactCount(state.avgPagesPerSession)
	} else {
		"—"
	}
	val thirdLabel = if (state.avgMinutesPerSession > 0) "per session" else "pages / sess."
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.height(IntrinsicSize.Min)
			.heightIn(min = 74.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
	) {
		SmallFactTile(
			value = formatShortCount(state.sessionsCount),
			label = "sessions",
			tones = WrapHue.MARIGOLD.tones(dark),
			shape = RoundedCornerShape(topStart = 24.dp, topEnd = 12.dp, bottomEnd = 12.dp, bottomStart = 24.dp),
			modifier = Modifier.weight(1f),
		)
		SmallFactTile(
			value = formatShortCount(state.activeDays),
			label = "active days",
			tones = WrapHue.VIOLET.tones(dark),
			shape = RoundedCornerShape(12.dp),
			modifier = Modifier.weight(1f),
		)
		SmallFactTile(
			value = thirdValue,
			label = thirdLabel,
			tones = WrapHue.TEAL.tones(dark),
			shape = RoundedCornerShape(topStart = 12.dp, topEnd = 24.dp, bottomEnd = 24.dp, bottomStart = 12.dp),
			modifier = Modifier.weight(1f),
		)
	}
}

@Composable
private fun SmallFactTile(
	value: String,
	label: String,
	tones: HueTones,
	shape: Shape,
	modifier: Modifier = Modifier,
) {
	Column(
		modifier = modifier
			.fillMaxHeight()
			.background(tones.soft, shape)
			.padding(horizontal = 12.dp, vertical = 10.dp),
		verticalArrangement = Arrangement.Bottom,
	) {
		Text(
			text = value,
			style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
			color = tones.onSoft,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
		Text(
			text = label,
			style = MaterialTheme.typography.labelSmall,
			color = tones.onSoft.copy(alpha = 0.85f),
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
	}
}

@Composable
private fun ReadingActivityCard(state: MangaStatsUiState, dark: Boolean) {
	val cs = MaterialTheme.colorScheme
	val days = state.recentDays
	val usePagesMetric = remember(days) { days.any { it.pages > 0 } }
	val values = remember(days, usePagesMetric) {
		days.map { if (usePagesMetric) it.pages else it.minutes }
	}
	val maxVal = values.maxOrNull()?.coerceAtLeast(1) ?: 1
	val peakIndex = values.indices.maxByOrNull { values[it] } ?: -1
	var selectedIndex by remember(days) { mutableIntStateOf(-1) }

	val normal = WrapHue.COBALT.tones(dark)
	val peak = WrapHue.CORAL.tones(dark)
	val today = remember { LocalDate.now() }

	Column(
		modifier = Modifier
			.fillMaxWidth()
			.background(cs.surfaceContainerLow, RoundedCornerShape(28.dp))
			.padding(18.dp),
	) {
		Row(verticalAlignment = Alignment.CenterVertically) {
			Column(Modifier.weight(1f)) {
				Text(
					text = "Reading activity",
					style = MaterialTheme.typography.titleMedium,
					color = cs.onSurface,
				)
				val selectedDay = days.getOrNull(selectedIndex)
				val subtitle = if (selectedDay != null) {
					buildDayBreakdown(selectedDay, today)
				} else if (state.activeDays > days.size) {
					"Last ${days.size} of ${state.activeDays} active days · Tap a bar"
				} else {
					"${state.activeDays} active ${if (state.activeDays == 1) "day" else "days"} · Tap a bar"
				}
				Text(
					text = subtitle,
					style = MaterialTheme.typography.bodySmall,
					color = cs.onSurfaceVariant,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
			if (peakIndex >= 0 && values[peakIndex] > 0) {
				Spacer(Modifier.width(8.dp))
				val peakText = if (usePagesMetric) {
					"Peak · ${formatCompactCount(values[peakIndex])} p"
				} else {
					"Peak · ${formatDuration(values[peakIndex])}"
				}
				Text(
					text = peakText,
					style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
					color = peak.onSoft,
					maxLines = 1,
					modifier = Modifier
						.background(peak.soft, CircleShape)
						.padding(horizontal = 10.dp, vertical = 5.dp),
				)
			}
		}

		Spacer(Modifier.height(16.dp))

		val denseBars = days.size >= 6
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.height(152.dp),
			horizontalArrangement = Arrangement.spacedBy(
				space = if (denseBars) 6.dp else 10.dp,
				alignment = Alignment.CenterHorizontally,
			),
		) {
			days.forEachIndexed { index, day ->
				val value = values[index]
				val isPeak = index == peakIndex
				val isSelected = index == selectedIndex
				val dimmed = selectedIndex >= 0 && !isSelected
				val tones = if (isPeak) peak else normal
				val fraction = if (value > 0) (value.toFloat() / maxVal).coerceAtLeast(0.14f) else 0f
				val labelBg by animateColorAsState(
					targetValue = if (isSelected) cs.primary else Color.Transparent,
					animationSpec = WrapMotion.effects(),
					label = "dayLabelBg",
				)
				val labelInk by animateColorAsState(
					targetValue = if (isSelected) cs.onPrimary else cs.onSurfaceVariant,
					animationSpec = WrapMotion.effects(),
					label = "dayLabelInk",
				)

				val barColumnModifier = if (days.size >= 5) {
					Modifier.weight(1f)
				} else {
					Modifier.width(48.dp)
				}

				Column(
					modifier = barColumnModifier
						.fillMaxHeight()
						.clip(RoundedCornerShape(14.dp))
						.clickable {
							selectedIndex = if (selectedIndex == index) -1 else index
						},
					horizontalAlignment = Alignment.CenterHorizontally,
				) {
					Box(
						modifier = Modifier
							.weight(1f)
							.fillMaxWidth()
							.padding(horizontal = if (denseBars) 1.dp else 3.dp)
							.background(cs.surfaceContainerHighest, CircleShape),
						contentAlignment = Alignment.BottomCenter,
					) {
						if (fraction > 0f) {
							Box(
								modifier = Modifier
									.fillMaxWidth()
									.fillMaxHeight(fraction)
									.graphicsLayer { alpha = if (dimmed) 0.42f else 1f }
									.background(tones.mark, CircleShape),
								contentAlignment = Alignment.TopCenter,
							) {
								if (fraction >= 0.34f) {
									Text(
										text = formatCompactCount(value),
										style = MaterialTheme.typography.labelSmall.copy(
											fontSize = if (denseBars) 10.sp else 11.sp,
											letterSpacing = (-0.2).sp,
											fontFeatureSettings = "tnum",
										),
										color = tones.onMark,
										maxLines = 1,
										softWrap = false,
										overflow = TextOverflow.Clip,
										modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
									)
								}
							}
						}
					}
					Spacer(Modifier.height(8.dp))
					Text(
						text = formatShortBarDate(day.date, today),
						style = MaterialTheme.typography.labelSmall.copy(
							fontSize = if (denseBars) 10.sp else 11.sp,
							letterSpacing = if (denseBars) (-0.3).sp else 0.sp,
						),
						color = labelInk,
						maxLines = 1,
						softWrap = false,
						overflow = TextOverflow.Clip,
						modifier = Modifier
							.background(labelBg, CircleShape)
							.padding(horizontal = if (denseBars) 4.dp else 6.dp, vertical = 2.dp),
					)
				}
			}
		}

		Spacer(Modifier.height(8.dp))
		Text(
			text = if (usePagesMetric) "pages read per active day" else "minutes read per active day",
			style = MaterialTheme.typography.labelSmall,
			color = cs.onSurfaceVariant,
		)
	}
}

internal fun formatCompactCount(value: Int): String = when {
	value >= 1_000_000 -> {
		val formatted = String.format(Locale.US, "%.1f", value / 1_000_000f)
		if (formatted.endsWith(".0")) "${formatted.dropLast(2)}M" else "${formatted}M"
	}

	value >= 10_000 -> "${value / 1_000}k"
	value >= 1_000 -> {
		val formatted = String.format(Locale.US, "%.1f", value / 1_000f)
		if (formatted.endsWith(".0")) "${formatted.dropLast(2)}k" else "${formatted}k"
	}

	else -> value.toString()
}

private fun formatShortBarDate(date: LocalDate, today: LocalDate): String = when (date) {
	today -> "Today"
	else -> date.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
}

private fun formatDateRange(first: LocalDate?, last: LocalDate?): String? {
	if (first == null) return null
	val nowYear = LocalDate.now().year
	val fmt = if (first.year == nowYear && (last == null || last.year == nowYear)) {
		DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
	} else {
		DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
	}
	return if (last == null || first == last) {
		first.format(fmt)
	} else {
		"${first.format(fmt)} – ${last.format(fmt)}"
	}
}

private fun buildDayBreakdown(day: MangaDayStat, today: LocalDate): String {
	val dateText = when (day.date) {
		today -> "Today"
		today.minusDays(1) -> "Yesterday"
		else -> {
			val pattern = if (day.date.year == today.year) "d MMM" else "d MMM yyyy"
			day.date.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
		}
	}
	val parts = buildList {
		add(dateText)
		if (day.pages > 0) {
			add("${formatCount(day.pages)} pages")
		}
		if (day.durationMs > 0L) {
			val time = if (day.durationMs < 60_000L) "< 1m" else formatDuration(day.minutes)
			add(time)
		}
	}
	return parts.joinToString(" · ")
}
