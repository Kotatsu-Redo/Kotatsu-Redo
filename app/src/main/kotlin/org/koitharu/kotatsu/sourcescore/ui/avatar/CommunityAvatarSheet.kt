package org.koitharu.kotatsu.sourcescore.ui.avatar

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sourcescore.data.CommunityApi
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.data.isSupporterRequired
import org.koitharu.kotatsu.sourcescore.ui.CommunityOnboardingDialog
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import javax.inject.Inject

private val CrownGold = Color(0xFFFFCF60)
private val CrownInk = Color(0xFF1E1B24)

private enum class AvatarSaveOutcome { Saved, SupporterRequired }

/**
 * Material 3 Compose bottom sheet ("Pick & Personalize") for customizing the reader's safe
 * geometric profile picture, including supporter-exclusive frames, universal head crown, palettes,
 * accessories, and exclusive avatar families.
 *
 * Used in three places:
 * - [MODE_EDIT]: updating the avatar from Community settings
 * - [MODE_ONBOARDING]: choosing an initial avatar right after turning Community features on
 * - [MODE_PROMPT]: one-time welcome popup for existing community users after updating the app
 */
@AndroidEntryPoint
class CommunityAvatarSheet : DialogFragment() {

	@Inject
	lateinit var settings: CommunitySettings

	@Inject
	lateinit var api: CommunityApi

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setStyle(STYLE_NO_TITLE, 0)
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		val mode = arguments?.getInt(ARG_MODE, MODE_EDIT) ?: MODE_EDIT
		val initialSpec = AvatarCodec.decode(settings.avatar) ?: AvatarCodec.Default
		val displayAuthor = settings.nickname?.takeIf { it.isNotBlank() } ?: "reader"

		return ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				var isSupporter by remember { mutableStateOf(settings.isSupporter) }

				// Silently refresh supporter entitlement when opening the sheet so a freshly
				// granted supporter unlocks immediately without needing an app restart.
				LaunchedEffect(Unit) {
					if (settings.isEnabled && settings.isRegistered) {
						val remote = runCatchingCancellable {
							withContext(Dispatchers.Default) { api.hello() }
						}.getOrNull()
						if (remote != null) {
							isSupporter = remote.isSupporter
						}
					}
				}

				WrapTheme {
					AvatarPickerSheetContent(
						mode = mode,
						initialSpec = initialSpec,
						displayAuthor = displayAuthor,
						isSupporter = isSupporter,
						onSave = { spec ->
							val outcome = saveAvatar(spec)
							if (outcome == AvatarSaveOutcome.SupporterRequired) {
								isSupporter = false
							}
							outcome
						},
						onOpenSponsor = {
							router.openExternalBrowser(
								CommunityOnboardingDialog.SPONSOR_URL,
								getString(R.string.community_sponsor),
							)
						},
						onDismiss = {
							if (mode == MODE_PROMPT || mode == MODE_ONBOARDING) {
								settings.hasSeenAvatarPrompt = true
							}
							dismissAllowingStateLoss()
						},
					)
				}
			}
		}
	}

	override fun onStart() {
		super.onStart()
		dialog?.window?.run {
			setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
			setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
			clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
		}
	}

	private suspend fun saveAvatar(spec: AvatarSpec): AvatarSaveOutcome {
		val encoded = spec.encode()
		val result = runCatchingCancellable {
			withContext(Dispatchers.Default) { api.setAvatar(encoded) }
		}
		if (result.isSuccess) {
			settings.avatar = encoded
			settings.syncedAvatar = encoded
			settings.hasSeenAvatarPrompt = true
			setFragmentResult(REQUEST_KEY, bundleOf(RESULT_AVATAR to encoded))
			dismissAllowingStateLoss()
			return AvatarSaveOutcome.Saved
		}

		val error = result.exceptionOrNull()
		if (error?.isSupporterRequired() == true) {
			settings.isSupporter = false
			context?.let {
				Toast.makeText(it, R.string.community_avatar_supporter_removed, Toast.LENGTH_LONG).show()
			}
			return AvatarSaveOutcome.SupporterRequired
		}

		error?.printStackTraceDebug()
		// Offline or server temporarily unreachable: only queue permitted selections locally so
		// non-supporter codes never get stuck in a retry loop.
		if (!spec.requiresSupporter || settings.isSupporter) {
			settings.avatar = encoded
			settings.hasSeenAvatarPrompt = true
			context?.let {
				Toast.makeText(it, R.string.community_avatar_pending, Toast.LENGTH_SHORT).show()
			}
			setFragmentResult(REQUEST_KEY, bundleOf(RESULT_AVATAR to encoded))
			dismissAllowingStateLoss()
			return AvatarSaveOutcome.Saved
		}
		return AvatarSaveOutcome.SupporterRequired
	}

	companion object {

		private const val TAG = "community_avatar_sheet"
		private const val ARG_MODE = "mode"

		const val REQUEST_KEY = "community_avatar_result"
		const val RESULT_AVATAR = "avatar"

		const val MODE_EDIT = 0
		const val MODE_ONBOARDING = 1
		const val MODE_PROMPT = 2

		fun show(fm: FragmentManager, mode: Int = MODE_EDIT) {
			if (fm.findFragmentByTag(TAG) != null || fm.isStateSaved) return
			CommunityAvatarSheet().apply {
				arguments = bundleOf(ARG_MODE to mode)
			}.show(fm, TAG)
		}
	}
}

private const val VIRTUAL_TAB_CROWN = -1
private const val VIRTUAL_TAB_FRAME = -2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AvatarPickerSheetContent(
	mode: Int,
	initialSpec: AvatarSpec,
	displayAuthor: String,
	isSupporter: Boolean,
	onSave: suspend (AvatarSpec) -> AvatarSaveOutcome,
	onOpenSponsor: () -> Unit,
	onDismiss: () -> Unit,
) {
	var isSaving by remember { mutableStateOf(false) }
	val sheetState = rememberModalBottomSheetState(
		skipPartiallyExpanded = true,
		confirmValueChange = { !isSaving },
	)
	val scope = rememberCoroutineScope()

	val initialDrafts = remember(initialSpec) {
		AvatarFamily.entries.associateWith { fam ->
			if (fam == initialSpec.family) initialSpec.state else fam.defaultState
		}
	}
	var currentFamily by remember { mutableStateOf(initialSpec.family) }
	var familyStates by remember { mutableStateOf(initialDrafts) }
	var hasCrown by remember { mutableStateOf(initialSpec.hasCrown) }
	var currentFrame by remember { mutableStateOf(initialSpec.frame) }
	var lastFreeSpec by remember {
		mutableStateOf(if (!initialSpec.requiresSupporter) initialSpec else AvatarCodec.Default)
	}

	val allInitialPresets = remember(initialSpec) {
		initialSpec.family.presets + initialSpec.family.supporterPresets
	}
	var isEditing by remember {
		mutableStateOf(
			mode == CommunityAvatarSheet.MODE_EDIT &&
				(initialSpec.frame != AvatarFrame.NONE ||
					allInitialPresets.none { it.state == initialSpec.state && it.hasCrown == initialSpec.hasCrown }),
		)
	}
	var activeTab by remember { mutableIntStateOf(0) }

	val currentState = familyStates[currentFamily] ?: currentFamily.defaultState
	val currentSpec = remember(currentFamily, currentState, hasCrown, currentFrame) {
		AvatarSpec(currentFamily, currentState, hasCrown = hasCrown, frame = currentFrame)
	}
	LaunchedEffect(currentSpec) {
		if (!currentSpec.requiresSupporter) {
			lastFreeSpec = currentSpec
		}
	}

	val openingState = initialDrafts[currentFamily] ?: currentFamily.defaultState
	val openingCrown = if (currentFamily == initialSpec.family) initialSpec.hasCrown else false
	val openingFrame = initialSpec.frame
	val canReset = currentState != openingState || hasCrown != openingCrown || currentFrame != openingFrame
	val isLockedPreview = !isSupporter && currentSpec.requiresSupporter

	fun updateCurrentState(next: List<Int>, nextCrown: Boolean = hasCrown) {
		if (isSaving) return
		familyStates = familyStates + (currentFamily to next)
		hasCrown = nextCrown
	}

	val cs = MaterialTheme.colorScheme

	ModalBottomSheet(
		onDismissRequest = { if (!isSaving) onDismiss() },
		sheetState = sheetState,
		shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
		containerColor = cs.surfaceContainerLow,
	) {
		BackHandler(enabled = isEditing && !isSaving) {
			isEditing = false
		}

		Column(
			modifier = Modifier
				.fillMaxWidth()
				.navigationBarsPadding(),
		) {
			// Header (mode-adapted)
			AvatarHeader(
				mode = mode,
				modifier = Modifier.padding(horizontal = 16.dp),
			)

			Spacer(Modifier.height(12.dp))

			// Anchored Hero Preview + Authentic Comment Preview (no username crown)
			AvatarPreviewRow(
				spec = currentSpec,
				displayAuthor = displayAuthor,
				modifier = Modifier.padding(horizontal = 16.dp),
			)

			Spacer(Modifier.height(12.dp))

			// Scrollable family selector pill (adapts cleanly across screen widths and font scales)
			FamilySegments(
				selected = currentFamily,
				enabled = !isSaving,
				onSelect = { family ->
					if (family != currentFamily) {
						currentFamily = family
						if (activeTab >= 0) {
							activeTab = activeTab.coerceIn(0, family.layers.lastIndex)
						}
					}
				},
				modifier = Modifier.padding(horizontal = 16.dp),
			)

			Spacer(Modifier.height(10.dp))

			// Dynamic workspace: Presets Gallery <-> Personalize Layer Editor
			Column(
				modifier = Modifier
					.weight(1f, fill = false)
					.fillMaxWidth()
					.verticalScroll(rememberScrollState())
					.padding(horizontal = 16.dp)
					.padding(bottom = 12.dp),
			) {
				AnimatedContent(
					targetState = isEditing,
					transitionSpec = {
						val dir = if (targetState) 1 else -1
						(fadeIn(tween(180)) + slideInHorizontally(tween(180)) { dir * it / 6 })
							.togetherWith(
								fadeOut(tween(140)) + slideOutHorizontally(tween(140)) { -dir * it / 6 },
							)
					},
					label = "avatarWorkspaceMode",
				) { editing ->
					if (!editing) {
						PresetGallery(
							family = currentFamily,
							currentSpec = currentSpec,
							isSupporter = isSupporter,
							enabled = !isSaving,
							onSelectPreset = { preset ->
								updateCurrentState(preset.state, nextCrown = preset.hasCrown)
							},
							onShuffle = {
								val rand = AvatarCodec.random(currentFamily, allowSupporter = isSupporter)
								updateCurrentState(rand.state, nextCrown = if (isSupporter) hasCrown else false)
							},
							onEnterEdit = {
								activeTab = 0
								isEditing = true
							},
						)
					} else {
						LayerEditor(
							family = currentFamily,
							currentSpec = currentSpec,
							activeTab = activeTab,
							isSupporter = isSupporter,
							enabled = !isSaving,
							canReset = canReset,
							onBackToPresets = { isEditing = false },
							onSelectTab = { activeTab = it },
							onSelectOption = { layerIdx, optIdx ->
								updateCurrentState(currentSpec.withLayer(layerIdx, optIdx).state)
							},
							onSetCrown = { enabledCrown ->
								if (!isSaving) hasCrown = enabledCrown
							},
							onSetFrame = { frame ->
								if (!isSaving) currentFrame = frame
							},
							onShuffle = {
								val rand = AvatarCodec.random(currentFamily, allowSupporter = isSupporter)
								updateCurrentState(rand.state, nextCrown = if (isSupporter) hasCrown else false)
							},
							onReset = {
								if (!isSaving) {
									familyStates = familyStates + (currentFamily to openingState)
									hasCrown = openingCrown
									currentFrame = openingFrame
								}
							},
						)
					}
				}
			}

			// Calm inline supporter preview banner (shown only when a non-supporter previews locked perks)
			AnimatedVisibility(
				visible = isLockedPreview,
				enter = fadeIn(tween(160)) + expandVertically(),
				exit = fadeOut(tween(120)) + shrinkVertically(),
			) {
				SupporterPreviewBanner(
					enabled = !isSaving,
					onUseFree = {
						val free = currentSpec.toFreeEquivalent(lastFreeSpec)
						currentFamily = free.family
						familyStates = familyStates + (free.family to free.state)
						hasCrown = false
						currentFrame = AvatarFrame.NONE
						if (activeTab == VIRTUAL_TAB_CROWN || activeTab == VIRTUAL_TAB_FRAME) {
							activeTab = 0
						} else if (activeTab >= 0) {
							activeTab = activeTab.coerceIn(0, free.family.layers.lastIndex)
						}
					},
					onSupport = onOpenSponsor,
					modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
				)
			}

			// Anchored footer bar
			AvatarActionBar(
				mode = mode,
				isSaving = isSaving,
				canSave = !isLockedPreview,
				onDismiss = onDismiss,
				onSaveClick = {
					if (isSaving || isLockedPreview) return@AvatarActionBar
					isSaving = true
					val snapshot = currentSpec
					scope.launch {
						onSave(snapshot)
						isSaving = false
					}
				},
			)
		}
	}
}

@Composable
private fun AvatarHeader(
	mode: Int,
	modifier: Modifier = Modifier,
) {
	val titleRes = when (mode) {
		CommunityAvatarSheet.MODE_ONBOARDING -> R.string.community_avatar_onboarding_title
		CommunityAvatarSheet.MODE_PROMPT -> R.string.community_avatar_prompt_title
		else -> R.string.community_avatar_title
	}
	val showSubtitle = mode == CommunityAvatarSheet.MODE_ONBOARDING
	val titleStyle = if (mode == CommunityAvatarSheet.MODE_PROMPT) {
		MaterialTheme.typography.titleMedium
	} else {
		MaterialTheme.typography.titleLarge
	}

	Column(
		modifier = modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(4.dp),
	) {
		Text(
			text = stringResource(titleRes),
			style = titleStyle,
			color = MaterialTheme.colorScheme.onSurface,
		)
		if (showSubtitle) {
			Text(
				text = stringResource(R.string.community_avatar_onboarding_body),
				style = MaterialTheme.typography.bodySmall,
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		}
	}
}

@Composable
private fun AvatarPreviewRow(
	spec: AvatarSpec,
	displayAuthor: String,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val pulse = remember { Animatable(1f) }
	LaunchedEffect(spec) {
		pulse.snapTo(0.95f)
		pulse.animateTo(1f, animationSpec = WrapMotion.fastSpatial())
	}

	Surface(
		modifier = modifier.fillMaxWidth(),
		shape = RoundedCornerShape(24.dp),
		color = cs.surfaceContainer,
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.padding(12.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(12.dp),
		) {
			CommunityAvatar(
				spec = spec,
				modifier = Modifier
					.size(96.dp)
					.graphicsLayer {
						scaleX = pulse.value
						scaleY = pulse.value
					},
				showBorder = true,
			)

			// Authentic comment layout mirroring item_community_comment.xml (no username crown)
			Surface(
				modifier = Modifier.weight(1f),
				shape = RoundedCornerShape(20.dp),
				color = cs.surfaceContainerLow,
			) {
				Column(
					modifier = Modifier
						.fillMaxWidth()
						.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
				) {
					Row(
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(8.dp),
					) {
						CommunityAvatar(
							spec = spec,
							modifier = Modifier.size(32.dp),
							showBorder = true,
						)
						Text(
							text = displayAuthor,
							style = MaterialTheme.typography.labelLarge,
							color = cs.onSurface,
							maxLines = 1,
							overflow = TextOverflow.Ellipsis,
						)
					}
					Spacer(Modifier.height(6.dp))
					Text(
						text = stringResource(R.string.community_avatar_preview_comment),
						style = MaterialTheme.typography.bodyMedium,
						color = cs.onSurfaceVariant,
						maxLines = 2,
						overflow = TextOverflow.Ellipsis,
					)
				}
			}
		}
	}
}

/** Horizontally scrollable family pill so all families stay readable at 360dp and large font scales. */
@Composable
private fun FamilySegments(
	selected: AvatarFamily,
	enabled: Boolean,
	onSelect: (AvatarFamily) -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val scrollState = rememberScrollState()

	Row(
		modifier = modifier
			.fillMaxWidth()
			.clip(CircleShape)
			.background(cs.surfaceContainerHigh, CircleShape)
			.horizontalScroll(scrollState)
			.padding(4.dp),
		horizontalArrangement = Arrangement.spacedBy(4.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		AvatarFamily.entries.forEach { family ->
			val isSelected = family == selected
			val pillColor by animateColorAsState(
				targetValue = if (isSelected) cs.primary else Color.Transparent,
				animationSpec = WrapMotion.effects(),
				label = "familyPillBg",
			)
			val textColor by animateColorAsState(
				targetValue = if (isSelected) cs.onPrimary else cs.onSurfaceVariant,
				animationSpec = WrapMotion.effects(),
				label = "familyPillText",
			)
			Row(
				modifier = Modifier
					.heightIn(min = 42.dp)
					.clip(CircleShape)
					.background(pillColor, CircleShape)
					.selectable(
						selected = isSelected,
						enabled = enabled,
						role = Role.Tab,
						onClick = { onSelect(family) },
					)
					.padding(horizontal = 14.dp, vertical = 8.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(4.dp),
			) {
				Text(
					text = family.shortLabel,
					style = MaterialTheme.typography.labelMedium,
					fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
					color = textColor,
					maxLines = 1,
					softWrap = false,
				)
			}
		}
	}
}

@Composable
private fun PresetGallery(
	family: AvatarFamily,
	currentSpec: AvatarSpec,
	isSupporter: Boolean,
	enabled: Boolean,
	onSelectPreset: (AvatarPreset) -> Unit,
	onShuffle: () -> Unit,
	onEnterEdit: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	Column(
		modifier = Modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(8.dp),
	) {
		// Section toolbar
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.heightIn(min = 48.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.SpaceBetween,
		) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(6.dp),
			) {
				Text(
					text = stringResource(R.string.community_avatar_presets),
					style = MaterialTheme.typography.titleSmall,
					color = cs.onSurface,
				)
			}
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(4.dp),
			) {
				TextButton(
					enabled = enabled,
					onClick = onShuffle,
					contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
				) {
					Icon(
						painter = painterResource(R.drawable.ic_dice),
						contentDescription = null,
						modifier = Modifier.size(16.dp),
					)
					Spacer(Modifier.width(6.dp))
					Text(stringResource(R.string.community_avatar_shuffle))
				}
				FilledTonalButton(
					enabled = enabled,
					onClick = onEnterEdit,
					contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
				) {
					Icon(
						painter = painterResource(R.drawable.ic_edit),
						contentDescription = null,
						modifier = Modifier.size(16.dp),
					)
					Spacer(Modifier.width(6.dp))
					Text(stringResource(R.string.edit))
				}
			}
		}

		// Primary presets grid: 3x2 (6), 3+2 centered (5), 2x2 (4)
		PresetGridRows(
			family = family,
			presets = family.presets,
			currentSpec = currentSpec,
			showCrownBadge = false,
			enabled = enabled,
			onSelectPreset = onSelectPreset,
		)

		// Quiet Supporter collection row underneath free presets
		if (family.supporterPresets.isNotEmpty()) {
			Spacer(Modifier.height(4.dp))
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(6.dp),
				modifier = Modifier.padding(top = 2.dp),
			) {
				Icon(
					painter = painterResource(R.drawable.ic_crown),
					contentDescription = null,
					tint = CrownGold,
					modifier = Modifier.size(15.dp),
				)
				Text(
					text = stringResource(R.string.community_avatar_supporter_collection),
					style = MaterialTheme.typography.labelLarge,
					color = cs.onSurfaceVariant,
				)
			}
			PresetGridRows(
				family = family,
				presets = family.supporterPresets,
				currentSpec = currentSpec,
				showCrownBadge = !isSupporter,
				enabled = enabled,
				onSelectPreset = onSelectPreset,
			)
		}
	}
}

@Composable
private fun PresetGridRows(
	family: AvatarFamily,
	presets: List<AvatarPreset>,
	currentSpec: AvatarSpec,
	showCrownBadge: Boolean,
	enabled: Boolean,
	onSelectPreset: (AvatarPreset) -> Unit,
) {
	val columns = if (presets.size == 4) 2 else 3
	val avatarSize = if (columns == 2) 68.dp else 60.dp
	val rows = presets.chunked(columns)

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		rows.forEach { rowItems ->
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
			) {
				if (rowItems.size < columns) {
					Spacer(Modifier.weight(0.5f))
				}
				rowItems.forEach { preset ->
					val isSelected = currentSpec.state == preset.state && currentSpec.hasCrown == preset.hasCrown
					PresetCell(
						spec = AvatarSpec(
							family = family,
							state = preset.state,
							hasCrown = preset.hasCrown,
							frame = currentSpec.frame,
						),
						label = preset.name,
						selected = isSelected,
						showSupporterCrown = showCrownBadge,
						enabled = enabled,
						avatarSize = avatarSize,
						onClick = { onSelectPreset(preset) },
						modifier = Modifier.weight(1f),
					)
				}
				if (rowItems.size < columns) {
					Spacer(Modifier.weight(0.5f))
				}
			}
		}
	}
}

@Composable
private fun PresetCell(
	spec: AvatarSpec,
	label: String,
	selected: Boolean,
	showSupporterCrown: Boolean,
	enabled: Boolean,
	avatarSize: Dp,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val containerColor by animateColorAsState(
		targetValue = if (selected) cs.secondaryContainer else Color.Transparent,
		animationSpec = WrapMotion.effects(),
		label = "presetCellBg",
	)
	val shape = RoundedCornerShape(20.dp)

	Column(
		modifier = modifier
			.defaultMinSize(minHeight = 96.dp)
			.clip(shape)
			.background(containerColor, shape)
			.clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
			.semantics { this.selected = selected }
			.padding(horizontal = 6.dp, vertical = 10.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.spacedBy(6.dp),
	) {
		Box(contentAlignment = Alignment.Center) {
			Box(
				modifier = Modifier
					.then(
						if (selected) {
							Modifier
								.border(2.dp, cs.primary, CircleShape)
								.padding(3.dp)
						} else {
							Modifier.padding(3.dp)
						},
					),
				contentAlignment = Alignment.Center,
			) {
				CommunityAvatar(
					spec = spec,
					modifier = Modifier.size(avatarSize),
					showBorder = true,
				)
			}
			if (showSupporterCrown) {
				SupporterCornerBadge(
					modifier = Modifier.align(Alignment.TopEnd),
				)
			}
			if (selected) {
				Box(
					modifier = Modifier
						.align(Alignment.BottomEnd)
						.size(20.dp)
						.background(cs.primary, CircleShape)
						.border(1.5.dp, cs.secondaryContainer, CircleShape),
					contentAlignment = Alignment.Center,
				) {
					Icon(
						painter = painterResource(R.drawable.ic_check),
						contentDescription = null,
						tint = cs.onPrimary,
						modifier = Modifier.size(12.dp),
					)
				}
			}
		}

		Text(
			text = label,
			style = MaterialTheme.typography.labelMedium,
			fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
			color = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant,
			maxLines = 2,
			overflow = TextOverflow.Ellipsis,
			textAlign = TextAlign.Center,
		)
	}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayerEditor(
	family: AvatarFamily,
	currentSpec: AvatarSpec,
	activeTab: Int,
	isSupporter: Boolean,
	enabled: Boolean,
	canReset: Boolean,
	onBackToPresets: () -> Unit,
	onSelectTab: (Int) -> Unit,
	onSelectOption: (layerIndex: Int, optionIndex: Int) -> Unit,
	onSetCrown: (Boolean) -> Unit,
	onSetFrame: (AvatarFrame) -> Unit,
	onShuffle: () -> Unit,
	onReset: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val currentState = currentSpec.state

	Column(
		modifier = Modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(10.dp),
	) {
		// Section toolbar
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.heightIn(min = 48.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.SpaceBetween,
		) {
			TextButton(
				enabled = enabled,
				onClick = onBackToPresets,
				contentPadding = PaddingValues(start = 4.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
			) {
				Icon(
					painter = painterResource(R.drawable.ic_text_back),
					contentDescription = null,
					modifier = Modifier.size(18.dp),
				)
				Spacer(Modifier.width(4.dp))
				Text(stringResource(R.string.community_avatar_presets))
			}

			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(2.dp),
			) {
				TextButton(
					enabled = enabled,
					onClick = onShuffle,
					contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
				) {
					Icon(
						painter = painterResource(R.drawable.ic_dice),
						contentDescription = null,
						modifier = Modifier.size(16.dp),
					)
					Spacer(Modifier.width(6.dp))
					Text(stringResource(R.string.community_avatar_shuffle))
				}
				TextButton(
					enabled = enabled && canReset,
					onClick = onReset,
					contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
				) {
					Text(stringResource(R.string.reset))
				}
			}
		}

		// Compact wrapping FlowRow of layer names + orthogonal Crown & Frame supporter tabs
		FlowRow(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(6.dp),
			verticalArrangement = Arrangement.spacedBy(6.dp),
		) {
			family.layers.forEachIndexed { index, layer ->
				LayerChip(
					label = layer.name,
					selected = index == activeTab,
					showCrown = false,
					enabled = enabled,
					onClick = { onSelectTab(index) },
				)
			}
			LayerChip(
				label = stringResource(R.string.community_avatar_crown),
				selected = activeTab == VIRTUAL_TAB_CROWN,
				showCrown = true,
				enabled = enabled,
				onClick = { onSelectTab(VIRTUAL_TAB_CROWN) },
			)
			LayerChip(
				label = stringResource(R.string.community_avatar_frame),
				selected = activeTab == VIRTUAL_TAB_FRAME,
				showCrown = true,
				enabled = enabled,
				onClick = { onSelectTab(VIRTUAL_TAB_FRAME) },
			)
		}

		// Recessed active layer / crown / frame options panel
		Surface(
			modifier = Modifier.fillMaxWidth(),
			shape = RoundedCornerShape(20.dp),
			color = cs.surfaceContainerLowest,
		) {
			AnimatedContent(
				targetState = activeTab,
				transitionSpec = { fadeIn(tween(150)).togetherWith(fadeOut(tween(120))) },
				label = "activeLayerOptions",
			) { tab ->
				when (tab) {
					VIRTUAL_TAB_CROWN -> {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 12.dp, vertical = 12.dp),
							verticalArrangement = Arrangement.spacedBy(10.dp),
						) {
							Row(
								modifier = Modifier
									.fillMaxWidth()
									.padding(horizontal = 4.dp),
								horizontalArrangement = Arrangement.SpaceBetween,
								verticalAlignment = Alignment.CenterVertically,
							) {
								Text(
									text = stringResource(R.string.community_avatar_crown),
									style = MaterialTheme.typography.titleSmall,
									color = cs.onSurface,
								)
								Text(
									text = stringResource(
										if (currentSpec.hasCrown) R.string.community_avatar_crown_on else R.string.community_avatar_crown_off,
									),
									style = MaterialTheme.typography.bodySmall,
									color = cs.onSurfaceVariant,
								)
							}
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
							) {
								FeatureOptionCell(
									spec = currentSpec.copy(hasCrown = false),
									label = stringResource(R.string.community_avatar_crown_off),
									selected = !currentSpec.hasCrown,
									showSupporterCrown = false,
									enabled = enabled,
									onClick = { onSetCrown(false) },
									modifier = Modifier.weight(1f),
								)
								FeatureOptionCell(
									spec = currentSpec.copy(hasCrown = true),
									label = stringResource(R.string.community_avatar_crown_on),
									selected = currentSpec.hasCrown,
									showSupporterCrown = !isSupporter,
									enabled = enabled,
									onClick = { onSetCrown(true) },
									modifier = Modifier.weight(1f),
								)
							}
						}
					}

					VIRTUAL_TAB_FRAME -> {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 12.dp, vertical = 12.dp),
							verticalArrangement = Arrangement.spacedBy(10.dp),
						) {
							Row(
								modifier = Modifier
									.fillMaxWidth()
									.padding(horizontal = 4.dp),
								horizontalArrangement = Arrangement.SpaceBetween,
								verticalAlignment = Alignment.CenterVertically,
							) {
								Text(
									text = stringResource(R.string.community_avatar_frame),
									style = MaterialTheme.typography.titleSmall,
									color = cs.onSurface,
								)
								Text(
									text = currentSpec.frame.displayName,
									style = MaterialTheme.typography.bodySmall,
									color = cs.onSurfaceVariant,
								)
							}
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(6.dp),
							) {
								AvatarFrame.entries.forEach { frame ->
									FeatureOptionCell(
										spec = currentSpec.copy(frame = frame),
										label = frame.shortLabel,
										selected = currentSpec.frame == frame,
										showSupporterCrown = frame.requiresSupporter && !isSupporter,
										enabled = enabled,
										onClick = { onSetFrame(frame) },
										modifier = Modifier.weight(1f),
									)
								}
							}
						}
					}

					else -> {
						val safeIndex = tab.coerceIn(0, family.layers.lastIndex)
						val layer = family.layers[safeIndex]
						val selectedOpt = currentState[safeIndex]

						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 12.dp, vertical = 12.dp),
							verticalArrangement = Arrangement.spacedBy(10.dp),
						) {
							Row(
								modifier = Modifier
									.fillMaxWidth()
									.padding(horizontal = 4.dp),
								horizontalArrangement = Arrangement.SpaceBetween,
								verticalAlignment = Alignment.CenterVertically,
							) {
								Text(
									text = layer.name,
									style = MaterialTheme.typography.titleSmall,
									color = cs.onSurface,
								)
								Text(
									text = layer.options[selectedOpt],
									style = MaterialTheme.typography.bodySmall,
									color = cs.onSurfaceVariant,
								)
							}

							if (safeIndex == 0) {
								PaletteSwatchSection(
									family = family,
									layer = layer,
									selectedIndex = selectedOpt,
									isSupporter = isSupporter,
									enabled = enabled,
									onSelect = { onSelectOption(0, it) },
								)
							} else {
								FeatureOptionGrid(
									currentSpec = currentSpec,
									layerIndex = safeIndex,
									layer = layer,
									selectedIndex = selectedOpt,
									isSupporter = isSupporter,
									enabled = enabled,
									onSelect = { onSelectOption(safeIndex, it) },
								)
							}
						}
					}
				}
			}
		}
	}
}

@Composable
private fun LayerChip(
	label: String,
	selected: Boolean,
	showCrown: Boolean,
	enabled: Boolean,
	onClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val bg by animateColorAsState(
		targetValue = if (selected) cs.secondaryContainer else cs.surfaceContainerHigh,
		animationSpec = WrapMotion.effects(),
		label = "layerChipBg",
	)
	val shape = RoundedCornerShape(12.dp)
	Surface(
		onClick = onClick,
		enabled = enabled,
		shape = shape,
		color = bg,
		border = if (selected) BorderStroke(1.5.dp, cs.primary) else null,
		modifier = Modifier.heightIn(min = 38.dp),
	) {
		Row(
			modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(4.dp),
		) {
			Text(
				text = label,
				style = MaterialTheme.typography.labelMedium,
				fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
				color = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant,
				maxLines = 1,
			)
			if (showCrown) {
				Icon(
					painter = painterResource(R.drawable.ic_crown),
					contentDescription = null,
					tint = CrownGold,
					modifier = Modifier.size(13.dp),
				)
			}
		}
	}
}

@Composable
private fun PaletteSwatchSection(
	family: AvatarFamily,
	layer: AvatarLayer,
	selectedIndex: Int,
	isSupporter: Boolean,
	enabled: Boolean,
	onSelect: (Int) -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val freeIndices = (0 until layer.freeCount.coerceAtMost(layer.options.size)).toList()
	val supporterIndices = (layer.freeCount until layer.options.size).toList()

	Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
		if (freeIndices.isNotEmpty()) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.SpaceEvenly,
				verticalAlignment = Alignment.CenterVertically,
			) {
				freeIndices.forEach { optIndex ->
					PaletteSwatchItem(
						swatch = family.swatchColor(optIndex),
						label = layer.options[optIndex],
						isSelected = optIndex == selectedIndex,
						showSupporterCrown = false,
						enabled = enabled,
						onClick = { onSelect(optIndex) },
					)
				}
			}
		}

		if (supporterIndices.isNotEmpty()) {
			if (freeIndices.isNotEmpty()) {
				Row(
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(5.dp),
					modifier = Modifier.padding(horizontal = 4.dp),
				) {
					Icon(
						painter = painterResource(R.drawable.ic_crown),
						contentDescription = null,
						tint = CrownGold,
						modifier = Modifier.size(13.dp),
					)
					Text(
						text = stringResource(R.string.community_avatar_supporter_colors),
						style = MaterialTheme.typography.labelSmall,
						color = cs.onSurfaceVariant,
					)
				}
			}
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.SpaceEvenly,
				verticalAlignment = Alignment.CenterVertically,
			) {
				supporterIndices.forEach { optIndex ->
					PaletteSwatchItem(
						swatch = family.swatchColor(optIndex),
						label = layer.options[optIndex],
						isSelected = optIndex == selectedIndex,
						showSupporterCrown = !isSupporter,
						enabled = enabled,
						onClick = { onSelect(optIndex) },
					)
				}
			}
		}
	}
}

@Composable
private fun PaletteSwatchItem(
	swatch: Color,
	label: String,
	isSelected: Boolean,
	showSupporterCrown: Boolean,
	enabled: Boolean,
	onClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val checkTint = if (swatch.luminance() > 0.45f) Color(0xFF1D1B20) else Color.White

	Box(
		modifier = Modifier
			.size(48.dp)
			.clip(CircleShape)
			.clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
			.semantics {
				contentDescription = label
				selected = isSelected
			},
		contentAlignment = Alignment.Center,
	) {
		Box(
			modifier = Modifier
				.then(
					if (isSelected) {
						Modifier
							.border(2.5.dp, cs.primary, CircleShape)
							.padding(3.dp)
					} else {
						Modifier.padding(3.dp)
					},
				)
				.size(34.dp)
				.clip(CircleShape)
				.background(swatch)
				.border(1.dp, Color.Black.copy(alpha = 0.16f), CircleShape),
			contentAlignment = Alignment.Center,
		) {
			if (isSelected) {
				Icon(
					painter = painterResource(R.drawable.ic_check),
					contentDescription = null,
					tint = checkTint,
					modifier = Modifier.size(16.dp),
				)
			}
		}
		if (showSupporterCrown) {
			SupporterCornerBadge(
				size = 15.dp,
				modifier = Modifier
					.align(Alignment.TopEnd)
					.padding(2.dp),
			)
		}
	}
}

@Composable
private fun FeatureOptionGrid(
	currentSpec: AvatarSpec,
	layerIndex: Int,
	layer: AvatarLayer,
	selectedIndex: Int,
	isSupporter: Boolean,
	enabled: Boolean,
	onSelect: (Int) -> Unit,
) {
	val options = layer.options
	val columns = when {
		options.size <= 4 -> options.size.coerceAtLeast(1)
		options.size == 5 || options.size == 6 -> 3
		else -> 4
	}
	val indexedOptions = options.mapIndexed { idx, label -> idx to label }
	val rows = indexedOptions.chunked(columns)

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		rows.forEach { rowItems ->
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
			) {
				if (rowItems.size < columns) {
					Spacer(Modifier.weight(0.5f))
				}
				rowItems.forEach { (optIndex, label) ->
					val isSelected = optIndex == selectedIndex
					FeatureOptionCell(
						spec = currentSpec.withLayer(layerIndex, optIndex),
						label = label,
						selected = isSelected,
						showSupporterCrown = layer.isSupporterOption(optIndex) && !isSupporter,
						enabled = enabled,
						onClick = { onSelect(optIndex) },
						modifier = Modifier.weight(1f),
					)
				}
				if (rowItems.size < columns) {
					Spacer(Modifier.weight(0.5f))
				}
			}
		}
	}
}

@Composable
private fun FeatureOptionCell(
	spec: AvatarSpec,
	label: String,
	selected: Boolean,
	showSupporterCrown: Boolean,
	enabled: Boolean,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val containerColor by animateColorAsState(
		targetValue = if (selected) cs.secondaryContainer else Color.Transparent,
		animationSpec = WrapMotion.effects(),
		label = "featureOptBg",
	)
	val shape = RoundedCornerShape(16.dp)

	Column(
		modifier = modifier
			.clip(shape)
			.background(containerColor, shape)
			.clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
			.semantics { this.selected = selected }
			.padding(horizontal = 4.dp, vertical = 8.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.spacedBy(4.dp),
	) {
		Box(contentAlignment = Alignment.Center) {
			Box(
				modifier = Modifier
					.then(
						if (selected) {
							Modifier
								.border(2.dp, cs.primary, CircleShape)
								.padding(2.dp)
						} else {
							Modifier.padding(2.dp)
						},
					),
				contentAlignment = Alignment.Center,
			) {
				CommunityAvatar(
					spec = spec,
					modifier = Modifier.size(54.dp),
					showBorder = true,
				)
			}
			if (showSupporterCrown) {
				SupporterCornerBadge(
					modifier = Modifier.align(Alignment.TopEnd),
				)
			}
		}
		Text(
			text = label,
			style = MaterialTheme.typography.labelSmall,
			fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
			color = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant,
			maxLines = 2,
			overflow = TextOverflow.Ellipsis,
			textAlign = TextAlign.Center,
		)
	}
}

@Composable
private fun SupporterCornerBadge(
	modifier: Modifier = Modifier,
	size: Dp = 18.dp,
) {
	Box(
		modifier = modifier
			.size(size)
			.background(CrownInk, CircleShape)
			.border(1.dp, CrownGold, CircleShape),
		contentAlignment = Alignment.Center,
	) {
		Icon(
			painter = painterResource(R.drawable.ic_crown),
			contentDescription = null,
			tint = CrownGold,
			modifier = Modifier.size(size * 0.62f),
		)
	}
}

@Composable
private fun SupporterPreviewBanner(
	enabled: Boolean,
	onUseFree: () -> Unit,
	onSupport: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	Surface(
		modifier = modifier.fillMaxWidth(),
		shape = RoundedCornerShape(20.dp),
		color = cs.surfaceContainer,
		border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp),
			verticalArrangement = Arrangement.spacedBy(4.dp),
		) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(8.dp),
			) {
				Icon(
					painter = painterResource(R.drawable.ic_crown),
					contentDescription = null,
					tint = CrownGold,
					modifier = Modifier.size(16.dp),
				)
				Text(
					text = stringResource(R.string.community_avatar_supporter_title),
					style = MaterialTheme.typography.labelLarge,
					color = cs.onSurface,
				)
			}
			Text(
				text = stringResource(R.string.community_avatar_supporter_body),
				style = MaterialTheme.typography.bodySmall,
				color = cs.onSurfaceVariant,
			)
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.End,
				verticalAlignment = Alignment.CenterVertically,
			) {
				TextButton(
					enabled = enabled,
					onClick = onUseFree,
				) {
					Text(stringResource(R.string.community_avatar_use_free))
				}
				TextButton(
					enabled = enabled,
					onClick = onSupport,
				) {
					Text(stringResource(R.string.community_avatar_support_action))
				}
			}
		}
	}
}

@Composable
private fun AvatarActionBar(
	mode: Int,
	isSaving: Boolean,
	canSave: Boolean,
	onDismiss: () -> Unit,
	onSaveClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	Surface(color = cs.surfaceContainer) {
		Column(modifier = Modifier.fillMaxWidth()) {
			HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.heightIn(min = 72.dp)
					.padding(horizontal = 16.dp, vertical = 12.dp),
				horizontalArrangement = Arrangement.SpaceBetween,
				verticalAlignment = Alignment.CenterVertically,
			) {
				TextButton(
					enabled = !isSaving,
					onClick = onDismiss,
					modifier = Modifier.heightIn(min = 48.dp),
				) {
					Text(
						text = stringResource(
							if (mode == CommunityAvatarSheet.MODE_EDIT) {
								android.R.string.cancel
							} else {
								R.string.community_intro_skip
							},
						),
					)
				}

				Button(
					enabled = !isSaving && canSave,
					onClick = onSaveClick,
					shape = CircleShape,
					modifier = Modifier
						.widthIn(min = 120.dp)
						.height(48.dp),
				) {
					if (isSaving) {
						CircularProgressIndicator(
							modifier = Modifier.size(16.dp),
							strokeWidth = 2.dp,
							color = cs.onPrimary,
						)
						Spacer(Modifier.width(8.dp))
					}
					Text(stringResource(R.string.save))
				}
			}
		}
	}
}
