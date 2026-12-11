package org.koitharu.kotatsu.scrobbling.hardcover.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dagger.hilt.android.EntryPointAccessors
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import org.koitharu.kotatsu.parsers.util.urlEncoded
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerScreenSurface
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerTopBar
import org.koitharu.kotatsu.wrap.ui.WrapTheme

private const val HARDCOVER_API_SETTINGS_URL = "https://hardcover.app/account/api"

class HardcoverAuthActivity : AppCompatActivity() {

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
			var token by rememberSaveable { mutableStateOf("") }
			val cleaned = token.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
			WrapTheme {
				TrackerScreenSurface {
					Column(
						modifier = Modifier
							.fillMaxSize()
							.navigationBarsPadding()
							.imePadding(),
					) {
						TrackerTopBar(
							title = stringResource(R.string.hardcover),
							onBack = { finish() },
						)
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 20.dp, vertical = 16.dp),
							verticalArrangement = Arrangement.spacedBy(14.dp),
						) {
							Text(
								text = stringResource(R.string.hardcover_auth_intro),
								style = MaterialTheme.typography.bodyMedium,
								color = MaterialTheme.colorScheme.onSurfaceVariant,
							)
							FilledTonalButton(
								onClick = {
									runCatching {
										startActivity(Intent(Intent.ACTION_VIEW, HARDCOVER_API_SETTINGS_URL.toUri()))
									}
								},
								shape = CircleShape,
								modifier = Modifier
									.fillMaxWidth()
									.heightIn(min = 48.dp),
							) {
								Text(stringResource(R.string.hardcover_open_api_page))
							}
							OutlinedTextField(
								value = token,
								onValueChange = { token = it },
								label = { Text(stringResource(R.string.hardcover_api_token)) },
								placeholder = { Text("Bearer eyJ…") },
								singleLine = false,
								maxLines = 4,
								shape = RoundedCornerShape(16.dp),
								modifier = Modifier.fillMaxWidth(),
							)
							Spacer(Modifier.height(4.dp))
							Button(
								onClick = { continueAuth(cleaned) },
								enabled = cleaned.length >= 16,
								shape = CircleShape,
								modifier = Modifier
									.fillMaxWidth()
									.heightIn(min = 52.dp),
							) {
								Text(stringResource(R.string.sign_in))
							}
						}
					}
				}
			}
		}
	}

	@SuppressLint("UnsafeImplicitIntentLaunch")
	private fun continueAuth(token: String) {
		val url = "kotatsu://hardcover-auth?code=" + token.urlEncoded()
		startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
		finishAfterTransition()
	}
}
