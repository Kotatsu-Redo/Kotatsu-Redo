package org.koitharu.kotatsu.wrap.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.ui.common.ExpressiveShapes

/**
 * Source-tab entry, built like the Explore buttons above it: a surfaceContainerHigh card with
 * 28dp corners, a cookie badge in primaryContainer and a primary chevron.
 */
@Composable
fun WrapBanner(year: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
	val cs = MaterialTheme.colorScheme
	val interaction = remember { MutableInteractionSource() }
	val pressed by interaction.collectIsPressedAsState()
	val scale by animateFloatAsState(if (pressed) 0.97f else 1f, WrapMotion.fastSpatial(), label = "press")
	// The badge turns a little each time the card is pressed, and settles into place when it appears.
	val spin = remember { Animatable(-90f) }
	LaunchedEffect(Unit) { spin.animateTo(0f, WrapMotion.bouncy()) }
	LaunchedEffect(pressed) {
		if (pressed) spin.animateTo(spin.value + 40f, WrapMotion.fastSpatial())
	}
	Surface(
		onClick = onClick,
		shape = MaterialTheme.shapes.large,
		color = cs.surfaceContainerHigh,
		contentColor = cs.onSurface,
		interactionSource = interaction,
		modifier = modifier
			.fillMaxWidth()
			.graphicsLayer {
				scaleX = scale
				scaleY = scale
			},
	) {
		Row(
			Modifier
				.heightIn(min = 72.dp)
				.padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
			verticalAlignment = Alignment.CenterVertically,
		) {
			Box(
				Modifier
					.size(48.dp)
					.graphicsLayer { rotationZ = spin.value }
					.background(cs.primaryContainer, ExpressiveShapes.cookie()),
				contentAlignment = Alignment.Center,
			) {
				Icon(
					painterResource(R.drawable.ic_wrap),
					contentDescription = null,
					tint = cs.onPrimaryContainer,
					modifier = Modifier
						.size(24.dp)
						.graphicsLayer { rotationZ = -spin.value },
				)
			}
			Spacer(Modifier.width(16.dp))
			Column(Modifier.weight(1f)) {
				Text(
					stringResource(R.string.wrap_banner_title, year),
					style = MaterialTheme.typography.titleMedium,
					color = cs.onSurface,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
				Text(
					stringResource(R.string.wrap_banner_text),
					style = MaterialTheme.typography.bodyMedium,
					color = cs.onSurfaceVariant,
					maxLines = 2,
					overflow = TextOverflow.Ellipsis,
				)
			}
			Spacer(Modifier.width(8.dp))
			Icon(
				Icons.AutoMirrored.Rounded.KeyboardArrowRight,
				contentDescription = null,
				tint = cs.primary,
			)
		}
	}
}
