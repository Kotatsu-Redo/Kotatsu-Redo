package org.koitharu.kotatsu.sourcescore.ui.history

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryItem
import org.koitharu.kotatsu.sourcescore.domain.CommunityCommentHistoryRepository
import org.koitharu.kotatsu.sourcescore.ui.avatar.AvatarCodec
import org.koitharu.kotatsu.sourcescore.ui.avatar.CommunityAvatar
import org.koitharu.kotatsu.wrap.ui.WrapMotion
import org.koitharu.kotatsu.wrap.ui.common.rememberCover
import java.time.Instant

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommentHistoryCard(
	item: CommentHistoryItem,
	ownAvatar: String?,
	isAmoled: Boolean,
	isOnline: Boolean,
	isDeleting: Boolean,
	isExpanded: Boolean,
	isRevealed: Boolean,
	onToggleExpand: () -> Unit,
	onRevealToggle: (Boolean) -> Unit,
	onOpenSeries: () -> Unit,
	onOpenThread: () -> Unit,
	onReply: () -> Unit,
	onEdit: () -> Unit,
	onAskDelete: () -> Unit,
	onMarkAsRead: () -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val entry = item.entry
	val isDeleted = entry.deleted
	val isPosted = item.isPosted
	val isReplyShape = item.isReceivedReply || item.isOwnReply

	val containerColor = when {
		isDeleted -> cs.surfaceContainerLow
		isPosted -> cs.secondaryContainer
		else -> cs.surfaceContainer
	}
	val foregroundColor = when {
		isDeleted -> cs.onSurfaceVariant
		isPosted -> cs.onSecondaryContainer
		else -> cs.onSurface
	}
	val secondaryColor = when {
		isDeleted -> cs.onSurfaceVariant.copy(alpha = 0.78f)
		isPosted -> cs.onSecondaryContainer.copy(alpha = 0.76f)
		else -> cs.onSurfaceVariant
	}
	val cardShape = if (isReplyShape) {
		RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp)
	} else {
		RoundedCornerShape(20.dp)
	}
	val border = if (isAmoled && (!isPosted || isDeleted)) {
		BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f))
	} else {
		null
	}

	val unreadStateDesc = stringResource(R.string.community_unread_reply_state)
	val relativeTime = remember(entry.createdAt) { formatRelativeTime(entry.createdAt) }
	val chapterBadgeText = resolveChapterBadge(entry.chapterId, entry.chapterLabel)

	Surface(
		modifier = modifier
			.fillMaxWidth()
			.animateContentSize(animationSpec = WrapMotion.spatial())
			.then(
				if (item.isUnread) {
					Modifier.semantics { stateDescription = unreadStateDesc }
				} else {
					Modifier
				},
			),
		shape = cardShape,
		color = containerColor,
		contentColor = foregroundColor,
		tonalElevation = 0.dp,
		border = border,
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
		) {
			// 1. Series context header (cover thumbnail + title + optional chapter pill)
			SeriesContextHeader(
				title = item.workTitle?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_unknown_series),
				coverUrl = item.workCoverUrl,
				sourceName = item.workSource,
				chapterBadge = chapterBadgeText,
				isPostedCard = isPosted && !isDeleted,
				foregroundColor = foregroundColor,
				clickable = item.workMangaId != null,
				onClick = onOpenSeries,
			)

			Spacer(Modifier.height(12.dp))

			if (isDeleted) {
				// Deleted tombstone state
				Row(
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(6.dp),
				) {
					Text(
						text = stringResource(R.string.community_comment_deleted_author),
						style = MaterialTheme.typography.labelLarge,
						color = secondaryColor,
					)
					if (relativeTime != null) {
						Text(
							text = "·  $relativeTime",
							style = MaterialTheme.typography.bodySmall,
							color = secondaryColor,
						)
					}
				}
				Spacer(Modifier.height(6.dp))
				Text(
					text = stringResource(R.string.community_comment_deleted),
					style = MaterialTheme.typography.bodyMedium,
					fontStyle = FontStyle.Italic,
					color = secondaryColor,
				)
				Spacer(Modifier.height(4.dp))
				Row(
					modifier = Modifier.fillMaxWidth(),
					horizontalArrangement = Arrangement.End,
					verticalAlignment = Alignment.CenterVertically,
				) {
					TextButton(
						onClick = onOpenThread,
						contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
						modifier = Modifier.heightIn(min = 48.dp),
					) {
						Text(
							text = stringResource(R.string.community_open_thread),
							style = MaterialTheme.typography.labelMedium,
						)
					}
				}
				return@Column
			}

			// 2. Author row
			AuthorHeaderRow(
				item = item,
				ownAvatar = ownAvatar,
				relativeTime = relativeTime,
				foregroundColor = foregroundColor,
				secondaryColor = secondaryColor,
				isOnline = isOnline,
				isDeleting = isDeleting,
				onEdit = onEdit,
				onAskDelete = onAskDelete,
				onMarkAsRead = onMarkAsRead,
			)

			Spacer(Modifier.height(6.dp))

			// 3. Body / Spoiler / Unverified preview area
			CommentBodySection(
				item = item,
				foregroundColor = foregroundColor,
				secondaryColor = secondaryColor,
				isExpanded = isExpanded,
				isRevealed = isRevealed,
				onToggleExpand = onToggleExpand,
				onRevealToggle = onRevealToggle,
				onOpenThread = onOpenThread,
			)

			Spacer(Modifier.height(4.dp))

			// 4. Footer: known vote counts + Reply / Open thread
			val hasVotes = entry.up != null && entry.down != null
			val actionColor = if (isPosted) cs.onSecondaryContainer else cs.primary
			FlowRow(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.SpaceBetween,
				verticalArrangement = Arrangement.Center,
			) {
				if (hasVotes) {
					Row(
						modifier = Modifier.heightIn(min = 48.dp),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(12.dp),
					) {
						VoteChipReadout(
							iconRes = R.drawable.ic_thumb_up,
							count = entry.up!!,
							contentDescription = stringResource(R.string.community_comment_like),
							tint = secondaryColor,
						)
						VoteChipReadout(
							iconRes = R.drawable.ic_thumb_down,
							count = entry.down!!,
							contentDescription = stringResource(R.string.community_comment_dislike),
							tint = secondaryColor,
						)
					}
				} else {
					Spacer(Modifier.width(1.dp))
				}

				Row(
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(2.dp),
				) {
					TextButton(
						onClick = onReply,
						enabled = isOnline && !isDeleting,
						contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
						modifier = Modifier.heightIn(min = 48.dp),
					) {
						Text(
							text = stringResource(R.string.community_comment_reply),
							style = MaterialTheme.typography.labelMedium,
							color = if (isOnline && !isDeleting) actionColor else secondaryColor.copy(alpha = 0.5f),
							maxLines = 1,
							softWrap = false,
						)
					}
					TextButton(
						onClick = onOpenThread,
						enabled = !isDeleting,
						contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
						modifier = Modifier.heightIn(min = 48.dp),
					) {
						Text(
							text = stringResource(R.string.community_open_thread),
							style = MaterialTheme.typography.labelMedium,
							color = if (!isDeleting) actionColor else secondaryColor.copy(alpha = 0.5f),
							maxLines = 1,
							softWrap = false,
						)
					}
				}
			}
		}
	}
}

@Composable
private fun SeriesContextHeader(
	title: String,
	coverUrl: String?,
	sourceName: String?,
	chapterBadge: String?,
	isPostedCard: Boolean,
	foregroundColor: Color,
	clickable: Boolean,
	onClick: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val mangaSource = remember(sourceName) { sourceName?.takeIf { it.isNotBlank() }?.let(::MangaSource) }
	val cover by rememberCover(url = coverUrl, source = mangaSource)

	val pillBg = if (isPostedCard) {
		cs.onSecondaryContainer.copy(alpha = 0.08f)
	} else {
		cs.surfaceContainerHighest
	}
	val pillFg = if (isPostedCard) {
		cs.onSecondaryContainer
	} else {
		cs.onSurfaceVariant
	}

	Row(
		modifier = Modifier
			.fillMaxWidth()
			.clip(RoundedCornerShape(10.dp))
			.then(
				if (clickable) {
					Modifier.clickable(role = Role.Button, onClick = onClick)
				} else {
					Modifier
				},
			),
		verticalAlignment = Alignment.CenterVertically,
	) {
		Box(
			modifier = Modifier
				.size(width = 36.dp, height = 50.dp)
				.clip(RoundedCornerShape(8.dp))
				.background(pillBg),
			contentAlignment = Alignment.Center,
		) {
			if (cover != null) {
				Image(
					bitmap = cover!!,
					contentDescription = null,
					contentScale = ContentScale.Crop,
					modifier = Modifier.fillMaxSize(),
				)
			} else {
				Icon(
					painter = painterResource(R.drawable.ic_book_page),
					contentDescription = null,
					tint = pillFg.copy(alpha = 0.7f),
					modifier = Modifier.size(18.dp),
				)
			}
		}

		Spacer(Modifier.width(10.dp))

		Column(
			modifier = Modifier.weight(1f),
			verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
		) {
			Text(
				text = title,
				style = MaterialTheme.typography.titleSmall,
				color = foregroundColor,
				maxLines = 2,
				overflow = TextOverflow.Ellipsis,
			)
			if (chapterBadge != null) {
				Box(
					modifier = Modifier
						.clip(CircleShape)
						.background(pillBg, CircleShape)
						.padding(horizontal = 8.dp, vertical = 3.dp),
				) {
					Text(
						text = chapterBadge,
						style = MaterialTheme.typography.labelSmall,
						color = pillFg,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}
			}
		}
	}
}

@Composable
private fun AuthorHeaderRow(
	item: CommentHistoryItem,
	ownAvatar: String?,
	relativeTime: String?,
	foregroundColor: Color,
	secondaryColor: Color,
	isOnline: Boolean,
	isDeleting: Boolean,
	onEdit: () -> Unit,
	onAskDelete: () -> Unit,
	onMarkAsRead: () -> Unit,
) {
	val cs = MaterialTheme.colorScheme
	val entry = item.entry
	val rawAvatar = entry.avatar ?: if (item.isPosted) ownAvatar else null
	val avatarSpec = remember(rawAvatar, entry.author) {
		AvatarCodec.decodeOrFallback(rawAvatar, entry.author)
	}
	val displayAuthor = if (item.isPosted) {
		stringResource(R.string.community_author_you)
	} else {
		entry.author.ifBlank { stringResource(R.string.community_comment_deleted_author) }
	}
	val subtitle = when {
		item.isReceivedReply -> stringResource(R.string.community_replied_to_you)
		item.isOwnReply -> stringResource(R.string.community_your_reply)
		else -> null
	}
	val showOverflow = item.isPosted || item.isUnread
	var menuExpanded by remember { mutableStateOf(false) }

	Row(
		modifier = Modifier.fillMaxWidth(),
		verticalAlignment = Alignment.CenterVertically,
	) {
		CommunityAvatar(
			spec = avatarSpec,
			modifier = Modifier.size(32.dp),
		)
		Spacer(Modifier.width(8.dp))

		Column(
			modifier = Modifier.weight(1f),
			verticalArrangement = Arrangement.spacedBy(1.dp),
		) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(6.dp),
			) {
				Text(
					text = displayAuthor,
					style = MaterialTheme.typography.labelLarge,
					color = foregroundColor,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.weight(1f, fill = false),
				)
				if (relativeTime != null) {
					Text(
						text = "· $relativeTime",
						style = MaterialTheme.typography.bodySmall,
						color = secondaryColor,
						maxLines = 1,
						softWrap = false,
					)
				}
			}
			if (subtitle != null) {
				Text(
					text = subtitle,
					style = MaterialTheme.typography.labelSmall,
					color = secondaryColor,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
		}

		if (item.isUnread) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(4.dp),
				modifier = Modifier.padding(start = 6.dp),
			) {
				Box(
					modifier = Modifier
						.size(8.dp)
						.clip(CircleShape)
						.background(cs.primary, CircleShape),
				)
				Text(
					text = stringResource(R.string.community_new_badge),
					style = MaterialTheme.typography.labelSmall,
					color = cs.primary,
					maxLines = 1,
					softWrap = false,
				)
			}
		}

		if (showOverflow) {
			Box {
				IconButton(
					onClick = { menuExpanded = true },
					enabled = !isDeleting,
					modifier = Modifier.size(40.dp),
				) {
					Icon(
						imageVector = Icons.Rounded.MoreVert,
						contentDescription = stringResource(R.string.more),
						tint = secondaryColor,
						modifier = Modifier.size(20.dp),
					)
				}
				DropdownMenu(
					expanded = menuExpanded,
					onDismissRequest = { menuExpanded = false },
				) {
					if (item.isPosted) {
						DropdownMenuItem(
							text = { Text(stringResource(R.string.edit)) },
							leadingIcon = {
								Icon(
									painter = painterResource(R.drawable.ic_edit),
									contentDescription = null,
									modifier = Modifier.size(20.dp),
								)
							},
							enabled = isOnline && !isDeleting,
							onClick = {
								menuExpanded = false
								onEdit()
							},
						)
						DropdownMenuItem(
							text = {
								Text(
									text = stringResource(R.string.community_comment_delete),
									color = if (isOnline && !isDeleting) cs.error else cs.onSurface.copy(alpha = 0.38f),
								)
							},
							leadingIcon = {
								Icon(
									painter = painterResource(R.drawable.ic_delete),
									contentDescription = null,
									tint = if (isOnline && !isDeleting) cs.error else cs.onSurface.copy(alpha = 0.38f),
									modifier = Modifier.size(20.dp),
								)
							},
							enabled = isOnline && !isDeleting,
							onClick = {
								menuExpanded = false
								onAskDelete()
							},
						)
					}
					if (item.isUnread) {
						DropdownMenuItem(
							text = { Text(stringResource(R.string.community_mark_as_read)) },
							leadingIcon = {
								Icon(
									painter = painterResource(R.drawable.ic_check),
									contentDescription = null,
									modifier = Modifier.size(20.dp),
								)
							},
							onClick = {
								menuExpanded = false
								onMarkAsRead()
							},
						)
					}
				}
			}
		}
	}
}

@Composable
private fun CommentBodySection(
	item: CommentHistoryItem,
	foregroundColor: Color,
	secondaryColor: Color,
	isExpanded: Boolean,
	isRevealed: Boolean,
	onToggleExpand: () -> Unit,
	onRevealToggle: (Boolean) -> Unit,
	onOpenThread: () -> Unit,
) {
	val entry = item.entry
	val textContent = entry.body?.takeIf { it.isNotBlank() } ?: entry.preview?.takeIf { it.isNotBlank() }
	val isUnknownSpoilerPreview = entry.isSpoiler == null
	val isKnownSpoiler = entry.isSpoiler == true
	val isConcealed = (isKnownSpoiler || isUnknownSpoilerPreview) && !isRevealed

	AnimatedContent(
		targetState = isConcealed,
		transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
		label = "commentBodyConceal",
	) { concealed ->
		if (concealed) {
			if (isUnknownSpoilerPreview && textContent == null) {
				ConcealedBox(
					label = stringResource(R.string.community_open_thread_to_read),
					foregroundColor = foregroundColor,
					onClick = onOpenThread,
				)
			} else {
				val label = if (isKnownSpoiler) {
					stringResource(R.string.community_comment_spoiler_hidden)
				} else {
					stringResource(R.string.community_show_reply_preview)
				}
				ConcealedBox(
					label = label,
					foregroundColor = foregroundColor,
					onClick = { onRevealToggle(true) },
				)
			}
		} else {
			Column(modifier = Modifier.fillMaxWidth()) {
				if (isKnownSpoiler) {
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.padding(bottom = 4.dp),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.SpaceBetween,
					) {
						Text(
							text = stringResource(R.string.community_comment_spoiler),
							style = MaterialTheme.typography.labelSmall,
							color = secondaryColor,
						)
						Text(
							text = stringResource(R.string.community_spoiler_hide),
							style = MaterialTheme.typography.labelSmall,
							color = foregroundColor,
							modifier = Modifier
								.clip(CircleShape)
								.clickable(role = Role.Button) { onRevealToggle(false) }
								.padding(horizontal = 8.dp, vertical = 4.dp),
						)
					}
				}

				if (textContent != null) {
					var hasOverflow by remember(entry.commentId, textContent) { mutableStateOf(false) }
					SelectionContainer {
						Text(
							text = textContent,
							style = MaterialTheme.typography.bodyMedium,
							color = foregroundColor,
							maxLines = if (isExpanded) Int.MAX_VALUE else INITIAL_MAX_LINES,
							overflow = TextOverflow.Ellipsis,
							onTextLayout = { layoutResult ->
								if (!isExpanded) {
									hasOverflow = layoutResult.hasVisualOverflow
								}
							},
						)
					}
					if (hasOverflow || isExpanded) {
						Text(
							text = stringResource(
								if (isExpanded) R.string.community_show_less else R.string.community_show_more,
							),
							style = MaterialTheme.typography.labelMedium,
							color = secondaryColor,
							modifier = Modifier
								.padding(top = 4.dp)
								.clip(CircleShape)
								.clickable(role = Role.Button, onClick = onToggleExpand)
								.padding(horizontal = 4.dp, vertical = 4.dp),
						)
					}
				}
			}
		}
	}
}

@Composable
private fun ConcealedBox(
	label: String,
	foregroundColor: Color,
	onClick: () -> Unit,
) {
	// Actual spoiler/preview text is intentionally absent from the composition tree until tapped,
	// preventing TalkBack or text selection from leaking hidden spoilers.
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.heightIn(min = 48.dp)
			.clip(RoundedCornerShape(14.dp))
			.background(foregroundColor.copy(alpha = 0.08f))
			.clickable(role = Role.Button, onClick = onClick)
			.padding(horizontal = 12.dp, vertical = 10.dp),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(8.dp),
	) {
		Icon(
			painter = painterResource(R.drawable.ic_eye_off),
			contentDescription = null,
			tint = foregroundColor.copy(alpha = 0.8f),
			modifier = Modifier.size(18.dp),
		)
		Text(
			text = label,
			style = MaterialTheme.typography.labelLarge,
			color = foregroundColor.copy(alpha = 0.88f),
		)
	}
}

@Composable
private fun VoteChipReadout(
	iconRes: Int,
	count: Int,
	contentDescription: String,
	tint: Color,
) {
	Row(
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(4.dp),
	) {
		Icon(
			painter = painterResource(iconRes),
			contentDescription = contentDescription,
			tint = tint,
			modifier = Modifier.size(16.dp),
		)
		Text(
			text = count.toString(),
			style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
			color = tint,
			maxLines = 1,
			softWrap = false,
		)
	}
}

@Composable
private fun resolveChapterBadge(chapterId: Long?, chapterLabel: String?): String? {
	if (!chapterLabel.isNullOrBlank()) return chapterLabel
	if (chapterId == null) return null
	val number = CommunityCommentHistoryRepository.formatChapterNumber(chapterId)
	return if (number != null) {
		stringResource(R.string.community_chapter_short, number)
	} else {
		stringResource(R.string.community_chapter_generic)
	}
}

private fun formatRelativeTime(iso: String): String? {
	if (iso.isBlank()) return null
	return runCatching {
		val millis = Instant.parse(iso).toEpochMilli()
		DateUtils.getRelativeTimeSpanString(
			millis,
			System.currentTimeMillis(),
			DateUtils.MINUTE_IN_MILLIS,
			DateUtils.FORMAT_ABBREV_RELATIVE,
		).toString()
	}.getOrNull()
}

private const val INITIAL_MAX_LINES = 6
