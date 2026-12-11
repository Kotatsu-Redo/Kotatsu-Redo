package org.koitharu.kotatsu.wrap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.domain.WrapStats
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes
import org.koitharu.kotatsu.wrap.ui.common.Reveal
import org.koitharu.kotatsu.wrap.ui.common.grouped
import org.koitharu.kotatsu.wrap.ui.common.rememberSpringIn

/**
 * The announcement, as the app's own modal bottom sheet: a blooming year badge, three stat chips,
 * and one button into the story.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WrapAnnouncement(
	stats: WrapStats,
	onStart: () -> Unit,
	onDismiss: () -> Unit,
) {
	val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
	val scope = rememberCoroutineScope()
	val cs = MaterialTheme.colorScheme
	ModalBottomSheet(
		onDismissRequest = onDismiss,
		sheetState = sheetState,
		containerColor = cs.surfaceContainerLow,
		contentColor = cs.onSurface,
	) {
		Column(
			Modifier
				.fillMaxWidth()
				.verticalScroll(rememberScrollState())
				.navigationBarsPadding()
				.padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
			horizontalAlignment = Alignment.CenterHorizontally,
		) {
			val bloom by rememberSpringIn(Unit, delayMillis = 150, bouncy = true)
			Box(
				Modifier
					.size(128.dp)
					.graphicsLayer {
						rotationZ = (1f - bloom) * -120f
						val s = 0.5f + 0.5f * bloom
						scaleX = s
						scaleY = s
					}
					.background(cs.primaryContainer, ExpressiveShapes.cookie(depth = 0.16f * bloom.coerceIn(0f, 1.3f))),
				contentAlignment = Alignment.Center,
			) {
				Text(
					stats.year.toString(),
					style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
					color = cs.onPrimaryContainer,
				)
			}
			Spacer(Modifier.height(20.dp))
			Text(
				stringResource(R.string.wrap_popup_title),
				style = MaterialTheme.typography.headlineMedium,
				textAlign = TextAlign.Center,
			)
			Spacer(Modifier.height(8.dp))
			Text(
				stringResource(R.string.wrap_popup_text),
				style = MaterialTheme.typography.bodyLarge,
				color = cs.onSurfaceVariant,
				textAlign = TextAlign.Center,
				modifier = Modifier.widthIn(max = 420.dp),
			)
			Spacer(Modifier.height(20.dp))
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				StatChip(0, "${stats.totalHours.grouped()} h", cs.secondaryContainer, cs.onSecondaryContainer)
				StatChip(1, "${stats.chaptersRead.grouped()} ch", cs.tertiaryContainer, cs.onTertiaryContainer)
				StatChip(2, "${stats.longestStreakDays}-day streak", cs.primaryContainer, cs.onPrimaryContainer)
			}
			Spacer(Modifier.height(28.dp))
			Button(
				onClick = {
					scope.launch { sheetState.hide() }.invokeOnCompletion { onStart() }
				},
				modifier = Modifier
					.fillMaxWidth()
					.widthIn(max = 420.dp)
					.height(56.dp),
			) {
				Text(stringResource(R.string.wrap_start), style = MaterialTheme.typography.titleMedium)
			}
			Spacer(Modifier.height(4.dp))
			TextButton(
				onClick = {
					scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
				},
			) {
				Text(stringResource(R.string.wrap_not_now), style = MaterialTheme.typography.labelLarge)
			}
		}
	}
}

@Composable
private fun StatChip(index: Int, text: String, container: Color, content: Color) {
	Reveal(Unit, delayMillis = 300 + index * 90, offsetY = 10.dp, fromScale = 0.7f) {
		Surface(shape = CircleShape,color = container, contentColor = content) {
			Text(
				text,
				style = MaterialTheme.typography.labelLarge,
				maxLines = 1,
				modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
			)
		}
	}
}
