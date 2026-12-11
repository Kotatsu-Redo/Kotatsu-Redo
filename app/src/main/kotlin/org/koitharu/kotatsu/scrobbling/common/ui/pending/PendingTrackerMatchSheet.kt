package org.koitharu.kotatsu.scrobbling.common.ui.pending

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.ScrobblerCandidateRow
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerCard
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerSearchField
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerServiceIcon
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import javax.inject.Inject

/**
 * Asks which tracker entry a series is when auto-tracking could not decide on its own. A
 * transparent full-screen dialog hosts the Compose modal sheet, which brings its own scrim.
 */
@AndroidEntryPoint
class PendingTrackerMatchSheet : DialogFragment() {

	private val viewModel: PendingTrackerMatchViewModel by viewModels()

	@Inject
	lateinit var imageLoader: ImageLoader

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setStyle(STYLE_NO_TITLE, 0)
		val state = viewModel.uiState.value
		// Also after process death, when the restored fragment has a fresh view model.
		if (state.pending == null && !state.isDone) {
			val args = requireArguments()
			viewModel.load(args.getLong(ARG_MANGA_ID), args.getInt(ARG_SERVICE_ID))
		}
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		val covers = WrapCovers(requireContext().applicationContext, imageLoader)
		return ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				CompositionLocalProvider(LocalWrapCovers provides covers) {
					WrapTheme {
						val state by viewModel.uiState.collectAsState()
						PendingTrackerMatchContent(
							state = state,
							onQueryChange = viewModel::updateQuery,
							onSearch = viewModel::search,
							onLink = viewModel::linkCandidate,
							onSkip = viewModel::skipSeries,
							onNotNow = viewModel::dismissForNow,
							onFinished = ::dismissAllowingStateLoss,
						)
					}
				}
			}
		}
	}

	override fun onStart() {
		super.onStart()
		// The sheet draws its own scrim in its own window; this one only needs to stay out of the way.
		dialog?.window?.run {
			setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
			setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
			clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
		}
	}

	companion object {

		private const val TAG = "pending_tracker_match"
		const val ARG_MANGA_ID = "manga_id"
		const val ARG_SERVICE_ID = "service_id"

		fun show(fm: FragmentManager, mangaId: Long, serviceId: Int) {
			if (fm.findFragmentByTag(TAG) == null && !fm.isStateSaved) {
				PendingTrackerMatchSheet().apply {
					arguments = bundleOf(ARG_MANGA_ID to mangaId, ARG_SERVICE_ID to serviceId)
				}.show(fm, TAG)
			}
		}
	}
}

private const val LIVE_SEARCH_DEBOUNCE_MS = 700L
private const val LIVE_SEARCH_MIN_QUERY = 2

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PendingTrackerMatchContent(
	state: PendingTrackerMatchViewModel.UiState,
	onQueryChange: (String) -> Unit,
	onSearch: () -> Unit,
	onLink: (ScrobblerManga) -> Unit,
	onSkip: () -> Unit,
	onNotNow: () -> Unit,
	onFinished: () -> Unit,
) {
	val pending = state.pending
	val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

	LaunchedEffect(state.isDone) {
		if (state.isDone) {
			try {
				sheetState.hide()
			} finally {
				onFinished()
			}
		}
	}
	if (pending == null) return

	val cs = MaterialTheme.colorScheme
	val service = pending.service
	val serviceTitle = service?.let { stringResource(it.titleResId) }.orEmpty()
	// The view model only says that a link is running; remember which card started it.
	var linkingId by rememberSaveable { mutableStateOf<Long?>(null) }
	var edited by remember { mutableStateOf(false) }
	var lastSearched by remember { mutableStateOf(state.query.trim()) }
	val search = {
		lastSearched = state.query.trim()
		onSearch()
	}
	LaunchedEffect(state.query, edited) {
		val q = state.query.trim()
		if (!edited || q.length < LIVE_SEARCH_MIN_QUERY || q == lastSearched) return@LaunchedEffect
		delay(LIVE_SEARCH_DEBOUNCE_MS)
		// The search action may have sent this query while we waited.
		if (q != lastSearched) search()
	}

	ModalBottomSheet(
		onDismissRequest = { if (!state.isDone) onNotNow() },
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
				Row(verticalAlignment = Alignment.CenterVertically) {
					if (service != null) {
						ServiceBadge(service, serviceTitle)
					}
					Spacer(Modifier.weight(1f))
					IconButton(onClick = onNotNow, enabled = !state.isLinking) {
						Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close))
					}
				}
				Spacer(Modifier.height(12.dp))
				Text(
					stringResource(R.string.tracker_pending_title, serviceTitle),
					style = MaterialTheme.typography.headlineSmall,
				)
				Spacer(Modifier.height(6.dp))
				Text(
					stringResource(R.string.tracker_pending_subtitle, pending.mangaTitle),
					style = MaterialTheme.typography.bodyMedium,
					color = cs.onSurfaceVariant,
				)
				Spacer(Modifier.height(16.dp))
				TrackerSearchField(
					query = state.query,
					onQueryChange = {
						edited = true
						onQueryChange(it)
					},
					onSearch = search,
					isSearching = state.isSearching,
				)
				val error = state.errorMessage
				if (error != null) {
					Spacer(Modifier.height(8.dp))
					Text(error, style = MaterialTheme.typography.bodySmall, color = cs.error)
				}
			}
			Spacer(Modifier.height(12.dp))
			if (state.candidates.isEmpty() && !state.isSearching) {
				Text(
					stringResource(R.string.nothing_found),
					style = MaterialTheme.typography.bodyMedium,
					color = cs.onSurfaceVariant,
					textAlign = TextAlign.Center,
					modifier = Modifier
						.fillMaxWidth()
						.padding(horizontal = 24.dp, vertical = 28.dp),
				)
			}
			LazyColumn(
				modifier = Modifier.weight(1f, fill = false),
				contentPadding = PaddingValues(horizontal = 16.dp),
				verticalArrangement = Arrangement.spacedBy(8.dp),
			) {
				items(state.candidates.distinctBy { it.id }, key = { it.id }) { candidate ->
					CandidateCard(
						candidate = candidate,
						isLinking = state.isLinking && linkingId == candidate.id,
						enabled = !state.isLinking,
						onClick = {
							linkingId = candidate.id
							onLink(candidate)
						},
					)
				}
			}
			// Wraps onto two lines when a translation or large font no longer fits beside each other.
			FlowRow(
				Modifier
					.fillMaxWidth()
					.padding(start = 12.dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
				horizontalArrangement = Arrangement.SpaceBetween,
				verticalArrangement = Arrangement.spacedBy(4.dp),
			) {
				TextButton(onClick = onSkip, enabled = !state.isLinking) {
					Text(stringResource(R.string.tracker_pending_skip), style = MaterialTheme.typography.labelLarge)
				}
				FilledTonalButton(onClick = onNotNow, enabled = !state.isLinking, shape = CircleShape) {
					Text(stringResource(R.string.wrap_not_now), style = MaterialTheme.typography.labelLarge)
				}
			}
		}
	}
}

/** The tracker's logo in a tonal circle beside its name on a pill. */
@Composable
private fun ServiceBadge(service: ScrobblerService, title: String) {
	val cs = MaterialTheme.colorScheme
	Surface(shape = CircleShape, color = cs.primaryContainer, contentColor = cs.onPrimaryContainer) {
		Row(
			Modifier.padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Surface(shape = CircleShape, color = cs.primary, contentColor = cs.onPrimary) {
				Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
					TrackerServiceIcon(service, Modifier.size(18.dp))
				}
			}
			Spacer(Modifier.width(8.dp))
			Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1)
		}
	}
}

@Composable
private fun CandidateCard(
	candidate: ScrobblerManga,
	isLinking: Boolean,
	enabled: Boolean,
	onClick: () -> Unit,
) {
	TrackerCard(
		modifier = Modifier
			.clip(RoundedCornerShape(20.dp))
			.clickable(enabled = enabled, onClick = onClick),
		highlighted = candidate.isBestMatch,
	) {
		Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
			Box(Modifier.weight(1f)) {
				ScrobblerCandidateRow(candidate, service = null)
			}
			Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
				if (isLinking) {
					CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
				} else {
					Icon(
						Icons.AutoMirrored.Rounded.KeyboardArrowRight,
						contentDescription = null,
						tint = MaterialTheme.colorScheme.onSurfaceVariant,
					)
				}
			}
		}
	}
}
