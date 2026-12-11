package org.koitharu.kotatsu.scrobbling.common.ui.backfill

import android.content.Context
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerTitleMatcher
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillViewModel.AutoMatchRowUi
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillViewModel.ManualItemStatus
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillViewModel.ManualItemUi
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillViewModel.Phase
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillViewModel.RowStatus
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillViewModel.UiState
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import org.koitharu.kotatsu.wrap.ui.common.rememberCover
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/**
 * Two-step library backfill:
 * Step 1 — Review & link confident auto-matched titles in bulk.
 * Step 2 — Step through remaining titles one by one with ranked most-probable tracker candidates + live search.
 */
@AndroidEntryPoint
class TrackerBackfillActivity : AppCompatActivity() {

	private val viewModel: TrackerBackfillViewModel by viewModels()

	@Inject
	lateinit var imageLoader: ImageLoader

	override fun attachBaseContext(newBase: Context) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(newBase.applicationContext).settings
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			AppCompatDelegate.setApplicationLocales(settings.appLocales)
		}
		super.attachBaseContext(newBase)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(applicationContext).settings
		setTheme(settings.colorScheme.styleResId)
		if (settings.isAmoledTheme) {
			setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
		}
		enableEdgeToEdge(
			statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
			navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
		)
		super.onCreate(savedInstanceState)

		setContent {
			val state by viewModel.uiState.collectAsState()
			val covers = remember(imageLoader) { WrapCovers(applicationContext, imageLoader) }
			CompositionLocalProvider(LocalWrapCovers provides covers) {
				WrapTheme {
					TrackerScreenSurface {
						TrackerBackfillScreen(
							state = state,
							onBack = { finish() },
							onRescan = viewModel::rescan,
							onStopScanAndProceed = viewModel::stopScanAndProceed,
							onToggleAutoRow = viewModel::toggleAutoRowSelected,
							onToggleAllAuto = viewModel::toggleAllAutoSelected,
							onLinkSelectedAuto = viewModel::linkSelectedAuto,
							onProceedToManual = viewModel::proceedToManualStep,
							onLinkCurrentManual = viewModel::linkCurrentManual,
							onSkipCurrentManual = viewModel::skipCurrentManual,
							onPreviousManual = viewModel::previousManual,
							onFinishManual = viewModel::finishManual,
							searchTrackerRanked = viewModel::searchTrackerRanked,
							onDone = { finish() },
						)
					}
				}
			}
		}
	}

	companion object {

		fun newIntent(context: Context, service: ScrobblerService? = null): Intent =
			Intent(context, TrackerBackfillActivity::class.java).apply {
				if (service != null) {
					putExtra(AppRouter.KEY_ID, service.id)
				}
			}
	}
}

// region Screen

@Composable
private fun TrackerBackfillScreen(
	state: UiState,
	onBack: () -> Unit,
	onRescan: () -> Unit,
	onStopScanAndProceed: () -> Unit,
	onToggleAutoRow: (ScrobblerService, Long) -> Unit,
	onToggleAllAuto: () -> Unit,
	onLinkSelectedAuto: () -> Unit,
	onProceedToManual: () -> Unit,
	onLinkCurrentManual: (ScrobblerManga) -> Unit,
	onSkipCurrentManual: (Boolean) -> Unit,
	onPreviousManual: () -> Unit,
	onFinishManual: () -> Unit,
	searchTrackerRanked: suspend (ScrobblerService, String, Manga) -> List<TrackerTitleMatcher.ScoredCandidate>,
	onDone: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val phase = state.phase
	val isBusy = phase == Phase.APPLYING_AUTO || state.isLinkingManual

	Column(
		Modifier
			.fillMaxSize()
			.background(cs.background)
			.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
	) {
		TrackerTopBar(title = stringResource(R.string.tracker_backfill), onBack = onBack) {
			if (phase != Phase.NO_TRACKER) {
				IconButton(onClick = onRescan, enabled = !isBusy) {
					Icon(Icons.Rounded.Refresh, contentDescription = TrackerUiText.RESCAN)
				}
			}
		}
		if (state.connectedServices.isNotEmpty()) {
			UnifiedConnectedTrackersStrip(
				services = state.connectedServices,
				progress = state.serviceProgress,
				isScanning = phase == Phase.SCANNING,
			)
		}
		if (phase != Phase.NO_TRACKER && phase != Phase.DONE) {
			BackfillStepBar(
				phase = phase,
				autoCount = state.autoRows.size,
				manualCount = state.manualQueue.size,
			)
		}

		when (phase) {
			Phase.NO_TRACKER -> {
				TrackerEmptyState(
					title = stringResource(R.string.tracker_no_connected_title),
					summary = stringResource(R.string.tracker_no_connected_summary),
					modifier = Modifier.weight(1f),
				)
			}

			Phase.SCANNING -> {
				ScanningStepContent(
					state = state,
					onStopAndProceed = onStopScanAndProceed,
					modifier = Modifier.weight(1f),
				)
			}

			Phase.APPLYING_AUTO -> {
				Box(
					modifier = Modifier
						.weight(1f)
						.fillMaxWidth()
						.padding(top = 16.dp),
				) {
					TrackerProgressCard(
						label = TrackerUiText.linking(state.applyCompleted, state.applyTotal),
						completed = state.applyCompleted,
						total = state.applyTotal,
					)
				}
			}

			Phase.STEP_AUTO -> {
				AutoMatchStepContent(
					state = state,
					onToggleRow = onToggleAutoRow,
					onToggleAll = onToggleAllAuto,
					onLinkSelected = onLinkSelectedAuto,
					onProceedToManual = onProceedToManual,
					onDone = onDone,
					modifier = Modifier.weight(1f),
				)
			}

			Phase.STEP_MANUAL -> {
				ManualReviewStepContent(
					state = state,
					onLinkCandidate = onLinkCurrentManual,
					onSkip = onSkipCurrentManual,
					onPrevious = onPreviousManual,
					onFinish = onFinishManual,
					searchTrackerRanked = searchTrackerRanked,
					modifier = Modifier.weight(1f),
				)
			}

			Phase.DONE -> {
				DoneStepContent(
					state = state,
					onDone = onDone,
					modifier = Modifier.weight(1f),
				)
			}
		}
	}
}

@Composable
private fun UnifiedConnectedTrackersStrip(
	services: List<ScrobblerService>,
	progress: Map<ScrobblerService, TrackerBackfillViewModel.ServiceScanProgress>,
	isScanning: Boolean,
) {
	val cs = MaterialTheme.colorScheme
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.horizontalScroll(rememberScrollState())
			.padding(horizontal = 16.dp, vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		services.forEach { svc ->
			val p = progress[svc]
			val isDone = isScanning && p != null && p.isDone
			Surface(
				color = if (isDone) trackerAccent(WrapHue.EMERALD).copy(alpha = 0.14f) else cs.surfaceContainerHigh,
				contentColor = if (isDone) trackerAccent(WrapHue.EMERALD) else cs.onSurfaceVariant,
				shape = CircleShape,
			) {
				Row(
					modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(6.dp),
				) {
					Icon(
						painter = painterResource(svc.iconResId),
						contentDescription = null,
						tint = Color.Unspecified,
						modifier = Modifier.size(15.dp),
					)
					Text(
						text = stringResource(svc.titleResId),
						style = MaterialTheme.typography.labelMedium,
						maxLines = 1,
					)
					if (isScanning && p != null && p.total > 0) {
						if (p.isDone) {
							Icon(
								Icons.Rounded.CheckCircle,
								contentDescription = null,
								modifier = Modifier.size(14.dp),
							)
						} else {
							Text(
								text = "${p.completed}/${p.total}",
								style = MaterialTheme.typography.labelSmall,
								color = cs.primary,
							)
						}
					}
				}
			}
		}
	}
}

@Composable
private fun BackfillStepBar(
	phase: Phase,
	autoCount: Int,
	manualCount: Int,
) {
	val step1Active = phase == Phase.SCANNING || phase == Phase.STEP_AUTO || phase == Phase.APPLYING_AUTO
	val step1Done = phase == Phase.STEP_MANUAL
	val step2Active = phase == Phase.STEP_MANUAL
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = 16.dp, vertical = 6.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(8.dp),
	) {
		StepPill(
			number = "1",
			label = if (autoCount > 0) "Auto-match ($autoCount)" else "Auto-match",
			active = step1Active,
			done = step1Done,
			modifier = Modifier.weight(1f),
		)
		Icon(
			Icons.AutoMirrored.Rounded.KeyboardArrowRight,
			contentDescription = null,
			tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
			modifier = Modifier.size(18.dp),
		)
		StepPill(
			number = "2",
			label = if (manualCount > 0) "Pick one by one ($manualCount)" else "Pick one by one",
			active = step2Active,
			done = false,
			modifier = Modifier.weight(1f),
		)
	}
}

@Composable
private fun StepPill(
	number: String,
	label: String,
	active: Boolean,
	done: Boolean,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val container = when {
		done -> trackerAccent(WrapHue.EMERALD).copy(alpha = 0.14f)
		active -> cs.primaryContainer
		else -> cs.surfaceContainerHigh
	}
	val content = when {
		done -> trackerAccent(WrapHue.EMERALD)
		active -> cs.onPrimaryContainer
		else -> cs.onSurfaceVariant
	}
	Surface(
		color = container,
		contentColor = content,
		shape = CircleShape,
		modifier = modifier,
	) {
		Row(
			modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.Center,
		) {
			if (done) {
				Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(15.dp))
			} else {
				Text(number, style = MaterialTheme.typography.labelMedium)
			}
			Spacer(Modifier.width(6.dp))
			Text(
				text = label,
				style = MaterialTheme.typography.labelMedium,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
	}
}

@Composable
private fun ScanningStepContent(
	state: UiState,
	onStopAndProceed: () -> Unit,
	modifier: Modifier = Modifier,
) {
	Column(
		modifier = modifier
			.fillMaxWidth()
			.padding(top = 8.dp),
		verticalArrangement = Arrangement.spacedBy(12.dp),
	) {
		TrackerProgressCard(
			label = TrackerUiText.scanning(state.scanCompleted, state.scanTotal),
			completed = state.scanCompleted,
			total = state.scanTotal,
		)
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.padding(horizontal = 16.dp),
			horizontalArrangement = Arrangement.spacedBy(10.dp),
		) {
			TrackerHuePill(
				text = "Auto-matched · ${state.autoRows.size}",
				hue = WrapHue.EMERALD,
				icon = Icons.Rounded.CheckCircle,
			)
			TrackerHuePill(
				text = "Manual · ${state.manualQueue.size}",
				hue = WrapHue.MARIGOLD,
				icon = Icons.Rounded.Info,
			)
		}
		if (state.scanCompleted >= 1) {
			FilledTonalButton(
				onClick = onStopAndProceed,
				shape = CircleShape,
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp)
					.heightIn(min = 48.dp),
			) {
				Text(
					text = "Stop & review ${state.scanCompleted} scanned now",
					style = MaterialTheme.typography.labelLarge,
				)
			}
		}
	}
}

@Composable
private fun AutoMatchStepContent(
	state: UiState,
	onToggleRow: (ScrobblerService, Long) -> Unit,
	onToggleAll: () -> Unit,
	onLinkSelected: () -> Unit,
	onProceedToManual: () -> Unit,
	onDone: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val autoRows = state.autoRows
	val manualCount = state.manualQueue.size
	val nothingLeft = autoRows.isEmpty() && manualCount == 0

	Column(modifier = modifier.fillMaxWidth()) {
		LazyColumn(
			modifier = Modifier.weight(1f),
			contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
			verticalArrangement = Arrangement.spacedBy(10.dp),
		) {
			if (nothingLeft) {
				item(key = "empty") {
					TrackerEmptyCard(
						title = TrackerUiText.ALL_LINKED_TITLE,
						summary = TrackerUiText.ALL_LINKED_SUMMARY,
						icon = Icons.Rounded.CheckCircle,
					)
				}
			} else {
				item(key = "header-auto") {
					Row(
						modifier = Modifier.fillMaxWidth(),
						verticalAlignment = Alignment.CenterVertically,
					) {
						Box(Modifier.weight(1f)) {
							TrackerSectionHeader(
								title = TrackerUiText.AUTO_MATCHED,
								count = autoRows.size,
								icon = Icons.Rounded.CheckCircle,
								hue = WrapHue.EMERALD,
							)
						}
						if (autoRows.isNotEmpty()) {
							TextButton(onClick = onToggleAll) {
								Text(if (state.allAutoSelected) "Clear" else "Select all")
							}
						}
					}
				}
				if (manualCount > 0) {
					item(key = "next-step-hint") {
						Text(
							text = "$manualCount remaining titles will be picked one by one in Step 2.",
							style = MaterialTheme.typography.bodySmall,
							color = cs.onSurfaceVariant,
							modifier = Modifier.padding(horizontal = 4.dp),
						)
					}
				}
				items(autoRows, key = { "auto-${it.service.id}-${it.manga.id}" }) { row ->
					AutoMatchStepCard(
						row = row,
						service = row.service,
						onToggle = { onToggleRow(row.service, row.manga.id) },
					)
				}
			}
		}

		Surface(
			color = cs.surfaceContainer,
			shadowElevation = 0.dp,
		) {
			Column(
				modifier = Modifier
					.fillMaxWidth()
					.navigationBarsPadding()
					.padding(horizontal = 16.dp, vertical = 12.dp),
				verticalArrangement = Arrangement.spacedBy(8.dp),
			) {
				if (nothingLeft) {
					Button(
						onClick = onDone,
						shape = CircleShape,
						modifier = Modifier
							.fillMaxWidth()
							.heightIn(min = 52.dp),
					) {
						Text(stringResource(R.string.done), style = MaterialTheme.typography.labelLarge)
					}
				} else {
					val selected = state.selectedAutoCount
					Button(
						onClick = onLinkSelected,
						enabled = selected > 0,
						shape = CircleShape,
						modifier = Modifier
							.fillMaxWidth()
							.heightIn(min = 52.dp),
					) {
						Text(
							text = if (manualCount > 0) {
								"Link $selected & continue to Step 2"
							} else {
								stringResource(R.string.tracker_link_and_sync, selected)
							},
							style = MaterialTheme.typography.labelLarge,
						)
					}
					if (manualCount > 0) {
						OutlinedButton(
							onClick = onProceedToManual,
							shape = CircleShape,
							modifier = Modifier
								.fillMaxWidth()
								.heightIn(min = 44.dp),
						) {
							Text(
								text = "Skip to manual review ($manualCount)",
								style = MaterialTheme.typography.labelLarge,
							)
						}
					}
				}
			}
		}
	}
}

@Composable
private fun AutoMatchStepCard(
	row: AutoMatchRowUi,
	service: ScrobblerService?,
	onToggle: () -> Unit,
) {
	val linked = row.status == RowStatus.LINKED
	val match = row.matched
	TrackerCard {
		Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 14.dp, bottom = 14.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				TrackerCover(row.manga.coverUrl, row.manga.source, row.manga.title)
				Spacer(Modifier.width(12.dp))
				Column(Modifier.weight(1f)) {
					Text(
						row.manga.title,
						style = MaterialTheme.typography.titleMedium,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
					if (row.localChapter > 0) {
						Spacer(Modifier.height(6.dp))
						TrackerChapterBadge(row.localChapter)
					}
				}
				if (linked) {
					Icon(
						Icons.Rounded.CheckCircle,
						contentDescription = TrackerUiText.LINKED,
						tint = trackerAccent(WrapHue.EMERALD),
						modifier = Modifier
							.padding(12.dp)
							.size(24.dp),
					)
				} else {
					Checkbox(checked = row.isSelected, onCheckedChange = { onToggle() })
				}
			}
			TrackerMatchConnector()
			Row(verticalAlignment = Alignment.CenterVertically) {
				TrackerCover(match.cover, null, match.name)
				Spacer(Modifier.width(12.dp))
				Column(Modifier.weight(1f)) {
					if (service != null) {
						TrackerServiceLabel(service)
						Spacer(Modifier.height(4.dp))
					}
					Text(
						match.name,
						style = MaterialTheme.typography.titleSmall,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
					if (!match.altName.isNullOrBlank() && !match.altName.equals(match.name, ignoreCase = true)) {
						Text(
							match.altName,
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
							maxLines = 1,
							overflow = TextOverflow.Ellipsis,
						)
					}
				}
			}
		}
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ManualReviewStepContent(
	state: UiState,
	onLinkCandidate: (ScrobblerManga) -> Unit,
	onSkip: (Boolean) -> Unit,
	onPrevious: () -> Unit,
	onFinish: () -> Unit,
	searchTrackerRanked: suspend (ScrobblerService, String, Manga) -> List<TrackerTitleMatcher.ScoredCandidate>,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val item = state.currentManualItem ?: return
	val total = state.manualQueue.size.coerceAtLeast(1)
	val currentNum = (state.manualIndex + 1).coerceIn(1, total)
	val targetProgress = currentNum.toFloat() / total.toFloat()
	val animatedProgress by animateFloatAsState(targetValue = targetProgress, label = "manualProgress")

	Column(modifier = modifier.fillMaxWidth()) {
		// Progress header for Step 2
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(horizontal = 16.dp, vertical = 4.dp),
		) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text(
					text = "Title $currentNum of $total",
					style = MaterialTheme.typography.titleSmall,
					color = cs.onSurface,
					modifier = Modifier.weight(1f),
				)
				TextButton(onClick = onFinish, enabled = !state.isLinkingManual) {
					Text("Finish")
				}
			}
			LinearProgressIndicator(
				progress = { animatedProgress },
				strokeCap = StrokeCap.Round,
				modifier = Modifier
					.fillMaxWidth()
					.height(6.dp),
			)
		}

		// Guided one-by-one card + live search + most probable candidates
		AnimatedContent(
			targetState = item,
			transitionSpec = { fadeIn() togetherWith fadeOut() },
			contentKey = { "${it.service.id}-${it.manga.id}" },
			label = "manualItemTransition",
			modifier = Modifier.weight(1f),
		) { activeItem ->
			ManualSingleMangaPage(
				item = activeItem,
				service = activeItem.service,
				isLinking = state.isLinkingManual,
				linkingCandidateId = state.linkingCandidateId,
				errorMessage = state.manualError,
				onLinkCandidate = onLinkCandidate,
				searchTrackerRanked = searchTrackerRanked,
			)
		}

		// Bottom navigation bar for Step 2
		Surface(
			color = cs.surfaceContainer,
			shadowElevation = 0.dp,
		) {
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.navigationBarsPadding()
					.imePadding()
					.padding(horizontal = 16.dp, vertical = 10.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(8.dp),
			) {
				OutlinedButton(
					onClick = onPrevious,
					enabled = state.manualIndex > 0 && !state.isLinkingManual,
					shape = CircleShape,
					modifier = Modifier.heightIn(min = 46.dp),
				) {
					Text("Back")
				}
				FilledTonalButton(
					onClick = { onSkip(false) },
					enabled = !state.isLinkingManual,
					shape = CircleShape,
					modifier = Modifier
						.weight(1f)
						.heightIn(min = 46.dp),
				) {
					Text(stringResource(R.string.skip))
				}
				TextButton(
					onClick = { onSkip(true) },
					enabled = !state.isLinkingManual,
				) {
					Text("Don't ask")
				}
			}
		}
	}
}

@Composable
private fun ManualSingleMangaPage(
	item: ManualItemUi,
	service: ScrobblerService,
	isLinking: Boolean,
	linkingCandidateId: Long?,
	errorMessage: String?,
	onLinkCandidate: (ScrobblerManga) -> Unit,
	searchTrackerRanked: suspend (ScrobblerService, String, Manga) -> List<TrackerTitleMatcher.ScoredCandidate>,
) {
	val cs = MaterialTheme.colorScheme
	val scope = rememberCoroutineScope()
	val itemKey = "${item.service.id}-${item.manga.id}"
	var query by remember(itemKey) { mutableStateOf("") }
	var searching by remember(itemKey) { mutableStateOf(false) }
	var searchResults by remember(itemKey) { mutableStateOf<List<TrackerTitleMatcher.ScoredCandidate>?>(null) }

	LaunchedEffect(itemKey, query) {
		val trimmed = query.trim()
		if (trimmed.isEmpty()) {
			searchResults = null
			searching = false
			return@LaunchedEffect
		}
		delay(350L)
		searching = true
		searchResults = try {
			searchTrackerRanked(service, trimmed, item.manga)
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			emptyList()
		} finally {
			searching = false
		}
	}

	val displayedCandidates = searchResults ?: item.candidates

	LazyColumn(
		modifier = Modifier.fillMaxSize(),
		contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
		verticalArrangement = Arrangement.spacedBy(10.dp),
	) {
		// Current Manga Hero Card
		item(key = "hero-$itemKey") {
			TrackerCard {
				Row(
					modifier = Modifier.padding(14.dp),
					verticalAlignment = Alignment.CenterVertically,
				) {
					TrackerCover(
						url = item.manga.coverUrl,
						source = item.manga.source,
						title = item.manga.title,
						width = 58.dp,
						height = 82.dp,
					)
					Spacer(Modifier.width(14.dp))
					Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
						TrackerServiceLabel(service)
						Text(
							text = item.manga.title,
							style = MaterialTheme.typography.titleMedium,
							maxLines = 3,
							overflow = TextOverflow.Ellipsis,
						)
						val alt = item.manga.altTitles.firstOrNull { it.isNotBlank() && !it.equals(item.manga.title, ignoreCase = true) }
						if (alt != null) {
							Text(
								text = alt,
								style = MaterialTheme.typography.bodySmall,
								color = cs.onSurfaceVariant,
								maxLines = 1,
								overflow = TextOverflow.Ellipsis,
							)
						}
						Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
							if (item.localChapter > 0) {
								TrackerChapterBadge(item.localChapter)
							}
							if (item.status == ManualItemStatus.LINKED && item.linkedMatch != null) {
								TrackerHuePill(
									text = "Linked · ${item.linkedMatch.name}",
									hue = WrapHue.EMERALD,
									icon = Icons.Rounded.CheckCircle,
								)
							}
						}
					}
				}
			}
		}

		// Inline Search Bar
		item(key = "search-$itemKey") {
			TrackerSearchField(
				query = query,
				onQueryChange = { query = it },
				onSearch = {
					val trimmed = query.trim()
					if (trimmed.isNotEmpty()) {
						scope.launch {
							searching = true
							searchResults = runCatching { searchTrackerRanked(service, trimmed, item.manga) }.getOrDefault(emptyList())
							searching = false
						}
					}
				},
				isSearching = searching,
			)
		}

		if (errorMessage != null) {
			item(key = "error") {
				Surface(
					color = cs.errorContainer,
					contentColor = cs.onErrorContainer,
					shape = RoundedCornerShape(16.dp),
				) {
					Text(
						text = errorMessage,
						style = MaterialTheme.typography.bodySmall,
						modifier = Modifier
							.fillMaxWidth()
							.padding(12.dp),
					)
				}
			}
		}

		// Section heading for ranked candidates
		item(key = "candidates-header") {
			Row(
				modifier = Modifier.fillMaxWidth(),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text(
					text = if (searchResults != null) "Search results" else "Most probable matches",
					style = MaterialTheme.typography.titleSmall,
					color = cs.onSurfaceVariant,
					modifier = Modifier.weight(1f),
				)
				if (searching) {
					CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
				}
			}
		}

		if (!searching && displayedCandidates.isEmpty()) {
			item(key = "no-candidates") {
				TrackerEmptyCard(
					title = "No close matches found",
					summary = "Try typing a shorter title or alternative name in the search bar above, or tap Skip.",
					icon = Icons.Rounded.Search,
				)
			}
		} else {
			items(
				items = displayedCandidates,
				key = { "cand-${it.manga.id}" },
			) { scored ->
				val isTop = displayedCandidates.firstOrNull()?.manga?.id == scored.manga.id
				ScoredCandidateCard(
					scored = scored,
					isTopCandidate = isTop,
					service = service,
					isLinkingThis = isLinking && linkingCandidateId == scored.manga.id,
					enabled = !isLinking,
					onClick = { onLinkCandidate(scored.manga) },
				)
			}
		}
	}
}

@Composable
private fun ScoredCandidateCard(
	scored: TrackerTitleMatcher.ScoredCandidate,
	isTopCandidate: Boolean,
	service: ScrobblerService?,
	isLinkingThis: Boolean,
	enabled: Boolean,
	onClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val candidate = scored.manga
	val pct = (scored.score * 100f).roundToInt().coerceIn(0, 100)
	val highlightBest = isTopCandidate && scored.score >= 0.70f

	Surface(
		color = cs.surfaceContainerLow,
		shape = RoundedCornerShape(20.dp),
		border = if (highlightBest) {
			BorderStroke(1.5.dp, trackerAccent(WrapHue.EMERALD).copy(alpha = 0.55f))
		} else {
			BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f))
		},
		modifier = Modifier
			.fillMaxWidth()
			.clip(RoundedCornerShape(20.dp))
			.clickable(enabled = enabled, onClick = onClick),
	) {
		Row(
			modifier = Modifier.padding(12.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			TrackerCover(candidate.cover, null, candidate.name)
			Spacer(Modifier.width(12.dp))
			Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
				if (highlightBest) {
					TrackerHuePill(
						text = "Best match · $pct%",
						hue = WrapHue.EMERALD,
						icon = Icons.Rounded.CheckCircle,
					)
				} else if (pct >= 45) {
					TrackerHuePill(
						text = "$pct% match",
						hue = WrapHue.MARIGOLD,
					)
				} else if (service != null) {
					TrackerServiceLabel(service)
				}
				Text(
					text = candidate.name,
					style = MaterialTheme.typography.titleSmall,
					maxLines = 2,
					overflow = TextOverflow.Ellipsis,
				)
				if (!candidate.altName.isNullOrBlank() && !candidate.altName.equals(candidate.name, ignoreCase = true)) {
					Text(
						text = candidate.altName,
						style = MaterialTheme.typography.bodySmall,
						color = cs.onSurfaceVariant,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}
			}
			Spacer(Modifier.width(8.dp))
			if (isLinkingThis) {
				CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
			} else {
				Icon(
					Icons.AutoMirrored.Rounded.KeyboardArrowRight,
					contentDescription = "Link",
					tint = cs.primary,
				)
			}
		}
	}
}

@Composable
private fun DoneStepContent(
	state: UiState,
	onDone: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	Column(modifier = modifier.fillMaxWidth()) {
		Column(
			modifier = Modifier
				.weight(1f)
				.fillMaxWidth()
				.padding(horizontal = 16.dp, vertical = 16.dp),
			verticalArrangement = Arrangement.spacedBy(12.dp),
		) {
			TrackerSuccessBanner(
				text = if (state.linkedCount > 0) {
					"Linked ${state.linkedCount} series (${state.autoLinkedCount} auto · ${state.manualLinkedCount} picked manually)"
				} else {
					"Review finished — no new series were linked."
				},
			)
			if (state.manualSkippedCount > 0) {
				Text(
					text = "${state.manualSkippedCount} titles were skipped.",
					style = MaterialTheme.typography.bodyMedium,
					color = cs.onSurfaceVariant,
					modifier = Modifier.padding(horizontal = 4.dp),
				)
			}
		}
		TrackerBottomBar(
			text = stringResource(R.string.done),
			enabled = true,
			onClick = onDone,
		)
	}
}

/** One tracker search result in the picker: cover, names and a best-match mark. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScrobblerCandidateRow(candidate: ScrobblerManga, service: ScrobblerService?) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		TrackerCover(candidate.cover, null, candidate.name)
		Spacer(Modifier.width(12.dp))
		Column(Modifier.weight(1f)) {
			Text(
				candidate.name,
				style = MaterialTheme.typography.titleMedium,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
			)
			if (!candidate.altName.isNullOrBlank()) {
				Spacer(Modifier.height(2.dp))
				Text(
					candidate.altName,
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
					maxLines = 2,
					overflow = TextOverflow.Ellipsis,
				)
			}
			if (candidate.isBestMatch || service != null) {
				Spacer(Modifier.height(8.dp))
				FlowRow(
					horizontalArrangement = Arrangement.spacedBy(6.dp),
					verticalArrangement = Arrangement.spacedBy(6.dp),
				) {
					if (candidate.isBestMatch) {
						TrackerHuePill(TrackerUiText.BEST_MATCH, WrapHue.EMERALD, Icons.Rounded.CheckCircle)
					}
					if (service != null) {
						TrackerServiceLabel(service)
					}
				}
			}
		}
	}
}

// endregion

// region Shared building blocks (also used by the import wizard and the pending-match sheet)

/**
 * Labels that have no string resource yet; kept together so they can move to strings.xml in one go.
 */
internal object TrackerUiText {

	const val AUTO_MATCHED = "Auto-matched"
	const val NEEDS_MANUAL = "Needs a manual match"
	const val CHANGE = "Change"
	const val PICK_MATCH = "Pick match"
	const val CHANGE_MATCH = "Change match"
	const val PICK_SOURCE = "Pick source"
	const val CHANGE_SOURCE = "Change source"
	const val LINKED = "Linked"
	const val IMPORTED = "Imported"
	const val BEST_MATCH = "Best match"
	const val RESCAN = "Scan again"
	const val STEP_PICK = "Pick"
	const val STEP_SOURCES = "Sources"
	const val ADD_TO = "Add to"
	const val NO_TRACKER_MATCH = "No confident match was found on the tracker."
	const val NO_SOURCE_MATCH = "No match on your sources yet."
	const val ALL_LINKED_TITLE = "Everything is linked"
	const val ALL_LINKED_SUMMARY = "Every series in your library is already linked to this tracker or was skipped."
	const val NOTHING_TO_IMPORT = "Nothing to import with these filters."

	fun scanning(done: Int, total: Int) = if (total > 0) "Scanning your library · $done / $total" else "Scanning your library…"

	fun linking(done: Int, total: Int) = "Linking and syncing · $done / $total"

	fun matching(done: Int, total: Int) = "Finding sources · $done / $total"

	fun importing(done: Int, total: Int) = "Importing · $done / $total"

	fun linkedSummary(count: Int) = "$count series linked"

	fun importedSummary(count: Int) = "$count series imported"

	fun matchToSources(count: Int) = "Match $count series to sources"
}

/** By the real surface rather than the system flag, so AMOLED and forced themes are judged right. */
@Composable
internal fun isTrackerDark(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

/** A family's accent as text or icon colour on the app's surfaces: vivid in light, pastel in dark. */
@Composable
internal fun trackerAccent(hue: WrapHue): Color = when {
	isTrackerDark() -> Color(hue.pastel)
	// Marigold's vivid tone is too light to read on a light surface; its deep tone is not.
	Color(hue.vivid).luminance() > 0.4f -> Color(hue.deep)
	else -> Color(hue.vivid)
}

/** The screen's root: the background colour, and the content colour that icons and plain text fall back to. */
@Composable
internal fun TrackerScreenSurface(content: @Composable () -> Unit) {
	Surface(
		modifier = Modifier.fillMaxSize(),
		color = MaterialTheme.colorScheme.background,
		contentColor = MaterialTheme.colorScheme.onBackground,
	) {
		content()
	}
}

/** Back arrow, title (up to two lines, so long translations wrap instead of clipping) and actions. */
@Composable
internal fun TrackerTopBar(
	title: String,
	onBack: () -> Unit,
	modifier: Modifier = Modifier,
	actions: @Composable RowScope.() -> Unit = {},
) {
	Row(
		modifier
			.fillMaxWidth()
			.statusBarsPadding()
			.heightIn(min = 64.dp)
			.padding(horizontal = 4.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		IconButton(onClick = onBack) {
			Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
		}
		Text(
			title,
			style = MaterialTheme.typography.titleLarge,
			color = MaterialTheme.colorScheme.onBackground,
			maxLines = 2,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier
				.weight(1f)
				.padding(horizontal = 4.dp),
		)
		actions()
	}
}

/** One chip per connected tracker, shown only when there is more than one to choose from. */
@Composable
internal fun TrackerServiceChips(
	services: List<ScrobblerService>,
	selected: ScrobblerService?,
	enabled: Boolean,
	onSelect: (ScrobblerService) -> Unit,
) {
	Row(
		Modifier
			.fillMaxWidth()
			.horizontalScroll(rememberScrollState())
			.padding(horizontal = 16.dp, vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
	) {
		for (service in services) {
			FilterChip(
				selected = service == selected,
				onClick = { onSelect(service) },
				enabled = enabled,
				shape = CircleShape,
				label = { Text(stringResource(service.titleResId), maxLines = 1) },
				leadingIcon = { TrackerServiceIcon(service, Modifier.size(FilterChipDefaults.IconSize)) },
				colors = FilterChipDefaults.filterChipColors(
					selectedContainerColor = MaterialTheme.colorScheme.primary,
					selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
					selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
				),
			)
		}
	}
}

/**
 * The tracker's logo. Most are vectors and take the surrounding content colour; Shikimori's is a
 * bitmap (which painterResource cannot read from its XML wrapper), so it is drawn as it is.
 */
@Composable
internal fun TrackerServiceIcon(
	service: ScrobblerService,
	modifier: Modifier = Modifier,
	tint: Color = LocalContentColor.current,
) {
	val context = LocalContext.current
	val bitmap: ImageBitmap? = remember(service.iconResId) {
		(AppCompatResources.getDrawable(context, service.iconResId) as? BitmapDrawable)?.bitmap?.asImageBitmap()
	}
	if (bitmap != null) {
		// A monochrome glyph tinted by its XML wrapper, so it takes the content colour as the vectors do.
		Icon(bitmap = bitmap, contentDescription = null, modifier = modifier, tint = tint)
	} else {
		Icon(painterResource(service.iconResId), contentDescription = null, modifier = modifier, tint = tint)
	}
}

/** Small logo + tracker name, used under matched tracker titles. */
@Composable
internal fun TrackerServiceLabel(service: ScrobblerService) {
	val cs = MaterialTheme.colorScheme
	Surface(shape = CircleShape, color = cs.secondaryContainer, contentColor = cs.onSecondaryContainer) {
		Row(
			Modifier.padding(start = 6.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			TrackerServiceIcon(service, Modifier.size(14.dp))
			Spacer(Modifier.width(5.dp))
			Text(
				stringResource(service.titleResId),
				style = MaterialTheme.typography.labelMedium,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
	}
}

/** A series cover at the Wrap loader's size, with the title's initial until (or unless) it loads. */
@Composable
internal fun TrackerCover(
	url: String?,
	source: MangaSource?,
	title: String,
	modifier: Modifier = Modifier,
	width: Dp = 52.dp,
	height: Dp = 74.dp,
) {
	val cover by rememberCover(url?.takeIf { it.isNotBlank() }, source)
	val cs = MaterialTheme.colorScheme
	Box(
		modifier
			.size(width, height)
			.clip(RoundedCornerShape(12.dp))
			.background(cs.surfaceContainerHighest),
		contentAlignment = Alignment.Center,
	) {
		val bitmap = cover
		if (bitmap != null) {
			Image(
				bitmap = bitmap,
				contentDescription = null,
				contentScale = ContentScale.Crop,
				modifier = Modifier.fillMaxSize(),
			)
		} else {
			Text(
				title.trim().firstOrNull()?.uppercase() ?: "?",
				style = MaterialTheme.typography.titleLarge,
				color = cs.onSurfaceVariant,
				maxLines = 1,
			)
		}
	}
}

/** The card every row sits on; on dark and AMOLED surfaces a hairline keeps its edge visible. */
@Composable
internal fun TrackerCard(
	modifier: Modifier = Modifier,
	highlighted: Boolean = false,
	content: @Composable () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val dark = isTrackerDark()
	Surface(
		modifier = modifier.fillMaxWidth(),
		shape = RoundedCornerShape(20.dp),
		color = if (highlighted) cs.secondaryContainer else cs.surfaceContainer,
		contentColor = if (highlighted) cs.onSecondaryContainer else cs.onSurface,
		border = when {
			highlighted -> BorderStroke(2.dp, cs.primary)
			dark -> BorderStroke(1.dp, cs.outlineVariant)
			else -> null
		},
	) {
		content()
	}
}

/** The downward arrow between a series and what it was matched to, centred under the cover. */
@Composable
internal fun TrackerMatchConnector() {
	val cs = MaterialTheme.colorScheme
	Box(
		Modifier
			.width(52.dp)
			.padding(vertical = 6.dp),
		contentAlignment = Alignment.Center,
	) {
		Surface(shape = CircleShape, color = cs.primaryContainer, contentColor = cs.onPrimaryContainer) {
			Icon(
				Icons.Rounded.KeyboardArrowDown,
				contentDescription = null,
				modifier = Modifier
					.padding(2.dp)
					.size(18.dp),
			)
		}
	}
}

/** "Chapter N" on a neutral tonal pill. */
@Composable
internal fun TrackerChapterBadge(chapter: Int) {
	val cs = MaterialTheme.colorScheme
	Surface(shape = CircleShape, color = cs.surfaceContainerHighest, contentColor = cs.onSurface) {
		Text(
			stringResource(R.string.chapter_number, chapter.toString()),
			style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
			maxLines = 1,
			modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
		)
	}
}

/** A pill in one of the Wrap families' pastel tones, whose ink passes 4.5:1 in light and dark alike. */
@Composable
internal fun TrackerHuePill(text: String, hue: WrapHue, icon: ImageVector? = null) {
	Surface(shape = CircleShape, color = Color(hue.pastel), contentColor = Color(hue.onPastel)) {
		Row(
			Modifier.padding(start = if (icon != null) 6.dp else 10.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			if (icon != null) {
				Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
				Spacer(Modifier.width(4.dp))
			}
			Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
		}
	}
}

@Composable
internal fun TrackerSectionHeader(title: String, count: Int, icon: ImageVector, hue: WrapHue) {
	val cs = MaterialTheme.colorScheme
	Row(
		Modifier
			.fillMaxWidth()
			.padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 2.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		Icon(icon, contentDescription = null, tint = trackerAccent(hue), modifier = Modifier.size(20.dp))
		Spacer(Modifier.width(8.dp))
		Text(
			title,
			style = MaterialTheme.typography.titleMedium,
			color = cs.onBackground,
			modifier = Modifier.weight(1f, fill = false),
		)
		Spacer(Modifier.width(8.dp))
		Surface(shape = CircleShape, color = Color(hue.pastel), contentColor = Color(hue.onPastel)) {
			Text(
				count.toString(),
				style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
				maxLines = 1,
				modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
			)
		}
	}
}

/** Status line and a determinate bar (indeterminate until the total is known). */
@Composable
internal fun TrackerProgressCard(label: String, completed: Int, total: Int) {
	val cs = MaterialTheme.colorScheme
	val fraction = if (total > 0) (completed.toFloat() / total).coerceIn(0f, 1f) else 0f
	val animated by animateFloatAsState(fraction, WrapMotion.slowEffects(), label = "progress")
	Surface(
		shape = RoundedCornerShape(20.dp),
		color = cs.primaryContainer,
		contentColor = cs.onPrimaryContainer,
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = 16.dp, vertical = 8.dp),
	) {
		Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
			Text(label, style = MaterialTheme.typography.titleSmall)
			Spacer(Modifier.height(10.dp))
			if (total > 0) {
				LinearProgressIndicator(
					progress = { animated },
					modifier = Modifier
						.fillMaxWidth()
						.height(8.dp),
					color = cs.primary,
					trackColor = cs.surfaceContainerHighest,
					strokeCap = StrokeCap.Round,
				)
			} else {
				LinearProgressIndicator(
					modifier = Modifier
						.fillMaxWidth()
						.height(8.dp),
					color = cs.primary,
					trackColor = cs.surfaceContainerHighest,
					strokeCap = StrokeCap.Round,
				)
			}
		}
	}
}

@Composable
internal fun TrackerSuccessBanner(text: String) {
	val hue = WrapHue.EMERALD
	Surface(
		shape = RoundedCornerShape(20.dp),
		color = Color(hue.pastel),
		contentColor = Color(hue.onPastel),
		modifier = Modifier.fillMaxWidth(),
	) {
		Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
			Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(24.dp))
			Spacer(Modifier.width(12.dp))
			Text(text, style = MaterialTheme.typography.titleMedium)
		}
	}
}

/** Centred message for a whole screen with nothing to show (no tracker connected). */
@Composable
internal fun TrackerEmptyState(title: String, summary: String, modifier: Modifier = Modifier) {
	Box(
		modifier
			.fillMaxWidth()
			.navigationBarsPadding()
			.padding(24.dp),
		contentAlignment = Alignment.Center,
	) {
		TrackerEmptyCard(title = title, summary = summary, iconPainterRes = R.drawable.ic_sync)
	}
}

@Composable
internal fun TrackerEmptyCard(
	title: String,
	summary: String,
	icon: ImageVector? = null,
	iconPainterRes: Int = 0,
) {
	val cs = MaterialTheme.colorScheme
	TrackerCard {
		Column(
			Modifier
				.fillMaxWidth()
				.padding(horizontal = 24.dp, vertical = 28.dp),
			horizontalAlignment = Alignment.CenterHorizontally,
		) {
			Surface(shape = CircleShape, color = cs.primaryContainer, contentColor = cs.onPrimaryContainer) {
				Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
					if (icon != null) {
						Icon(icon, contentDescription = null, modifier = Modifier.size(30.dp))
					} else if (iconPainterRes != 0) {
						Icon(painterResource(iconPainterRes), contentDescription = null, modifier = Modifier.size(30.dp))
					}
				}
			}
			Spacer(Modifier.height(16.dp))
			Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
			Spacer(Modifier.height(6.dp))
			Text(
				summary,
				style = MaterialTheme.typography.bodyMedium,
				color = cs.onSurfaceVariant,
				textAlign = TextAlign.Center,
			)
		}
	}
}

/** The sticky action at the bottom: one full-width pill above the navigation bar. */
@Composable
internal fun TrackerBottomBar(text: String, enabled: Boolean, onClick: () -> Unit) {
	val cs = MaterialTheme.colorScheme
	Surface(color = cs.surfaceContainer, contentColor = cs.onSurface) {
		Column {
			HorizontalDivider(color = cs.outlineVariant)
			Box(
				Modifier
					.fillMaxWidth()
					.navigationBarsPadding()
					.padding(horizontal = 16.dp, vertical = 12.dp),
			) {
				Button(
					onClick = onClick,
					enabled = enabled,
					shape = CircleShape,
					contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
					modifier = Modifier
						.fillMaxWidth()
						.heightIn(min = 56.dp),
				) {
					Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2)
				}
			}
		}
	}
}

/** Search field shaped as a pill, searching on the keyboard's action and on the trailing button. */
@Composable
internal fun TrackerSearchField(
	query: String,
	onQueryChange: (String) -> Unit,
	onSearch: () -> Unit,
	isSearching: Boolean,
	modifier: Modifier = Modifier,
) {
	val keyboard = LocalSoftwareKeyboardController.current
	OutlinedTextField(
		value = query,
		onValueChange = onQueryChange,
		modifier = modifier.fillMaxWidth(),
		singleLine = true,
		shape = CircleShape,
		placeholder = { Text(stringResource(R.string.search), maxLines = 1) },
		leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
		trailingIcon = {
			if (isSearching) {
				CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
			} else {
				IconButton(
					onClick = {
						keyboard?.hide()
						onSearch()
					},
					enabled = query.isNotBlank(),
				) {
					Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = stringResource(R.string.search))
				}
			}
		},
		keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
		keyboardActions = KeyboardActions(
			onSearch = {
				keyboard?.hide()
				onSearch()
			},
		),
	)
}

private data class PickerSearch(val query: String, val seq: Int)

private const val PICKER_DEBOUNCE_MS = 700L
private const val PICKER_MIN_QUERY = 2

/**
 * A modal sheet to pick one item by hand: prefilled with [initialItems], searching as the query is
 * typed (debounced) or on the search action. Picking hides the sheet, then reports the choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> TrackerPickerSheet(
	title: String,
	subtitle: String?,
	initialQuery: String,
	initialItems: List<T>,
	itemKey: (T) -> Any,
	search: suspend (String) -> List<T>,
	onPick: (T) -> Unit,
	onDismiss: () -> Unit,
	itemContent: @Composable (T) -> Unit,
) {
	val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
	val scope = rememberCoroutineScope()
	val cs = MaterialTheme.colorScheme
	var query by rememberSaveable { mutableStateOf(initialQuery) }
	var edited by remember { mutableStateOf(false) }
	var results by remember { mutableStateOf(initialItems.distinctBy(itemKey)) }
	var isSearching by remember { mutableStateOf(false) }
	var request by remember {
		// With no suggestions to start from, search for the title straight away.
		// After rotation the edited query is restored: search for it again rather than show stale suggestions.
		val q = query.trim()
		mutableStateOf(
			if (q.isNotEmpty() && (initialItems.isEmpty() || q != initialQuery.trim())) PickerSearch(q, 0) else null,
		)
	}

	fun submit(q: String) {
		if (q.isNotEmpty()) {
			request = PickerSearch(q, (request?.seq ?: 0) + 1)
		}
	}

	LaunchedEffect(query, edited) {
		if (!edited) return@LaunchedEffect
		val q = query.trim()
		if (q.length < PICKER_MIN_QUERY || q == request?.query) return@LaunchedEffect
		delay(PICKER_DEBOUNCE_MS)
		// The search action may have sent this query while we waited.
		if (q != request?.query) submit(q)
	}
	LaunchedEffect(request) {
		val r = request ?: return@LaunchedEffect
		isSearching = true
		try {
			results = search(r.query).distinctBy(itemKey)
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			results = emptyList()
		} finally {
			isSearching = false
		}
	}

	ModalBottomSheet(
		onDismissRequest = onDismiss,
		sheetState = sheetState,
		containerColor = cs.surfaceContainerLow,
		contentColor = cs.onSurface,
	) {
		Column(
			Modifier
				.fillMaxWidth()
				.imePadding()
				.navigationBarsPadding(),
		) {
			Column(Modifier.padding(horizontal = 24.dp)) {
				Text(title, style = MaterialTheme.typography.headlineSmall)
				if (!subtitle.isNullOrBlank()) {
					Spacer(Modifier.height(4.dp))
					Text(
						subtitle,
						style = MaterialTheme.typography.bodyMedium,
						color = cs.onSurfaceVariant,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
				}
				Spacer(Modifier.height(16.dp))
				TrackerSearchField(
					query = query,
					onQueryChange = {
						query = it
						edited = true
					},
					onSearch = { submit(query.trim()) },
					isSearching = isSearching,
				)
			}
			Spacer(Modifier.height(12.dp))
			if (results.isEmpty() && !isSearching) {
				Text(
					stringResource(R.string.nothing_found),
					style = MaterialTheme.typography.bodyMedium,
					color = cs.onSurfaceVariant,
					textAlign = TextAlign.Center,
					modifier = Modifier
						.fillMaxWidth()
						.padding(horizontal = 24.dp, vertical = 32.dp),
				)
			}
			LazyColumn(
				modifier = Modifier.weight(1f, fill = false),
				contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
				verticalArrangement = Arrangement.spacedBy(8.dp),
			) {
				items(results, key = itemKey) { item ->
					TrackerCard(
						Modifier
							.clip(RoundedCornerShape(20.dp))
							.clickable {
								scope.launch { sheetState.hide() }.invokeOnCompletion { onPick(item) }
							},
					) {
						Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
							Box(Modifier.weight(1f)) { itemContent(item) }
							Icon(
								Icons.AutoMirrored.Rounded.KeyboardArrowRight,
								contentDescription = null,
								tint = cs.onSurfaceVariant,
								modifier = Modifier.padding(start = 4.dp),
							)
						}
					}
				}
			}
		}
	}
}

@Composable
internal fun ColumnScope.TrackerCenteredLoading(label: String) {
	Column(
		Modifier
			.weight(1f)
			.fillMaxWidth()
			.navigationBarsPadding(),
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.Center,
	) {
		CircularProgressIndicator(
			modifier = Modifier.size(56.dp),
			strokeWidth = 5.dp,
			strokeCap = StrokeCap.Round,
			trackColor = MaterialTheme.colorScheme.primaryContainer,
		)
		Spacer(Modifier.height(20.dp))
		Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
	}
}

// endregion
