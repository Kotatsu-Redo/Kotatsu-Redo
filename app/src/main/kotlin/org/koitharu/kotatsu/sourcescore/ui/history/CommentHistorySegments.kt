package org.koitharu.kotatsu.sourcescore.ui.history

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.ui.WrapMotion

/**
 * Three-segment animated pill (`All` · `Posted` · `Replies`) matching Kotatsu-Redo's
 * `StatsScreenBento.RangeSegments` / `ManageDownloadsActivity.TypeSegments` language.
 */
@Composable
internal fun CommentHistorySegments(
	selected: CommentHistorySegment,
	unreadRepliesCount: Int,
	onSelect: (CommentHistorySegment) -> Unit,
	modifier: Modifier = Modifier,
) {
	val cs = MaterialTheme.colorScheme
	val segments = CommentHistorySegment.entries
	val selectedIndex = segments.indexOf(selected).coerceAtLeast(0)

	BoxWithConstraints(
		modifier = modifier
			.fillMaxWidth()
			.heightIn(min = 56.dp)
			.clip(CircleShape)
			.background(cs.surfaceContainerHigh, CircleShape)
			.padding(4.dp),
	) {
		val slotWidth = maxWidth / segments.size
		val pillOffset by animateDpAsState(
			targetValue = slotWidth * selectedIndex,
			animationSpec = WrapMotion.spatial(),
			label = "commentSegmentPill",
		)
		Box(
			modifier = Modifier
				.offset(x = pillOffset)
				.width(slotWidth)
				.height(48.dp)
				.clip(CircleShape)
				.background(cs.primary, CircleShape),
		)
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.heightIn(min = 48.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			segments.forEach { segment ->
				val isSelected = segment == selected
				val textColor by animateColorAsState(
					targetValue = if (isSelected) cs.onPrimary else cs.onSurfaceVariant,
					animationSpec = WrapMotion.effects(),
					label = "commentSegmentText",
				)
				val label = when (segment) {
					CommentHistorySegment.ALL -> stringResource(R.string.all)
					CommentHistorySegment.POSTED -> stringResource(R.string.community_segment_posted)
					CommentHistorySegment.REPLIES -> stringResource(R.string.community_replies)
				}
				val showBadge = segment == CommentHistorySegment.REPLIES && unreadRepliesCount > 0
				val badgeText = if (unreadRepliesCount > 99) "99+" else unreadRepliesCount.toString()
				val a11yDescription = if (showBadge) {
					pluralStringResource(
						R.plurals.community_replies_segment_unread_desc,
						unreadRepliesCount,
						unreadRepliesCount,
					)
				} else {
					label
				}

				Row(
					modifier = Modifier
						.weight(1f)
						.heightIn(min = 48.dp)
						.clip(CircleShape)
						.semantics(mergeDescendants = true) {
							contentDescription = a11yDescription
						}
						.selectable(
							selected = isSelected,
							role = Role.Tab,
							onClick = { onSelect(segment) },
						)
						.padding(horizontal = 6.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
				) {
					Text(
						text = label,
						style = MaterialTheme.typography.labelLarge,
						color = textColor,
						maxLines = 1,
						softWrap = false,
						overflow = TextOverflow.Ellipsis,
					)
					if (showBadge) {
						val badgeBg by animateColorAsState(
							targetValue = if (isSelected) cs.onPrimary.copy(alpha = 0.2f) else cs.primary,
							animationSpec = WrapMotion.effects(),
							label = "commentSegmentBadgeBg",
						)
						val badgeFg by animateColorAsState(
							targetValue = if (isSelected) cs.onPrimary else cs.onPrimary,
							animationSpec = WrapMotion.effects(),
							label = "commentSegmentBadgeFg",
						)
						Box(
							modifier = Modifier
								.clip(CircleShape)
								.background(badgeBg, CircleShape)
								.padding(horizontal = 6.dp, vertical = 1.dp),
							contentAlignment = Alignment.Center,
						) {
							Text(
								text = badgeText,
								style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
								color = badgeFg,
								maxLines = 1,
								softWrap = false,
							)
						}
					}
				}
			}
		}
	}
}
