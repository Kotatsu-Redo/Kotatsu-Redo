package org.koitharu.kotatsu.sourcescore.ui.history

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerScreenSurface
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerTopBar
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryItem
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.ui.CommunityCommentsSheet
import org.koitharu.kotatsu.sourcescore.ui.InitialCommentAction
import org.koitharu.kotatsu.wrap.ui.WrapTheme
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import javax.inject.Inject

@AndroidEntryPoint
class MyCommentsActivity : AppCompatActivity() {

	private val viewModel: MyCommentsViewModel by viewModels()

	@Inject
	lateinit var imageLoader: ImageLoader

	@Inject
	lateinit var communitySettings: CommunitySettings

	override fun attachBaseContext(newBase: Context) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(newBase.applicationContext).settings
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			AppCompatDelegate.setApplicationLocales(settings.appLocales)
		}
		super.attachBaseContext(newBase)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(applicationContext).settings
		val isAmoled = settings.isAmoledTheme
		setTheme(settings.colorScheme.styleResId)
		if (isAmoled) {
			setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
		}
		enableEdgeToEdge(
			statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
			navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
		)
		super.onCreate(savedInstanceState)

		if (!communitySettings.isEnabled) {
			finish()
			return
		}

		lifecycleScope.launch {
			viewModel.openSeries.collect { manga ->
				router.openDetails(manga)
			}
		}

		setContent {
			val state by viewModel.uiState.collectAsState()
			LaunchedEffect(state.isCommunityEnabled) {
				if (!state.isCommunityEnabled) {
					finish()
				}
			}
			val covers = remember(imageLoader) { WrapCovers(applicationContext, imageLoader) }
			CompositionLocalProvider(LocalWrapCovers provides covers) {
				WrapTheme {
					TrackerScreenSurface {
						MyCommentsScreen(
							state = state,
							isAmoled = isAmoled,
							onBack = { finish() },
							onSelectSegment = viewModel::selectSegment,
							onMarkAllRead = viewModel::markAllRepliesRead,
							onUndoMarkAllRead = viewModel::undoMarkAllRepliesRead,
							onMarkReplyRead = viewModel::markReplyRead,
							onDeleteComment = viewModel::deleteComment,
							onOpenSeries = viewModel::openSeriesDetails,
							onOpenThread = { item, action ->
								if (!state.isOnline) {
									viewModel.reportOfflineThreadTap()
								} else {
									openCommentThread(item, action)
								}
							},
							onClearStatusMessage = viewModel::clearStatusMessage,
						)
					}
				}
			}
		}
	}

	private fun openCommentThread(item: CommentHistoryItem, action: InitialCommentAction) {
		if (!communitySettings.isEnabled) {
			finish()
			return
		}
		CommunityCommentsSheet.show(
			fm = supportFragmentManager,
			workId = item.entry.workId,
			chapterId = item.entry.chapterId,
			focusCommentId = item.entry.commentId,
			initialAction = action,
			chapterLabel = item.entry.chapterLabel,
		)
	}

	companion object {
		fun newIntent(context: Context): Intent = Intent(context, MyCommentsActivity::class.java)
	}
}

@Composable
private fun MyCommentsScreen(
	state: MyCommentsUiState,
	isAmoled: Boolean,
	onBack: () -> Unit,
	onSelectSegment: (CommentHistorySegment) -> Unit,
	onMarkAllRead: () -> Unit,
	onUndoMarkAllRead: (List<String>) -> Unit,
	onMarkReplyRead: (String) -> Unit,
	onDeleteComment: (String) -> Unit,
	onOpenSeries: (CommentHistoryItem) -> Unit,
	onOpenThread: (CommentHistoryItem, InitialCommentAction) -> Unit,
	onClearStatusMessage: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val snackbarHostState = remember { SnackbarHostState() }
	val scope = rememberCoroutineScope()

	// Independent scroll state per segment so returning from a thread or switching tabs keeps position.
	val listStates = remember {
		mapOf(
			CommentHistorySegment.ALL to LazyListState(),
			CommentHistorySegment.POSTED to LazyListState(),
			CommentHistorySegment.REPLIES to LazyListState(),
		)
	}
	val activeListState = listStates.getValue(state.segment)

	// Screen-session UI state (cleared when leaving the activity).
	val expandedBodies = remember { mutableStateMapOf<String, Boolean>() }
	val revealedSpoilers = remember { mutableStateMapOf<String, Boolean>() }
	var pendingDelete by remember { mutableStateOf<CommentHistoryItem?>(null) }
	var topMenuExpanded by remember { mutableStateOf(false) }

	// Track newly arriving replies while scrolled down so we can offer a quiet jump-to-top pill.
	var lastSeenTopReplyId by remember { mutableStateOf<String?>(null) }
	var pendingNewReplies by remember { mutableIntStateOf(0) }
	val isScrolledDown by remember(activeListState) {
		derivedStateOf { activeListState.firstVisibleItemIndex > 0 }
	}
	val latestReplyIds = remember(state.allItems) {
		state.allItems.filter { it.isReceivedReply && !it.entry.deleted }.map { it.entry.commentId }
	}
	LaunchedEffect(latestReplyIds) {
		val newest = latestReplyIds.firstOrNull()
		val previous = lastSeenTopReplyId
		if (newest != null && previous != null && newest != previous) {
			val newlyArrived = latestReplyIds.indexOf(previous).let { if (it > 0) it else 1 }
			if (isScrolledDown && state.segment != CommentHistorySegment.POSTED) {
				pendingNewReplies += newlyArrived
			}
		}
		lastSeenTopReplyId = newest
	}
	LaunchedEffect(isScrolledDown) {
		if (!isScrolledDown) {
			pendingNewReplies = 0
		}
	}

	val deletedText = stringResource(R.string.community_comment_deleted_snackbar)
	val deleteFailedText = stringResource(R.string.community_comment_delete_failed)
	val caughtUpText = stringResource(R.string.community_all_caught_up)
	val undoLabel = stringResource(R.string.undo)
	val offlineThreadText = stringResource(R.string.community_offline_thread_unavailable)

	LaunchedEffect(state.statusMessage) {
		val msg = state.statusMessage ?: return@LaunchedEffect
		onClearStatusMessage()
		when (msg) {
			MyCommentsStatusMessage.CommentDeleted -> {
				snackbarHostState.showSnackbar(deletedText, duration = SnackbarDuration.Short)
			}

			MyCommentsStatusMessage.DeleteFailed -> {
				snackbarHostState.showSnackbar(deleteFailedText, duration = SnackbarDuration.Short)
			}

			MyCommentsStatusMessage.OfflineOpenThread -> {
				snackbarHostState.showSnackbar(offlineThreadText, duration = SnackbarDuration.Short)
			}

			is MyCommentsStatusMessage.MarkedAllRead -> {
				val result = snackbarHostState.showSnackbar(
					message = caughtUpText,
					actionLabel = undoLabel,
					duration = SnackbarDuration.Short,
				)
				if (result == SnackbarResult.ActionPerformed) {
					onUndoMarkAllRead(msg.undoIds)
				}
			}
		}
	}

	Box(modifier = Modifier.fillMaxSize()) {
		Column(
			modifier = Modifier.fillMaxSize(),
			horizontalAlignment = Alignment.CenterHorizontally,
		) {
			TrackerTopBar(
				title = stringResource(R.string.community_my_comments),
				onBack = onBack,
				actions = {
					if (state.unreadRepliesCount > 0) {
						Box {
							IconButton(onClick = { topMenuExpanded = true }) {
								Icon(
									imageVector = Icons.Rounded.MoreVert,
									contentDescription = stringResource(R.string.more),
								)
							}
							DropdownMenu(
								expanded = topMenuExpanded,
								onDismissRequest = { topMenuExpanded = false },
							) {
								DropdownMenuItem(
									text = { Text(stringResource(R.string.community_mark_all_replies_read)) },
									leadingIcon = {
										Icon(
											painter = painterResource(R.drawable.ic_check),
											contentDescription = null,
											modifier = Modifier.size(20.dp),
										)
									},
									onClick = {
										topMenuExpanded = false
										onMarkAllRead()
									},
								)
							}
						}
					}
				},
			)

			Column(
				modifier = Modifier
					.weight(1f)
					.widthIn(max = 680.dp)
					.fillMaxWidth(),
			) {
				CommentHistorySegments(
					selected = state.segment,
					unreadRepliesCount = state.unreadRepliesCount,
					onSelect = onSelectSegment,
					modifier = Modifier.padding(horizontal = 16.dp),
				)

				AnimatedVisibility(visible = !state.isOnline) {
					OfflineNoticeBanner(
						modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
					)
				}

				Spacer(Modifier.height(16.dp))

				val visible = state.visibleItems
				if (state.isLoaded && visible.isEmpty()) {
					EmptyHistoryState(
						segment = state.segment,
						onBackToLibrary = onBack,
						modifier = Modifier
							.weight(1f)
							.fillMaxWidth()
							.padding(horizontal = 24.dp),
					)
				} else {
					val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
					LazyColumn(
						state = activeListState,
						modifier = Modifier.fillMaxSize(),
						contentPadding = PaddingValues(
							start = 16.dp,
							end = 16.dp,
							bottom = navBottom + 16.dp,
						),
						verticalArrangement = Arrangement.spacedBy(12.dp),
					) {
						items(
							items = visible,
							key = { "${it.entry.accountScope}:${it.entry.commentId}" },
						) { item ->
							val commentId = item.entry.commentId
							CommentHistoryCard(
								item = item,
								ownAvatar = state.ownAvatar,
								isAmoled = isAmoled,
								isOnline = state.isOnline,
								isDeleting = commentId in state.deletingIds,
								isExpanded = expandedBodies[commentId] == true,
								isRevealed = revealedSpoilers[commentId] == true,
								onToggleExpand = {
									expandedBodies[commentId] = !(expandedBodies[commentId] == true)
								},
								onRevealToggle = { reveal ->
									revealedSpoilers[commentId] = reveal
									if (reveal && item.isUnread) {
										onMarkReplyRead(commentId)
									}
								},
								onOpenSeries = { onOpenSeries(item) },
								onOpenThread = { onOpenThread(item, InitialCommentAction.VIEW) },
								onReply = { onOpenThread(item, InitialCommentAction.REPLY) },
								onEdit = { onOpenThread(item, InitialCommentAction.EDIT) },
								onAskDelete = { pendingDelete = item },
								onMarkAsRead = { onMarkReplyRead(commentId) },
							)
						}
					}
				}
			}
		}

		// Floating jump-to-top pill when new replies arrive while scrolled down.
		AnimatedVisibility(
			visible = pendingNewReplies > 0 && isScrolledDown,
			enter = fadeIn() + slideInVertically { -it / 2 },
			exit = fadeOut() + slideOutVertically { -it / 2 },
			modifier = Modifier
				.align(Alignment.TopCenter)
				.padding(top = 148.dp),
		) {
			Surface(
				onClick = {
					pendingNewReplies = 0
					scope.launch { activeListState.animateScrollToItem(0) }
				},
				shape = CircleShape,
				color = cs.primary,
				contentColor = cs.onPrimary,
				shadowElevation = 2.dp,
			) {
				Text(
					text = pluralStringResource(
						R.plurals.community_replies_count,
						pendingNewReplies,
						pendingNewReplies,
					) + " ↑",
					style = MaterialTheme.typography.labelLarge,
					modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
				)
			}
		}

		SnackbarHost(
			hostState = snackbarHostState,
			modifier = Modifier
				.align(Alignment.BottomCenter)
				.padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp),
		) { data ->
			Snackbar(snackbarData = data)
		}
	}

	pendingDelete?.let { target ->
		AlertDialog(
			onDismissRequest = { pendingDelete = null },
			title = { Text(stringResource(R.string.community_comment_delete)) },
			text = { Text(stringResource(R.string.community_comment_delete_confirm)) },
			dismissButton = {
				TextButton(onClick = { pendingDelete = null }) {
					Text(stringResource(android.R.string.cancel))
				}
			},
			confirmButton = {
				TextButton(
					onClick = {
						val id = target.entry.commentId
						pendingDelete = null
						onDeleteComment(id)
					},
					colors = ButtonDefaults.textButtonColors(contentColor = cs.error),
				) {
					Text(stringResource(R.string.community_comment_delete))
				}
			},
		)
	}
}

@Composable
private fun OfflineNoticeBanner(modifier: Modifier = Modifier) {
	val cs = MaterialTheme.colorScheme
	Row(
		modifier = modifier
			.fillMaxWidth()
			.clip(RoundedCornerShape(16.dp))
			.background(cs.surfaceContainerHigh)
			.padding(horizontal = 14.dp, vertical = 10.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(10.dp),
	) {
		Icon(
			painter = painterResource(R.drawable.ic_offline),
			contentDescription = null,
			tint = cs.onSurfaceVariant,
			modifier = Modifier.size(18.dp),
		)
		Text(
			text = stringResource(R.string.community_offline_banner),
			style = MaterialTheme.typography.bodySmall,
			color = cs.onSurfaceVariant,
		)
	}
}

@Composable
private fun EmptyHistoryState(
	segment: CommentHistorySegment,
	onBackToLibrary: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val titleRes = when (segment) {
		CommentHistorySegment.ALL -> R.string.community_empty_all_title
		CommentHistorySegment.POSTED -> R.string.community_empty_posted_title
		CommentHistorySegment.REPLIES -> R.string.community_empty_replies_title
	}
	val bodyRes = when (segment) {
		CommentHistorySegment.ALL -> R.string.community_empty_all_body
		CommentHistorySegment.POSTED -> R.string.community_empty_posted_body
		CommentHistorySegment.REPLIES -> R.string.community_empty_replies_body
	}

	Column(
		modifier = modifier,
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.Center,
	) {
		Box(
			modifier = Modifier
				.size(80.dp)
				.clip(RoundedCornerShape(28.dp))
				.background(cs.secondaryContainer),
			contentAlignment = Alignment.Center,
		) {
			Icon(
				painter = painterResource(R.drawable.ic_comment),
				contentDescription = null,
				tint = cs.onSecondaryContainer,
				modifier = Modifier.size(36.dp),
			)
		}
		Spacer(Modifier.height(20.dp))
		Text(
			text = stringResource(titleRes),
			style = MaterialTheme.typography.titleMedium,
			color = cs.onBackground,
			textAlign = TextAlign.Center,
		)
		Spacer(Modifier.height(8.dp))
		Text(
			text = stringResource(bodyRes),
			style = MaterialTheme.typography.bodyMedium,
			color = cs.onSurfaceVariant,
			textAlign = TextAlign.Center,
		)
		if (segment == CommentHistorySegment.ALL) {
			Spacer(Modifier.height(20.dp))
			FilledTonalButton(onClick = onBackToLibrary) {
				Text(stringResource(R.string.community_back_to_library))
			}
		}
	}
}
