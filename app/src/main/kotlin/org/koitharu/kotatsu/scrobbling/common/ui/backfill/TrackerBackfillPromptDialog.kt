package org.koitharu.kotatsu.scrobbling.common.ui.backfill

import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerBackfillPlanner
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.Reveal
import org.koitharu.kotatsu.wrap.ui.common.WrapHue
import javax.inject.Inject

/**
 * The label under the count in the header. English only for now, like the rest of the prompt's
 * strings; move it to strings.xml together with them when the prompt is translated.
 */
private const val UNLINKED_LABEL = "unlinked series ready"

/**
 * The one-time offer to link the series already in the library, shown once a tracker is connected
 * and unlinked series are found. "Later" leaves it armed; reviewing or "Don't ask again" retires it.
 */
@AndroidEntryPoint
class TrackerBackfillPromptDialog : DialogFragment() {

	@Inject
	lateinit var settings: AppSettings

	private val unlinkedCount: Int
		get() = requireArguments().getInt(ARG_COUNT)

	private val service: ScrobblerService?
		get() {
			val id = requireArguments().getInt(ARG_SERVICE_ID, -1)
			return ScrobblerService.entries.firstOrNull { it.id == id }
		}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setStyle(STYLE_NO_TITLE, 0)
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
		super.onCreateDialog(savedInstanceState).apply {
			setCanceledOnTouchOutside(true)
		}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		val count = unlinkedCount
		val target = service
		setContent {
			WrapTheme {
				BackfillPromptCard(
					unlinkedCount = count,
					service = target,
					onReview = ::openReview,
					onLater = ::dismissAllowingStateLoss,
					onDontAsk = ::neverAskAgain,
				)
			}
		}
	}

	override fun onStart() {
		super.onStart()
		// The card draws its own shape and margins; the window only spans the width and dims behind.
		dialog?.window?.run {
			setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
			setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
			setDimAmount(DIM_AMOUNT)
		}
	}

	private fun openReview() {
		settings.isBackfillPrompted = true
		// Taken before dismissing: once detached, the fragment has no context to start from.
		val host = activity
		val target = service
		dismissAllowingStateLoss()
		if (host != null) {
			host.startActivity(TrackerBackfillActivity.newIntent(host, target))
		}
	}

	private fun neverAskAgain() {
		settings.isBackfillPrompted = true
		dismissAllowingStateLoss()
	}

	companion object {

		private const val TAG = "tracker_backfill_prompt"
		private const val ARG_COUNT = "unlinked_count"
		private const val ARG_SERVICE_ID = "service_id"
		private const val DIM_AMOUNT = 0.6f

		fun show(fm: FragmentManager, unlinkedCount: Int, serviceId: Int) {
			if (fm.findFragmentByTag(TAG) == null && !fm.isStateSaved) {
				TrackerBackfillPromptDialog().apply {
					arguments = bundleOf(ARG_COUNT to unlinkedCount, ARG_SERVICE_ID to serviceId)
				}.show(fm, TAG)
			}
		}
	}
}

/**
 * A centred card: a cobalt header naming the connected tracker, with the number of unlinked series
 * as its centrepiece, then the question, one full-width way in and the two ways out.
 */
@Composable
private fun BackfillPromptCard(
	unlinkedCount: Int,
	service: ScrobblerService?,
	onReview: () -> Unit,
	onLater: () -> Unit,
	onDontAsk: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val dark = isTrackerDark()
	val hue = WrapHue.COBALT
	val band = Color(hue.surface(dark))
	val ink = Color(hue.onSurface(dark))
	// Vivid on light surfaces, pastel on dark ones: both pairs pass 4.5:1 by construction.
	val accent = Color(if (dark) hue.pastel else hue.vivid)
	val onAccent = Color(if (dark) hue.onPastel else hue.onVivid)
	Box(
		Modifier
			.fillMaxWidth()
			.verticalScroll(rememberScrollState())
			// The window spans the screen's width, so the margin beside the card counts as "outside".
			.pointerInput(onLater) { detectTapGestures(onTap = { onLater() }) }
			.padding(horizontal = 20.dp, vertical = 24.dp),
		contentAlignment = Alignment.Center,
	) {
		Reveal(Unit, offsetY = 40.dp, fromScale = 0.9f) {
			Surface(
				shape = RoundedCornerShape(32.dp),
				color = cs.surfaceContainerHigh,
				contentColor = cs.onSurface,
				shadowElevation = 8.dp,
				// On AMOLED the card's container can be as black as the dimmed screen behind it.
				border = if (dark) BorderStroke(1.dp, cs.outlineVariant) else null,
				modifier = Modifier
					.widthIn(max = 400.dp)
					.fillMaxWidth()
					// Swallow taps on the card itself so only the space around it dismisses.
					.pointerInput(Unit) { detectTapGestures { } },
			) {
				Column {
					Column(
						Modifier
							.fillMaxWidth()
							.background(band)
							.padding(bottom = 22.dp),
						horizontalAlignment = Alignment.CenterHorizontally,
					) {
						// SpaceBetween keeps the close button at the far end however short the tracker's name
						// is; the non-filling weight lets a long name ellipsize instead of pushing it off.
						Row(
							Modifier
								.fillMaxWidth()
								.padding(start = 16.dp, end = 4.dp, top = 8.dp),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically,
						) {
							Reveal(
								Unit,
								modifier = Modifier.weight(1f, fill = false),
								delayMillis = 120,
								offsetY = 8.dp,
								fromScale = 0.8f,
							) {
								TrackerPill(service = service, ink = ink)
							}
							Spacer(Modifier.width(8.dp))
							IconButton(onClick = onLater) {
								Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = ink)
							}
						}
						Spacer(Modifier.height(2.dp))
						Reveal(Unit, delayMillis = 180, offsetY = 12.dp, fromScale = 0.85f) {
							UnlinkedHero(count = unlinkedCount, ink = ink)
						}
					}
					Column(
						Modifier
							.fillMaxWidth()
							.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 12.dp),
						horizontalAlignment = Alignment.CenterHorizontally,
					) {
						Text(
							stringResource(R.string.tracker_backfill_prompt_title),
							style = MaterialTheme.typography.headlineSmall,
							color = cs.onSurface,
							textAlign = TextAlign.Center,
							modifier = Modifier.fillMaxWidth(),
						)
						Spacer(Modifier.height(8.dp))
						Text(
							stringResource(R.string.tracker_backfill_prompt_text, unlinkedCount),
							style = MaterialTheme.typography.bodyMedium,
							color = cs.onSurfaceVariant,
							textAlign = TextAlign.Center,
							modifier = Modifier.fillMaxWidth(),
						)
						Spacer(Modifier.height(24.dp))
						Button(
							onClick = onReview,
							shape = CircleShape,
							colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = onAccent),
							contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
							modifier = Modifier
								.fillMaxWidth()
								.heightIn(min = 56.dp),
						) {
							Text(
								stringResource(R.string.tracker_backfill_review),
								style = MaterialTheme.typography.titleMedium,
								textAlign = TextAlign.Center,
							)
						}
						Spacer(Modifier.height(4.dp))
						Row(
							Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(8.dp),
							verticalAlignment = Alignment.CenterVertically,
						) {
							TextButton(onClick = onLater, modifier = Modifier.weight(1f)) {
								Text(
									stringResource(R.string.tracker_backfill_later),
									style = MaterialTheme.typography.labelLarge,
									color = accent,
									textAlign = TextAlign.Center,
								)
							}
							TextButton(onClick = onDontAsk, modifier = Modifier.weight(1f)) {
								Text(
									stringResource(R.string.tracker_backfill_dont_ask),
									style = MaterialTheme.typography.labelLarge,
									color = cs.onSurfaceVariant,
									textAlign = TextAlign.Center,
								)
							}
						}
					}
				}
			}
		}
	}
}

/**
 * The connected tracker as one quiet pill on the band: its mark and its name, or the plain sync mark
 * and "Tracking" when the tracker isn't known. Only ever one icon, so the test tracker (whose mark is
 * the sync glyph itself) doesn't show it twice.
 */
@Composable
private fun TrackerPill(service: ScrobblerService?, ink: Color, modifier: Modifier = Modifier) {
	Surface(
		shape = CircleShape,
		color = ink.copy(alpha = 0.14f),
		contentColor = ink,
		modifier = modifier,
	) {
		Row(
			Modifier.padding(start = 10.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			if (service != null) {
				TrackerServiceIcon(service, Modifier.size(18.dp))
			} else {
				Icon(painterResource(R.drawable.ic_sync), contentDescription = null, modifier = Modifier.size(18.dp))
			}
			Spacer(Modifier.width(8.dp))
			Text(
				stringResource(service?.titleResId ?: R.string.tracking),
				style = MaterialTheme.typography.titleSmall,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
	}
}

/**
 * The header's centrepiece: the number of unlinked series, large and tabular on a marigold pill that
 * pops off the cobalt, with what it counts written right under it. The planner stops at
 * [TrackerBackfillPlanner.MAX_BACKFILL_ITEMS], so a full batch reads "120+" rather than an exact total.
 */
@Composable
private fun UnlinkedHero(count: Int, ink: Color) {
	val sun = WrapHue.MARIGOLD
	val shown = if (count >= TrackerBackfillPlanner.MAX_BACKFILL_ITEMS) "$count+" else count.toString()
	Column(
		// Read as one phrase by screen readers: "120 unlinked series ready".
		Modifier
			.padding(horizontal = 24.dp)
			.semantics(mergeDescendants = true) { },
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		Surface(shape = CircleShape, color = Color(sun.pastel), contentColor = Color(sun.onPastel)) {
			Text(
				shown,
				style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
				maxLines = 1,
				modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
			)
		}
		Spacer(Modifier.height(10.dp))
		Text(
			UNLINKED_LABEL,
			style = MaterialTheme.typography.titleSmall,
			color = ink,
			textAlign = TextAlign.Center,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
	}
}
