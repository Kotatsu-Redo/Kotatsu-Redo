package org.koitharu.kotatsu.scrobbling.common.ui.importer

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.alternatives.domain.AlternativeSourceScope
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBottomBar
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerCard
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerCenteredLoading
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerChapterBadge
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerCover
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerEmptyCard
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerEmptyState
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerHuePill
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerMatchConnector
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerPickerSheet
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerProgressCard
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerScreenSurface
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerSectionHeader
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerServiceLabel
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerSuccessBanner
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerTopBar
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerUiText
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.trackerAccent
import org.koitharu.kotatsu.scrobbling.common.ui.importer.TrackerImportViewModel.EntryUi
import org.koitharu.kotatsu.scrobbling.common.ui.importer.TrackerImportViewModel.ImportSourcePlan
import org.koitharu.kotatsu.scrobbling.common.ui.importer.TrackerImportViewModel.MatchRowStatus
import org.koitharu.kotatsu.scrobbling.common.ui.importer.TrackerImportViewModel.MatchRowUi
import org.koitharu.kotatsu.scrobbling.common.ui.importer.TrackerImportViewModel.Step
import org.koitharu.kotatsu.scrobbling.common.ui.importer.TrackerImportViewModel.UiState
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Unified Mass-Migration-style tracker import:
 * 1. Pick entries from all connected trackers in parallel.
 * 2. Compare candidate sources (ranked by match count & title similarity) and pick a source to batch-import.
 * 3. Review matched titles (with opt-in History progress sync) and import — any remaining titles loop back to pick the next source.
 */
@AndroidEntryPoint
class TrackerImportActivity : AppCompatActivity() {

	private val viewModel: TrackerImportViewModel by viewModels()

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
						TrackerImportScreen(
							state = state,
							actions = ImportActions(
								onFinish = { finish() },
								onBackToPick = viewModel::backToPickEntries,
								onBackToSources = viewModel::backToChooseSource,
								onRetry = viewModel::refreshConnectedServices,
								onToggleStatus = viewModel::toggleStatusFilter,
								onClearStatus = viewModel::clearStatusFilter,
								onToggleEntry = viewModel::toggleEntrySelected,
								onSelectAll = viewModel::selectAllVisible,
								onStartComparison = viewModel::startSourceComparison,
								onSelectScope = viewModel::selectSourceScope,
								onSelectSource = viewModel::selectComparisonSource,
								onManualFallback = viewModel::openManualReviewForRemaining,
								onFinishRemaining = viewModel::finishRemaining,
								onSelectCategory = viewModel::selectCategory,
								onToggleSyncHistory = viewModel::toggleSyncProgressToHistory,
								onToggleMatch = viewModel::toggleMatchSelected,
								onManualSource = viewModel::setManualSourceMatch,
								searchSources = { query, isBook -> viewModel.searchSourcesManually(query, isBook) },
								onImport = viewModel::executeImport,
							),
						)
					}
				}
			}
		}
	}

	companion object {

		fun newIntent(context: Context, service: ScrobblerService? = null): Intent =
			Intent(context, TrackerImportActivity::class.java).apply {
				if (service != null) {
					putExtra(AppRouter.KEY_ID, service.id)
				}
			}
	}
}

private class ImportActions(
	val onFinish: () -> Unit,
	val onBackToPick: () -> Unit,
	val onBackToSources: () -> Unit,
	val onRetry: () -> Unit,
	val onToggleStatus: (ScrobblingStatus) -> Unit,
	val onClearStatus: () -> Unit,
	val onToggleEntry: (String) -> Unit,
	val onSelectAll: (Boolean) -> Unit,
	val onStartComparison: () -> Unit,
	val onSelectScope: (AlternativeSourceScope) -> Unit,
	val onSelectSource: (MangaSource) -> Unit,
	val onManualFallback: () -> Unit,
	val onFinishRemaining: () -> Unit,
	val onSelectCategory: (Long) -> Unit,
	val onToggleSyncHistory: () -> Unit,
	val onToggleMatch: (String) -> Unit,
	val onManualSource: (String, Manga) -> Unit,
	val searchSources: suspend (String, Boolean) -> List<Manga>,
	val onImport: () -> Unit,
)

private val StatusOrder = listOf(
	ScrobblingStatus.READING,
	ScrobblingStatus.PLANNED,
	ScrobblingStatus.COMPLETED,
	ScrobblingStatus.ON_HOLD,
	ScrobblingStatus.DROPPED,
	ScrobblingStatus.RE_READING,
)

private fun ScrobblingStatus.labelRes(): Int = when (this) {
	ScrobblingStatus.PLANNED -> R.string.status_planned
	ScrobblingStatus.READING -> R.string.status_reading
	ScrobblingStatus.RE_READING -> R.string.status_re_reading
	ScrobblingStatus.COMPLETED -> R.string.status_completed
	ScrobblingStatus.ON_HOLD -> R.string.status_on_hold
	ScrobblingStatus.DROPPED -> R.string.status_dropped
}

private fun ScrobblingStatus.hue(): WrapHue = when (this) {
	ScrobblingStatus.PLANNED -> WrapHue.VIOLET
	ScrobblingStatus.READING -> WrapHue.COBALT
	ScrobblingStatus.RE_READING -> WrapHue.TEAL
	ScrobblingStatus.COMPLETED -> WrapHue.EMERALD
	ScrobblingStatus.ON_HOLD -> WrapHue.MARIGOLD
	ScrobblingStatus.DROPPED -> WrapHue.CORAL
}

// region Screen

@Composable
private fun TrackerImportScreen(state: UiState, actions: ImportActions) {
	val cs = MaterialTheme.colorScheme
	val step = state.step
	val backAction: (() -> Unit)? = when (step) {
		Step.COMPARING_SOURCES, Step.CHOOSE_SOURCE -> actions.onBackToPick
		Step.RESOLVING_SOURCE, Step.REVIEW_MATCHES -> actions.onBackToSources
		else -> null
	}
	BackHandler(enabled = backAction != null) { backAction?.invoke() }

	Column(
		Modifier
			.fillMaxSize()
			.background(cs.background)
			.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
	) {
		TrackerTopBar(
			title = stringResource(R.string.tracker_import),
			onBack = { backAction?.invoke() ?: actions.onFinish() },
		)
		if (step != Step.NO_TRACKER) {
			val stepIndex = when (step) {
				Step.LOADING_LIST, Step.PICK_ENTRIES -> 1
				Step.COMPARING_SOURCES, Step.CHOOSE_SOURCE -> 2
				else -> 3
			}
			StepIndicator(currentStep = stepIndex)
		}
		if (state.connectedServices.isNotEmpty() && (step == Step.LOADING_LIST || step == Step.PICK_ENTRIES)) {
			UnifiedImportTrackersStrip(
				services = state.connectedServices,
				statuses = state.serviceStatuses,
			)
		}
		when (step) {
			Step.NO_TRACKER -> TrackerEmptyState(
				title = stringResource(R.string.tracker_no_connected_title),
				summary = stringResource(R.string.tracker_no_connected_summary),
				modifier = Modifier.weight(1f),
			)

			Step.LOADING_LIST -> TrackerCenteredLoading(stringResource(R.string.loading_))

			Step.PICK_ENTRIES -> PickEntriesStep(state, actions, Modifier.weight(1f))

			Step.COMPARING_SOURCES,
			Step.CHOOSE_SOURCE -> ChooseSourceStep(state, actions, Modifier.weight(1f))

			Step.RESOLVING_SOURCE,
			Step.REVIEW_MATCHES,
			Step.IMPORTING,
			Step.DONE -> ReviewMatchesStep(state, actions, Modifier.weight(1f))
		}
	}
}

@Composable
private fun UnifiedImportTrackersStrip(
	services: List<ScrobblerService>,
	statuses: Map<ScrobblerService, TrackerImportViewModel.ServiceLoadStatus>,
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
			val st = statuses[svc]
			val hasError = st?.error != null
			Surface(
				color = if (hasError) cs.errorContainer else cs.surfaceContainerHigh,
				contentColor = if (hasError) cs.onErrorContainer else cs.onSurfaceVariant,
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
					if (st != null && !st.isLoading) {
						Text(
							text = if (hasError) "!" else "${st.loadedCount}",
							style = MaterialTheme.typography.labelSmall,
							color = if (hasError) cs.onErrorContainer else cs.primary,
						)
					}
				}
			}
		}
	}
}

/** "1 Pick · 2 Sources · 3 Import" */
@Composable
private fun StepIndicator(currentStep: Int) {
	Row(
		Modifier
			.fillMaxWidth()
			.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		StepPill(number = 1, label = TrackerUiText.STEP_PICK, active = currentStep == 1, finished = currentStep > 1)
		StepDot()
		StepPill(number = 2, label = TrackerUiText.STEP_SOURCES, active = currentStep == 2, finished = currentStep > 2)
		StepDot()
		StepPill(number = 3, label = "Import", active = currentStep == 3, finished = false)
	}
}

@Composable
private fun StepDot() {
	Text(
		"·",
		style = MaterialTheme.typography.titleMedium,
		color = MaterialTheme.colorScheme.onSurfaceVariant,
		modifier = Modifier.padding(horizontal = 6.dp),
	)
}

@Composable
private fun StepPill(number: Int, label: String, active: Boolean, finished: Boolean) {
	val cs = MaterialTheme.colorScheme
	val container = when {
		active -> cs.primary
		finished -> cs.primaryContainer
		else -> cs.surfaceContainerHighest
	}
	val content = when {
		active -> cs.onPrimary
		finished -> cs.onPrimaryContainer
		else -> cs.onSurfaceVariant
	}
	Surface(shape = CircleShape, color = container, contentColor = content) {
		Row(
			Modifier.padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Surface(shape = CircleShape, color = content, contentColor = container) {
				Row(Modifier.size(18.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
					if (finished) {
						Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(12.dp))
					} else {
						Text(number.toString(), style = MaterialTheme.typography.labelSmall, maxLines = 1)
					}
				}
			}
			Spacer(Modifier.width(5.dp))
			Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
		}
	}
}

// endregion

// region Step 1: pick entries

@Composable
private fun PickEntriesStep(state: UiState, actions: ImportActions, modifier: Modifier) {
	val cs = MaterialTheme.colorScheme
	val visible = state.visibleEntries
	val selectedCount = state.selectedEntryCount
	Column(modifier) {
		Row(
			Modifier
				.fillMaxWidth()
				.horizontalScroll(rememberScrollState())
				.padding(horizontal = 16.dp, vertical = 4.dp),
			horizontalArrangement = Arrangement.spacedBy(8.dp),
		) {
			StatusChip(
				label = stringResource(R.string.chapters_all),
				selected = state.statusFilter.isEmpty(),
				onClick = actions.onClearStatus,
			)
			for (status in StatusOrder) {
				StatusChip(
					label = stringResource(status.labelRes()),
					selected = status in state.statusFilter,
					onClick = { actions.onToggleStatus(status) },
				)
			}
		}
		if (visible.isNotEmpty()) {
			Row(
				Modifier
					.fillMaxWidth()
					.padding(start = 20.dp, end = 8.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				Text(
					"$selectedCount / ${visible.size}",
					style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
					color = cs.onSurfaceVariant,
					modifier = Modifier.weight(1f),
				)
				val allSelected = selectedCount == visible.size
				TextButton(onClick = { actions.onSelectAll(!allSelected) }) {
					Text(
						if (allSelected) stringResource(R.string.clear) else stringResource(android.R.string.selectAll),
						style = MaterialTheme.typography.labelLarge,
						maxLines = 1,
					)
				}
			}
		}
		LazyColumn(
			modifier = Modifier.weight(1f),
			contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
			verticalArrangement = Arrangement.spacedBy(10.dp),
		) {
			val error = state.errorMessage
			if (error != null && state.entries.isEmpty()) {
				item(key = "error") {
					ErrorCard(message = error, onRetry = actions.onRetry)
				}
			} else if (visible.isEmpty()) {
				item(key = "empty") {
					TrackerEmptyCard(
						title = stringResource(R.string.nothing_found),
						summary = TrackerUiText.NOTHING_TO_IMPORT,
						icon = Icons.Rounded.Info,
					)
				}
			}
			items(visible, key = { it.key }) { item ->
				EntryCard(item = item, onToggle = { actions.onToggleEntry(item.key) })
			}
		}
		TrackerBottomBar(
			text = "Compare sources ($selectedCount)",
			enabled = selectedCount > 0,
			onClick = actions.onStartComparison,
		)
	}
}

@Composable
private fun StatusChip(label: String, selected: Boolean, onClick: () -> Unit) {
	val cs = MaterialTheme.colorScheme
	FilterChip(
		selected = selected,
		onClick = onClick,
		shape = CircleShape,
		label = { Text(label, maxLines = 1) },
		leadingIcon = if (selected) {
			{ Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
		} else {
			null
		},
		colors = FilterChipDefaults.filterChipColors(
			selectedContainerColor = cs.secondaryContainer,
			selectedLabelColor = cs.onSecondaryContainer,
			selectedLeadingIconColor = cs.onSecondaryContainer,
		),
	)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryCard(item: EntryUi, onToggle: () -> Unit) {
	val entry = item.entry
	TrackerCard(
		modifier = Modifier
			.clip(RoundedCornerShape(20.dp))
			.toggleable(value = item.isSelected, role = Role.Checkbox, onValueChange = { onToggle() }),
		highlighted = item.isSelected,
	) {
		Row(
			Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			TrackerCover(entry.coverUrl, null, entry.title)
			Spacer(Modifier.width(12.dp))
			Column(Modifier.weight(1f)) {
				Text(
					entry.title,
					style = MaterialTheme.typography.titleMedium,
					maxLines = 2,
					overflow = TextOverflow.Ellipsis,
				)
				val status = entry.status
				Spacer(Modifier.height(8.dp))
				FlowRow(
					horizontalArrangement = Arrangement.spacedBy(6.dp),
					verticalArrangement = Arrangement.spacedBy(6.dp),
				) {
					for (svc in item.services) {
						TrackerServiceLabel(svc)
					}
					if (status != null) {
						TrackerHuePill(stringResource(status.labelRes()), status.hue())
					}
					if (item.maxChaptersRead > 0) {
						TrackerChapterBadge(item.maxChaptersRead)
					}
				}
			}
			Checkbox(checked = item.isSelected, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
		}
	}
}

@Composable
private fun ErrorCard(message: String, onRetry: () -> Unit) {
	val cs = MaterialTheme.colorScheme
	Surface(
		shape = RoundedCornerShape(20.dp),
		color = cs.errorContainer,
		contentColor = cs.onErrorContainer,
		modifier = Modifier.fillMaxWidth(),
	) {
		Column(Modifier.padding(20.dp)) {
			Text(stringResource(R.string.error_occurred), style = MaterialTheme.typography.titleMedium)
			Spacer(Modifier.height(4.dp))
			Text(message, style = MaterialTheme.typography.bodyMedium)
			Spacer(Modifier.height(12.dp))
			FilledTonalButton(onClick = onRetry, shape = CircleShape) {
				Text(stringResource(R.string.retry), style = MaterialTheme.typography.labelLarge)
			}
		}
	}
}

// endregion

// region Step 2: mass-migration source comparison

@Composable
private fun ChooseSourceStep(state: UiState, actions: ImportActions, modifier: Modifier) {
	val cs = MaterialTheme.colorScheme
	val context = LocalContext.current
	val isComparing = state.step == Step.COMPARING_SOURCES

	Column(modifier) {
		if (state.scopeOptions.isNotEmpty()) {
			Row(
				Modifier
					.fillMaxWidth()
					.horizontalScroll(rememberScrollState())
					.padding(horizontal = 16.dp, vertical = 4.dp),
				horizontalArrangement = Arrangement.spacedBy(8.dp),
			) {
				for (opt in state.scopeOptions) {
					StatusChip(
						label = opt.label,
						selected = opt.scope == state.selectedScope,
						onClick = { if (!isComparing) actions.onSelectScope(opt.scope) },
					)
				}
			}
		}

		if (isComparing) {
			val label = buildString {
				append("Comparing sources · ${state.compareCompleted}/${state.compareTotal}")
				if (state.compareSourcesRemaining > 0) {
					append(" · ${state.compareSourcesRemaining} left")
				}
			}
			Column(
				modifier = Modifier
					.weight(1f)
					.fillMaxWidth()
					.padding(top = 12.dp),
				verticalArrangement = Arrangement.spacedBy(12.dp),
			) {
				TrackerProgressCard(
					label = label,
					completed = state.compareCompleted,
					total = state.compareTotal,
				)
				Text(
					text = "Checking a sample of ${state.compareSampleSize} titles across candidate sources to rank the best matches.",
					style = MaterialTheme.typography.bodySmall,
					color = cs.onSurfaceVariant,
					modifier = Modifier.padding(horizontal = 20.dp),
				)
			}
		} else {
			LazyColumn(
				modifier = Modifier.weight(1f),
				contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
				verticalArrangement = Arrangement.spacedBy(10.dp),
			) {
				if (state.importedCount > 0) {
					item(key = "batch-progress") {
						TrackerSuccessBanner(
							"Imported ${state.importedCount} so far · ${state.remainingQueue.size} remaining — pick next source",
						)
					}
				}
				item(key = "header-sources") {
					TrackerSectionHeader(
						title = "Best sources for ${state.remainingQueue.size} titles",
						count = state.sourcePlans.size,
						icon = Icons.Rounded.CheckCircle,
						hue = WrapHue.EMERALD,
					)
				}
				if (state.sourcePlans.isEmpty()) {
					item(key = "no-sources") {
						TrackerEmptyCard(
							title = "No matching sources found",
							summary = "Try switching source scope above (e.g. All sources), or pick sources manually.",
							icon = Icons.Rounded.Search,
						)
					}
				} else {
					items(state.sourcePlans, key = { it.source.name }) { plan ->
						SourcePlanCard(
							plan = plan,
							title = plan.source.getTitle(context),
							isTop = state.sourcePlans.firstOrNull()?.source?.name == plan.source.name,
							onClick = { actions.onSelectSource(plan.source) },
						)
					}
				}
			}

			Surface(color = cs.surfaceContainer, shadowElevation = 0.dp) {
				Row(
					modifier = Modifier
						.fillMaxWidth()
						.navigationBarsPadding()
						.padding(horizontal = 16.dp, vertical = 12.dp),
					horizontalArrangement = Arrangement.spacedBy(10.dp),
				) {
					OutlinedButton(
						onClick = actions.onManualFallback,
						shape = CircleShape,
						modifier = Modifier
							.weight(1f)
							.heightIn(min = 48.dp),
					) {
						Text("Pick manually", style = MaterialTheme.typography.labelLarge, maxLines = 1)
					}
					if (state.importedCount > 0) {
						FilledTonalButton(
							onClick = actions.onFinishRemaining,
							shape = CircleShape,
							modifier = Modifier.heightIn(min = 48.dp),
						) {
							Text(stringResource(R.string.done), style = MaterialTheme.typography.labelLarge)
						}
					}
				}
			}
		}
	}
}

@Composable
private fun SourcePlanCard(
	plan: ImportSourcePlan,
	title: String,
	isTop: Boolean,
	onClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val ratePct = (plan.matchRate * 100f).roundToInt().coerceIn(0, 100)
	val simPct = (plan.averageSimilarity * 100f).roundToInt().coerceIn(0, 100)
	Surface(
		color = cs.surfaceContainerLow,
		shape = RoundedCornerShape(20.dp),
		border = if (isTop) {
			BorderStroke(1.5.dp, trackerAccent(WrapHue.EMERALD).copy(alpha = 0.55f))
		} else {
			BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f))
		},
		modifier = Modifier
			.fillMaxWidth()
			.clip(RoundedCornerShape(20.dp))
			.clickable(onClick = onClick),
	) {
		Row(
			modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
				Text(
					text = title,
					style = MaterialTheme.typography.titleMedium,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
				Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
					TrackerHuePill(
						text = "${plan.matchedCount}/${plan.totalSampled} matched ($ratePct%)",
						hue = if (ratePct >= 60) WrapHue.EMERALD else WrapHue.MARIGOLD,
						icon = if (isTop) Icons.Rounded.CheckCircle else null,
					)
					Text(
						text = "$simPct% match",
						style = MaterialTheme.typography.labelSmall,
						color = cs.onSurfaceVariant,
					)
				}
			}
			Icon(
				Icons.AutoMirrored.Rounded.KeyboardArrowRight,
				contentDescription = null,
				tint = cs.primary,
			)
		}
	}
}

// endregion

// region Step 3: review & batch import

@Composable
private fun ReviewMatchesStep(state: UiState, actions: ImportActions, modifier: Modifier) {
	val cs = MaterialTheme.colorScheme
	val context = LocalContext.current
	val step = state.step
	val editable = step == Step.REVIEW_MATCHES || step == Step.DONE
	var pickerKey by rememberSaveable { mutableStateOf<String?>(null) }

	Column(modifier) {
		if (step != Step.DONE) {
			CategoryRow(state, enabled = step != Step.IMPORTING, onSelect = actions.onSelectCategory)
		}
		if (step == Step.REVIEW_MATCHES) {
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp, vertical = 2.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				StatusChip(
					label = "Save to History & sync chapters",
					selected = state.syncProgressToHistory,
					onClick = actions.onToggleSyncHistory,
				)
			}
		}
		val progressStep = step.takeIf { it == Step.RESOLVING_SOURCE || it == Step.IMPORTING }
		var lastProgressStep by remember { mutableStateOf(Step.RESOLVING_SOURCE) }
		SideEffect { if (progressStep != null) lastProgressStep = progressStep }
		val shownStep = progressStep ?: lastProgressStep
		AnimatedVisibility(
			visible = progressStep != null,
			enter = expandVertically() + fadeIn(),
			exit = shrinkVertically() + fadeOut(),
		) {
			val sourceName = state.activeSource?.getTitle(context)
			TrackerProgressCard(
				label = if (shownStep == Step.IMPORTING) {
					TrackerUiText.importing(state.progress, state.total)
				} else if (sourceName != null) {
					"Matching on $sourceName · ${state.progress}/${state.total}"
				} else {
					TrackerUiText.matching(state.progress, state.total)
				},
				completed = state.progress,
				total = state.total,
			)
		}
		val matched = state.matches.filter { it.matchedManga != null }
		val unmatched = state.matches.filter { it.matchedManga == null }
		LazyColumn(
			modifier = Modifier.weight(1f),
			contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
			verticalArrangement = Arrangement.spacedBy(10.dp),
		) {
			if (step == Step.DONE) {
				item(key = "summary") {
					TrackerSuccessBanner(
						if (state.importedCount > 0) {
							TrackerUiText.importedSummary(state.importedCount)
						} else {
							"Import finished."
						},
					)
				}
				if (state.sourceUsage.isNotEmpty()) {
					item(key = "source-usage") {
						TrackerCard {
							Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
								Text("Sources used", style = MaterialTheme.typography.titleSmall)
								for (usage in state.sourceUsage) {
									Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
										Text(
											usage.source.getTitle(context),
											style = MaterialTheme.typography.bodyMedium,
											modifier = Modifier.weight(1f),
										)
										Text(
											"${usage.count}",
											style = MaterialTheme.typography.labelLarge,
											color = cs.primary,
										)
									}
								}
							}
						}
					}
				}
				if (state.remainingQueue.isNotEmpty()) {
					item(key = "remaining-note") {
						Text(
							text = "${state.remainingQueue.size} titles were skipped.",
							style = MaterialTheme.typography.bodySmall,
							color = cs.onSurfaceVariant,
							modifier = Modifier.padding(horizontal = 4.dp),
						)
					}
				}
			} else {
				if (matched.isNotEmpty()) {
					item(key = "header-matched") {
						val activeName = state.activeSource?.getTitle(context)
						TrackerSectionHeader(
							title = if (activeName != null) "Matched on $activeName" else TrackerUiText.AUTO_MATCHED,
							count = matched.size,
							icon = Icons.Rounded.CheckCircle,
							hue = WrapHue.EMERALD,
						)
					}
					items(matched, key = { "m-${it.key}" }) { row ->
						MatchCard(
							row = row,
							enabled = editable,
							onToggle = { actions.onToggleMatch(row.key) },
							onPick = { pickerKey = row.key },
						)
					}
				}
				if (unmatched.isNotEmpty()) {
					item(key = "header-unmatched") {
						TrackerSectionHeader(
							title = if (state.activeSource != null) {
								"Not on ${state.activeSource.getTitle(context)} (next source)"
							} else {
								TrackerUiText.NEEDS_MANUAL
							},
							count = unmatched.size,
							icon = Icons.Rounded.Info,
							hue = WrapHue.MARIGOLD,
						)
					}
					items(unmatched, key = { "u-${it.key}" }) { row ->
						MatchCard(
							row = row,
							enabled = editable,
							onToggle = { actions.onToggleMatch(row.key) },
							onPick = { pickerKey = row.key },
						)
					}
				}
			}
		}
		val ready = state.readyToImportCount
		val doneMode = step == Step.DONE
		val activeName = state.activeSource?.getTitle(context)
		TrackerBottomBar(
			text = when {
				doneMode -> stringResource(R.string.done)
				activeName != null -> "Import $ready from $activeName"
				else -> stringResource(R.string.tracker_import_action, ready)
			},
			enabled = doneMode || (ready > 0 && editable),
			onClick = if (doneMode) actions.onFinish else actions.onImport,
		)
	}

	val pickerRow = pickerKey?.let { k -> state.matches.firstOrNull { it.key == k } }
	if (pickerRow != null) {
		val isBook = pickerRow.isBook
		key(pickerRow.key) {
			TrackerPickerSheet(
				title = if (pickerRow.matchedManga != null) TrackerUiText.CHANGE_SOURCE else TrackerUiText.PICK_SOURCE,
				subtitle = pickerRow.entry.title,
				initialQuery = pickerRow.entry.title,
				initialItems = pickerRow.candidates,
				itemKey = { it.id },
				search = { q -> actions.searchSources(q, isBook) },
				onPick = { chosen ->
					actions.onManualSource(pickerRow.key, chosen)
					pickerKey = null
				},
				onDismiss = { pickerKey = null },
			) { manga ->
				SourceCandidateRow(manga, sourceTitle = manga.source.getTitle(context))
			}
		}
	}
}

@Composable
private fun CategoryRow(state: UiState, enabled: Boolean, onSelect: (Long) -> Unit) {
	val cs = MaterialTheme.colorScheme
	Column(Modifier.fillMaxWidth()) {
		Text(
			TrackerUiText.ADD_TO,
			style = MaterialTheme.typography.labelLarge,
			color = cs.onSurfaceVariant,
			modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
		)
		Row(
			Modifier
				.fillMaxWidth()
				.horizontalScroll(rememberScrollState())
				.padding(horizontal = 16.dp, vertical = 4.dp),
			horizontalArrangement = Arrangement.spacedBy(8.dp),
		) {
			val hasDedicated = state.categories.any {
				it.title.equals(TrackerImportViewModel.TRACKER_IMPORT_CATEGORY_TITLE, ignoreCase = true)
			}
			if (!hasDedicated) {
				val selected = state.selectedCategoryId == TrackerImportViewModel.CATEGORY_TRACKER_IMPORT
				FilterChip(
					selected = selected,
					onClick = { onSelect(TrackerImportViewModel.CATEGORY_TRACKER_IMPORT) },
					enabled = enabled,
					shape = CircleShape,
					label = { Text(TrackerImportViewModel.TRACKER_IMPORT_CATEGORY_TITLE, maxLines = 1) },
					leadingIcon = if (selected) {
						{ Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
					} else {
						null
					},
					colors = FilterChipDefaults.filterChipColors(
						selectedContainerColor = cs.primary,
						selectedLabelColor = cs.onPrimary,
						selectedLeadingIconColor = cs.onPrimary,
					),
				)
			}
			for (category in state.categories) {
				val selected = category.id == state.selectedCategoryId
				FilterChip(
					selected = selected,
					onClick = { onSelect(category.id) },
					enabled = enabled,
					shape = CircleShape,
					label = { Text(category.title, maxLines = 1) },
					leadingIcon = if (selected) {
						{ Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
					} else {
						null
					},
					colors = FilterChipDefaults.filterChipColors(
						selectedContainerColor = cs.primary,
						selectedLabelColor = cs.onPrimary,
						selectedLeadingIconColor = cs.onPrimary,
					),
				)
			}
		}
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MatchCard(
	row: MatchRowUi,
	enabled: Boolean,
	onToggle: () -> Unit,
	onPick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val context = LocalContext.current
	val entry = row.entry
	val manga = row.matchedManga
	val imported = row.status == MatchRowStatus.IMPORTED
	TrackerCard {
		Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 14.dp, bottom = 14.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				TrackerCover(entry.coverUrl, null, entry.title)
				Spacer(Modifier.width(12.dp))
				Column(Modifier.weight(1f)) {
					Text(
						entry.title,
						style = MaterialTheme.typography.titleMedium,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
					val status = entry.status
					Spacer(Modifier.height(6.dp))
					FlowRow(
						horizontalArrangement = Arrangement.spacedBy(6.dp),
						verticalArrangement = Arrangement.spacedBy(6.dp),
					) {
						for (svc in row.services) {
							TrackerServiceLabel(svc)
						}
						if (status != null) {
							TrackerHuePill(stringResource(status.labelRes()), status.hue())
						}
						if (row.maxChaptersRead > 0) {
							TrackerChapterBadge(row.maxChaptersRead)
						}
					}
				}
				when {
					imported -> Icon(
						Icons.Rounded.CheckCircle,
						contentDescription = TrackerUiText.IMPORTED,
						tint = trackerAccent(WrapHue.EMERALD),
						modifier = Modifier
							.padding(12.dp)
							.size(24.dp),
					)

					manga != null -> Checkbox(checked = row.isSelected, onCheckedChange = { onToggle() }, enabled = enabled)
				}
			}
			TrackerMatchConnector()
			if (manga != null) {
				Row(verticalAlignment = Alignment.CenterVertically) {
					TrackerCover(manga.coverUrl, manga.source, manga.title)
					Spacer(Modifier.width(12.dp))
					Column(Modifier.weight(1f)) {
						Text(
							manga.title,
							style = MaterialTheme.typography.titleSmall,
							maxLines = 2,
							overflow = TextOverflow.Ellipsis,
						)
						Spacer(Modifier.height(6.dp))
						FlowRow(
							horizontalArrangement = Arrangement.spacedBy(6.dp),
							verticalArrangement = Arrangement.spacedBy(6.dp),
						) {
							SourceChip(manga.source.getTitle(context))
							if (imported) {
								TrackerHuePill(TrackerUiText.IMPORTED, WrapHue.EMERALD, Icons.Rounded.CheckCircle)
							}
						}
					}
				}
			} else {
				Text(
					TrackerUiText.NO_SOURCE_MATCH,
					style = MaterialTheme.typography.bodyMedium,
					color = cs.onSurfaceVariant,
					modifier = Modifier.padding(end = 8.dp),
				)
			}
			val error = row.errorMessage
			if (error != null) {
				Spacer(Modifier.height(8.dp))
				Text(
					error,
					style = MaterialTheme.typography.bodySmall,
					color = cs.error,
					modifier = Modifier.padding(end = 8.dp),
				)
			}
			if (!imported) {
				Spacer(Modifier.height(12.dp))
				val label = if (manga != null) TrackerUiText.CHANGE_SOURCE else TrackerUiText.PICK_SOURCE
				if (manga != null) {
					OutlinedButton(
						onClick = onPick,
						enabled = enabled,
						shape = CircleShape,
						modifier = Modifier
							.fillMaxWidth()
							.padding(end = 8.dp)
							.heightIn(min = 44.dp),
					) {
						Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
					}
				} else {
					FilledTonalButton(
						onClick = onPick,
						enabled = enabled,
						shape = CircleShape,
						modifier = Modifier
							.fillMaxWidth()
							.padding(end = 8.dp)
							.heightIn(min = 44.dp),
					) {
						Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
						Spacer(Modifier.width(8.dp))
						Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
					}
				}
			}
		}
	}
}

@Composable
private fun SourceChip(title: String) {
	val cs = MaterialTheme.colorScheme
	Surface(shape = CircleShape, color = cs.tertiaryContainer, contentColor = cs.onTertiaryContainer) {
		Text(
			title,
			style = MaterialTheme.typography.labelMedium,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
		)
	}
}

@Composable
private fun SourceCandidateRow(manga: Manga, sourceTitle: String) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		TrackerCover(manga.coverUrl, manga.source, manga.title)
		Spacer(Modifier.width(12.dp))
		Column(Modifier.weight(1f)) {
			Text(
				manga.title,
				style = MaterialTheme.typography.titleMedium,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
			)
			Spacer(Modifier.height(8.dp))
			SourceChip(sourceTitle)
		}
	}
}

// endregion
