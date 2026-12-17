package org.koitharu.kotatsu.stats.ui.compose

import org.koitharu.kotatsu.wrap.domain.WrapAvailability
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import org.koitharu.kotatsu.wrap.ui.common.rememberCover
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.random.Random

// region UI state

/**
 * The period the screen covers. [days] and [fromMillis] use the same cut-off as
 * StatsRepository.getReadingStats (stats.started_at >= now - days), so a ViewModel can pass
 * `range.fromMillis()` straight to StatsDao.getDurationStats. StatsPeriod has no YEAR yet: wiring
 * this screen means adding one there (365 days) or querying by [fromMillis] directly.
 */
enum class StatsRange(
	@StringRes val titleResId: Int,
	val days: Int,
) {

	DAY(R.string.day, 1),
	WEEK(R.string.week, 7),
	MONTH(R.string.month, 30),
	YEAR(R.string.year, 365),
	ALL(R.string.all_time, Int.MAX_VALUE),
	;

	fun fromMillis(
		now: Long = System.currentTimeMillis(),
		zone: ZoneId = ZoneId.systemDefault(),
	): Long = when (this) {
		DAY -> Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
		ALL -> 0L
		else -> now - TimeUnit.DAYS.toMillis(days.toLong())
	}

	/** What the trend compares against; null for ALL, which has nothing before it. */
	val comparisonLabel: String?
		get() = when (this) {
			DAY -> "vs yesterday"
			WEEK -> "vs last week"
			MONTH -> "vs last month"
			YEAR -> "vs last year"
			ALL -> null
		}

	/** Headline for the period, e.g. "This month". */
	val headline: String
		get() = when (this) {
			DAY -> "Today"
			WEEK -> "This week"
			MONTH -> "This month"
			YEAR -> "This year"
			ALL -> "All time"
		}
}

/** One favourite category to filter by: FavouriteCategory.id / title, and whether it is in the filter set. */
@Immutable
data class CategoryChip(
	val id: Long,
	val title: String,
	val isSelected: Boolean,
)

/** One calendar day: stats rows grouped by the local date of started_at (SUM(duration), SUM(pages)). */
@Immutable
data class DayActivity(
	val date: LocalDate,
	val minutes: Int,
	val pages: Int,
)

/**
 * One series in the ranking: a StatsDao.getDurationStats row (manga + SUM(duration)) with the pages
 * from stats and the reading progress from history.percent.
 */
@Immutable
data class TopSeriesItem(
	val mangaId: Long,
	val title: String,
	val source: String,
	/** MangaEntity.coverUrl; null or unloadable falls back to the illustrated cover. */
	val coverUrl: String?,
	val minutes: Int,
	val pagesRead: Int,
	val chaptersRead: Int,
	/** history.percent, 0..1. */
	val progress: Float,
	val isFinished: Boolean = false,
	val mangaSource: MangaSource? = null,
	val fallbackCoverUrl: String? = null,
)

/** Reading time per genre (manga tags), largest first. */
@Immutable
data class GenreShare(
	val name: String,
	val minutes: Int,
)

/**
 * Everything the statistics screen shows for one [range] and category filter. All durations are
 * minutes; StatsEntity.duration is milliseconds, so divide by 60 000 when mapping.
 */
@Immutable
data class StatsUiState(
	val range: StatsRange,
	val today: LocalDate,
	/** Days the range spans (7, 30, 365, or days since the first stats row for ALL), for daily averages. */
	val spanDays: Int,
	val categories: List<CategoryChip>,
	val totalMinutes: Int,
	/** The same-length period just before this one; null when there is none (ALL). */
	val previousMinutes: Int?,
	val pagesRead: Int,
	val chaptersRead: Int,
	val seriesCount: Int,
	val sessions: Int,
	val currentStreak: Int,
	val longestStreak: Int,
	/** The last 84 days (12 weeks), oldest first, ending [today]. */
	val days: List<DayActivity>,
	/** 24 entries: minutes read starting in each local hour. */
	val hourlyMinutes: List<Int>,
	/** Most read first. */
	val topSeries: List<TopSeriesItem>,
	/** Everything outside [topSeries], like StatsRepository's "Other manga" record. */
	val otherMinutes: Int,
	val genres: List<GenreShare>,
	val wrapYear: Int,
	val isWrapEligible: Boolean = false,
	val isLoading: Boolean = false,
) {

	val isEmpty: Boolean
		get() = totalMinutes <= 0

	val showWrapBanner: Boolean
		get() = WrapAvailability.isAvailable(today) && isWrapEligible

	val trendPercent: Int?
		get() = previousMinutes?.takeIf { it > 0 }?.let { ((totalMinutes - it) * 100f / it).roundToInt() }

	val dailyAverageMinutes: Int
		get() = if (spanDays <= 0) 0 else (totalMinutes.toFloat() / spanDays).roundToInt()

	val minutesPerSession: Int
		get() = if (sessions <= 0) 0 else (totalMinutes.toFloat() / sessions).roundToInt()

	val lastSevenDays: List<DayActivity>
		get() = days.takeLast(7)

	val peakHour: Int
		get() = hourlyMinutes.indices.maxByOrNull { hourlyMinutes[it] } ?: 0

	val activeDays: Int
		get() = days.count { it.minutes > 0 }

	val isUnfiltered: Boolean
		get() = categories.none { it.isSelected }
}

// endregion

// region Formatting

/** "42m", "9h", "9h 40m". */
internal fun formatDuration(minutes: Int): String {
	val h = minutes / 60
	val m = minutes % 60
	return when {
		h == 0 -> "${m}m"
		m == 0 -> "${h}h"
		else -> "${h}h ${m}m"
	}
}

/** Grouped by the user's locale: "5,912" / "5 912". */
internal fun formatCount(value: Int): String = NumberFormat.getIntegerInstance().format(value)

/**
 * Exact grouped count below 10,000, then compact `k` / `M` / `B` suffixes (`12.4k`, `143k`, `1.2M`,
 * `2.1B`) so large totals never clip or lose a digit inside stat tiles.
 */
internal fun formatShortCount(value: Int, locale: Locale = Locale.getDefault()): String {
	if (value < 0) return "-${formatShortCount(if (value == Int.MIN_VALUE) Int.MAX_VALUE else -value, locale)}"
	if (value < 10_000) return NumberFormat.getIntegerInstance(locale).format(value)
	if (value < 999_500) {
		val k = value / 1_000.0
		return formatScaled(k, "k", showDecimal = value < 99_950)
	}
	if (value < 999_500_000) {
		val m = value / 1_000_000.0
		return formatScaled(m, "M", showDecimal = value < 99_950_000)
	}
	val b = value / 1_000_000_000.0
	return formatScaled(b, "B", showDecimal = true)
}

private fun formatScaled(scaled: Double, suffix: String, showDecimal: Boolean): String {
	if (!showDecimal) {
		return "${scaled.roundToInt()}$suffix"
	}
	val formatted = String.format(Locale.US, "%.1f", scaled)
	return if (formatted.endsWith(".0")) {
		"${formatted.dropLast(2)}$suffix"
	} else {
		"$formatted$suffix"
	}
}

internal fun formatHour(hour: Int): String = String.format(Locale.ROOT, "%02d:00", hour)

internal fun formatPercent(fraction: Float): String = "${(fraction * 100f).roundToInt()}%"

/** "+18% vs last week", or the span for ALL. */
internal fun StatsUiState.trendText(): String {
	val trend = trendPercent
	val label = range.comparisonLabel
	return when {
		trend != null && label != null -> {
			val sign = if (trend >= 0) "+" else "−"
			"$sign${kotlin.math.abs(trend)}% $label"
		}

		range == StatsRange.DAY -> range.headline
		spanDays == 1 -> "1 day tracked"
		else -> "${formatCount(spanDays)} days tracked"
	}
}

/** The reader type named after the peak hour. */
internal fun readerChronotype(hour: Int): String = when (hour) {
	in 5..10 -> "Early bird"
	in 11..16 -> "Daytime reader"
	in 17..21 -> "Evening reader"
	else -> "Night owl"
}

internal fun initialsOf(title: String): String = title
	.split(' ', ':', '-', '\'', '’')
	.filter { it.isNotEmpty() && it.first().isLetterOrDigit() }
	.take(2)
	.joinToString("") { it.first().uppercaseChar().toString() }
	.ifEmpty { "?" }

// endregion

// region Colour

/** Series colours by rank: the Wrap's hand-picked families, so the screen and the Wrap feel like one app. */
private val SeriesHues = listOf(
	WrapHue.COBALT,
	WrapHue.CORAL,
	WrapHue.EMERALD,
	WrapHue.MARIGOLD,
	WrapHue.VIOLET,
	WrapHue.TEAL,
	WrapHue.BERRY,
	WrapHue.TANGERINE,
)

/** Genre colours, in a different order so a genre rarely shares a colour with the series beside it. */
private val GenreHues = listOf(
	WrapHue.VIOLET,
	WrapHue.TEAL,
	WrapHue.MARIGOLD,
	WrapHue.BERRY,
	WrapHue.EMERALD,
	WrapHue.COBALT,
	WrapHue.TANGERINE,
	WrapHue.CORAL,
)

internal fun seriesHue(index: Int): WrapHue = SeriesHues[index.mod(SeriesHues.size)]

internal fun genreHue(index: Int): WrapHue = GenreHues[index.mod(GenreHues.size)]

/**
 * A family's tones for one theme:
 * - [container]/[onContainer]: big vivid tiles (vivid in light mode, deep in dark);
 * - [mark]/[onMark]: chart marks on the app surface (vivid on light, pastel on dark);
 * - [soft]/[onSoft]: pills, tracks and legend chips.
 */
@Immutable
internal data class HueTones(
	val container: Color,
	val onContainer: Color,
	val mark: Color,
	val onMark: Color,
	val soft: Color,
	val onSoft: Color,
)

internal fun WrapHue.tones(dark: Boolean): HueTones = HueTones(
	container = Color(surface(dark)),
	onContainer = Color(onSurface(dark)),
	mark = Color(if (dark) pastel else vivid),
	onMark = Color(if (dark) onPastel else onVivid),
	soft = Color(if (dark) deep else pastel),
	onSoft = Color(if (dark) onDeep else onPastel),
)

/** Dark by the actual surface rather than the system flag, so AMOLED and forced themes are right too. */
@Composable
@ReadOnlyComposable
internal fun isDarkSurface(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

// endregion

// region Covers

private val CoverMotifs: List<Shape>
	get() = listOf(
		ExpressiveShapes.Flower,
		ExpressiveShapes.Clover4,
		ExpressiveShapes.Cookie9,
		ExpressiveShapes.SoftBurst,
		ExpressiveShapes.Sunny,
		ExpressiveShapes.PuffyDiamond,
		ExpressiveShapes.Pentagon,
	)

/**
 * A series cover. The real cover comes through the Wrap's cover loader (the app's Coil
 * ImageLoader, its disk cache and proxy) when a [coverUrl] is given and a loader is provided;
 * until then, and offline, in previews or for local files without art, an illustrated cover in
 * the series' colour family holds the place, so there is never a blank grey box.
 */
@Composable
internal fun StatsCover(
	title: String,
	coverUrl: String?,
	hue: WrapHue,
	modifier: Modifier = Modifier,
	shape: Shape = RoundedCornerShape(12.dp),
	caption: String? = null,
	source: MangaSource? = null,
	fallbackCoverUrl: String? = null,
	manga: Manga? = null,
) {
	val cover by rememberCover(coverUrl, source, fallbackCoverUrl, manga)
	val shown by animateFloatAsState(
		targetValue = if (cover != null) 1f else 0f,
		animationSpec = tween(durationMillis = 450),
		label = "cover",
	)
	Box(modifier.clip(shape)) {
		if (shown < 1f) {
			IllustratedCover(title = title, caption = caption, hue = hue, modifier = Modifier.matchParentSize())
		}
		cover?.let {
			Image(
				bitmap = it,
				contentDescription = title,
				contentScale = ContentScale.Crop,
				filterQuality = FilterQuality.High,
				modifier = Modifier
					.matchParentSize()
					.graphicsLayer { alpha = shown },
			)
		}
	}
}

/**
 * A book-like cover drawn from the title: the family's vivid tone deepening downwards, an
 * expressive motif bleeding off the top corner, a spine with a highlight, the source as a small
 * running head and the title set bold at the foot. Thumbnails under 72dp show initials instead.
 */
@Composable
private fun IllustratedCover(title: String, caption: String?, hue: WrapHue, modifier: Modifier) {
	val vivid = Color(hue.vivid)
	val deep = Color(hue.deep)
	val ink = Color(hue.onVivid)
	val partner = Color(hue.partners.first.pastel)
	val seed = title.hashCode()
	val motifs = CoverMotifs
	val motif = motifs[seed.mod(motifs.size)]
	BoxWithConstraints(
		modifier.background(Brush.verticalGradient(listOf(vivid, lerp(vivid, deep, 0.5f)))),
	) {
		val w = maxWidth
		val h = maxHeight
		val spine = maxOf(w * 0.07f, 3.dp)
		Box(
			Modifier
				.offset(x = w * 0.42f, y = -(w * 0.22f))
				.size(w * 0.9f)
				.graphicsLayer { rotationZ = seed.mod(72).toFloat() }
				.background(Color(hue.pastel).copy(alpha = 0.5f), motif),
		)
		Box(
			Modifier
				.offset(x = -(w * 0.2f), y = h * 0.5f)
				.size(w * 0.6f)
				.background(partner.copy(alpha = 0.34f), ExpressiveShapes.Cookie9),
		)
		Box(
			Modifier
				.fillMaxHeight()
				.width(spine)
				.background(deep.copy(alpha = 0.55f)),
		)
		Box(
			Modifier
				.offset(x = spine)
				.fillMaxHeight()
				.width(1.dp)
				.background(Color.White.copy(alpha = 0.3f)),
		)
		if (w < 72.dp) {
			Text(
				text = initialsOf(title),
				style = MaterialTheme.typography.titleMedium.copy(
					fontSize = (w.value * 0.34f).coerceIn(11f, 22f).sp,
					fontWeight = FontWeight.Bold,
				),
				color = ink,
				maxLines = 1,
				modifier = Modifier
					.align(Alignment.Center)
					.padding(start = spine),
			)
		} else {
			val titleSize = (w.value * 0.12f).coerceIn(10f, 22f)
			Column(
				Modifier
					.fillMaxSize()
					.padding(start = spine + w * 0.09f, end = w * 0.08f, top = w * 0.09f, bottom = w * 0.1f),
			) {
				if (caption != null) {
					Text(
						text = caption.uppercase(),
						style = MaterialTheme.typography.labelSmall.copy(
							fontSize = (w.value * 0.062f).coerceIn(7f, 11f).sp,
							letterSpacing = 1.sp,
						),
						color = ink.copy(alpha = 0.85f),
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}
				Spacer(Modifier.weight(1f))
				Box(
					Modifier
						.width(w * 0.22f)
						.height(2.dp)
						.background(ink.copy(alpha = 0.6f), CircleShape),
				)
				Spacer(Modifier.height(6.dp))
				Text(
					text = title,
					style = MaterialTheme.typography.titleMedium.copy(
						fontSize = titleSize.sp,
						lineHeight = (titleSize * 1.1f).sp,
						fontWeight = FontWeight.Bold,
						letterSpacing = (-0.2).sp,
					),
					color = ink,
					maxLines = 4,
					overflow = TextOverflow.Ellipsis,
				)
			}
		}
	}
}

/** Shown in place of the charts when the period has no reading in it. */
@Composable
internal fun StatsEmptyCard(modifier: Modifier = Modifier) {
	val cs = MaterialTheme.colorScheme
	Column(
		modifier
			.fillMaxWidth()
			.background(cs.surfaceContainerLow, RoundedCornerShape(32.dp))
			.padding(28.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		Box(
			Modifier
				.size(72.dp)
				.background(cs.primaryContainer, ExpressiveShapes.Cookie9),
			contentAlignment = Alignment.Center,
		) {
			Icon(
				painter = painterResource(R.drawable.ic_history),
				contentDescription = null,
				tint = cs.onPrimaryContainer,
				modifier = Modifier.size(32.dp),
			)
		}
		Spacer(Modifier.height(16.dp))
		Text(
			text = stringResource(R.string.text_empty_holder_primary),
			style = MaterialTheme.typography.titleMedium,
			color = cs.onSurface,
			textAlign = TextAlign.Center,
		)
		Spacer(Modifier.height(4.dp))
		Text(
			text = stringResource(R.string.empty_stats_text),
			style = MaterialTheme.typography.bodyMedium,
			color = cs.onSurfaceVariant,
			textAlign = TextAlign.Center,
		)
	}
}

// endregion

// region Sample data

private class SampleSeries(
	val id: Long,
	val title: String,
	val source: String,
	val coverUrl: String?,
	val progress: Float,
	val isFinished: Boolean,
	val pagesPerMinute: Float,
	val minutesPerChapter: Float,
)

private class RangeFacts(
	val total: Int,
	val previous: Int?,
	val pages: Int,
	val chapters: Int,
	val series: Int,
	val sessions: Int,
	val span: Int,
	/** Minutes per sample series, in [sampleSeries] order. */
	val seriesMinutes: IntArray,
	/** Shares for [sampleGenres], same order. */
	val genreShares: FloatArray,
)

/** AniList's public cover CDN, the same the Wrap sample uses; the rest draw illustrated covers. */
private fun anilist(file: String) = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/$file"

private val sampleSeries = listOf(
	SampleSeries(101, "Omniscient Reader's Viewpoint", "MangaDex", anilist("bx119257-Pi21aq3ey9GG.jpg"), 0.78f, false, 3.1f, 8.5f),
	SampleSeries(102, "Frieren: Beyond Journey's End", "MangaDex", anilist("bx118586-CXKgWikBFQgS.jpg"), 0.62f, false, 2.4f, 14f),
	SampleSeries(103, "Vagabond", "MangaDex", null, 0.44f, false, 2.0f, 13f),
	SampleSeries(104, "Dandadan", "MangaDex", anilist("bx132029-prGF4gePdSKv.jpg"), 0.91f, false, 2.6f, 12.5f),
	SampleSeries(105, "Dungeon Meshi", "Comick", null, 1f, true, 2.2f, 13.5f),
	SampleSeries(106, "Atomic Habits", "Local EPUB", null, 0.57f, false, 0.9f, 16f),
)

private val sampleGenres = listOf("Action", "Fantasy", "Drama", "Comedy", "Non-fiction")

private fun facts(range: StatsRange): RangeFacts = when (range) {
	StatsRange.DAY -> RangeFacts(
		total = 41, previous = 86, pages = 98, chapters = 7, series = 2, sessions = 2, span = 1,
		seriesMinutes = intArrayOf(24, 17, 0, 0, 0, 0),
		genreShares = floatArrayOf(0.45f, 0.35f, 0.05f, 0.15f, 0.0f),
	)

	StatsRange.WEEK -> RangeFacts(
		total = 580, previous = 492, pages = 1_284, chapters = 96, series = 7, sessions = 21, span = 7,
		seriesMinutes = intArrayOf(168, 96, 38, 112, 74, 52),
		genreShares = floatArrayOf(0.34f, 0.26f, 0.09f, 0.22f, 0.09f),
	)

	StatsRange.MONTH -> RangeFacts(
		total = 2_460, previous = 2_130, pages = 5_912, chapters = 418, series = 14, sessions = 88, span = 30,
		seriesMinutes = intArrayOf(612, 438, 254, 351, 296, 142),
		genreShares = floatArrayOf(0.33f, 0.30f, 0.16f, 0.14f, 0.07f),
	)

	StatsRange.YEAR -> RangeFacts(
		total = 13_960, previous = 11_020, pages = 61_930, chapters = 3_412, series = 47, sessions = 612, span = 365,
		seriesMinutes = intArrayOf(3_120, 2_210, 1_680, 1_290, 1_540, 610),
		genreShares = floatArrayOf(0.31f, 0.29f, 0.21f, 0.12f, 0.07f),
	)

	StatsRange.ALL -> RangeFacts(
		total = 31_480, previous = null, pages = 142_806, chapters = 8_975, series = 112, sessions = 1_540, span = 1_012,
		seriesMinutes = intArrayOf(5_840, 3_650, 4_920, 2_480, 3_110, 980),
		genreShares = floatArrayOf(0.30f, 0.27f, 0.25f, 0.11f, 0.07f),
	)
}

/** A night-owl day: a lunch bump, then rising through the evening to a 22:00 peak. */
private val sampleHourWeights = listOf(
	210, 120, 60, 20, 5, 5, 30, 110, 150, 90, 70, 80,
	210, 160, 90, 100, 140, 190, 260, 330, 420, 560, 690, 520,
)

/**
 * Hand-made, deterministic data for previews and screenshots: a webtoon-heavy night reader on
 * Thursday 10 December 2026, twelve days into a streak. Week and month totals match the daily
 * series exactly; each range has its own totals, ranking and genre mix.
 */
fun sampleStatsUiState(range: StatsRange = StatsRange.MONTH): StatsUiState {
	val today = LocalDate.of(2026, 12, 10)
	val f = facts(range)
	val top = sampleSeries.mapIndexedNotNull { i, s ->
		val minutes = f.seriesMinutes[i]
		if (minutes <= 0) return@mapIndexedNotNull null
		TopSeriesItem(
			mangaId = s.id,
			title = s.title,
			source = s.source,
			coverUrl = s.coverUrl,
			minutes = minutes,
			pagesRead = (minutes * s.pagesPerMinute).roundToInt(),
			chaptersRead = (minutes / s.minutesPerChapter).roundToInt().coerceAtLeast(1),
			progress = s.progress,
			isFinished = s.isFinished,
		)
	}.sortedByDescending { it.minutes }
	val genres = sampleGenres.mapIndexed { i, name ->
		GenreShare(name, (f.total * f.genreShares[i]).roundToInt())
	}.sortedByDescending { it.minutes }
	return StatsUiState(
		range = range,
		today = today,
		spanDays = f.span,
		categories = listOf(
			CategoryChip(1, "Reading", false),
			CategoryChip(2, "Webtoons", false),
			CategoryChip(3, "Favourites", false),
			CategoryChip(4, "Plan to read", false),
			CategoryChip(5, "Completed", false),
		),
		totalMinutes = f.total,
		previousMinutes = f.previous,
		pagesRead = f.pages,
		chaptersRead = f.chapters,
		seriesCount = f.series,
		sessions = f.sessions,
		currentStreak = 12,
		longestStreak = 41,
		days = sampleDays(today),
		hourlyMinutes = spread(f.total, sampleHourWeights),
		topSeries = top,
		otherMinutes = f.total - top.sumOf { it.minutes },
		genres = genres,
		wrapYear = today.year,
	)
}

/**
 * 84 days ending [today]: the last week is fixed (580 minutes, peak on Sunday), the 23 days before
 * it hold the rest of the month's 2 460, and a rest day 13 days back starts the 12-day streak.
 */
private fun sampleDays(today: LocalDate): List<DayActivity> {
	val count = 84
	val random = Random(84)
	val lastWeek = intArrayOf(64, 118, 142, 71, 58, 86, 41)
	val weights = List(count) { i ->
		when {
			i >= count - 7 -> 0
			i == count - 13 -> 0
			i > count - 13 -> 40 + random.nextInt(60)
			i % 9 == 3 || random.nextFloat() < 0.18f -> 0
			else -> 15 + random.nextInt(95)
		}
	}
	val minutes = IntArray(count)
	val monthStart = count - 30
	val weekStart = count - 7
	spread(3_920, weights.subList(0, monthStart)).forEachIndexed { i, m -> minutes[i] = m }
	spread(1_880, weights.subList(monthStart, weekStart)).forEachIndexed { i, m -> minutes[monthStart + i] = m }
	lastWeek.copyInto(minutes, weekStart)
	return List(count) { i ->
		DayActivity(
			date = today.minusDays((count - 1 - i).toLong()),
			minutes = minutes[i],
			pages = (minutes[i] * 2.4f).roundToInt(),
		)
	}
}

/** Splits [total] in proportion to [weights], the rounding remainder going to the largest. */
private fun spread(total: Int, weights: List<Int>): List<Int> {
	val sum = weights.sum().coerceAtLeast(1).toDouble()
	val parts = weights.map { (total * it / sum).toInt() }.toMutableList()
	val largest = weights.indices.maxByOrNull { weights[it] } ?: return parts
	parts[largest] += total - parts.sum()
	return parts
}

// endregion
