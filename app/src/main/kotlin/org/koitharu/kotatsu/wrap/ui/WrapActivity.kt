package org.koitharu.kotatsu.wrap.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import dagger.hilt.android.EntryPointAccessors
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import org.koitharu.kotatsu.wrap.domain.RealWrapStatsSource
import org.koitharu.kotatsu.wrap.domain.WrapAvailability
import org.koitharu.kotatsu.wrap.domain.WrapStats
import org.koitharu.kotatsu.wrap.domain.WrapStatsSource
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import org.koitharu.kotatsu.wrap.ui.story.WrapStory
import java.time.LocalDate

/**
 * Hosts the Wrap: the announcement sheet over whatever screen opened it (the window is
 * translucent), then the story full screen. Closing the story closes the Wrap.
 */
class WrapActivity : AppCompatActivity() {

	override fun attachBaseContext(newBase: Context) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(newBase.applicationContext).settings
		if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
			AppCompatDelegate.setApplicationLocales(settings.appLocales)
		}
		super.attachBaseContext(newBase)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(applicationContext).settings
		// The user's colour scheme, AMOLED if chosen, then the overlay that keeps this window see-through.
		setTheme(settings.colorScheme.styleResId)
		if (settings.isAmoledTheme) {
			setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
		}
		setTheme(R.style.ThemeOverlay_Kotatsu_WrapWindow)
		enableEdgeToEdge(
			statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
			navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
		)
		super.onCreate(savedInstanceState)
		// The slides do not scroll, so keep them upright. Android 8.0 throws if a translucent window
		// asks for an orientation, hence not in the manifest and not on that version.
		if (android.os.Build.VERSION.SDK_INT != android.os.Build.VERSION_CODES.O) {
			requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
		}
		// Covers come through the app's image loader (its cache, proxy and offline handling).
		val wrapDeps = EntryPointAccessors.fromApplication<WrapCovers.Dependencies>(applicationContext)
		val covers = WrapCovers(applicationContext, wrapDeps.imageLoader)
		val skipAnnouncement = intent.getBooleanExtra(EXTRA_SKIP_ANNOUNCEMENT, false)
		setContent {
			CompositionLocalProvider(LocalWrapCovers provides covers) {
				WrapTheme {
					WrapHost(
						source = wrapDeps.realWrapStatsSource,
						skipAnnouncement = skipAnnouncement,
						onFinish = ::finish,
						onLightBackground = ::setLightSystemBars,
					)
				}
			}
		}
	}

	private fun setLightSystemBars(light: Boolean) {
		WindowCompat.getInsetsController(window, window.decorView).run {
			isAppearanceLightStatusBars = light
			isAppearanceLightNavigationBars = light
		}
	}

	override fun finish() {
		super.finish()
		@Suppress("DEPRECATION")
		overridePendingTransition(0, android.R.anim.fade_out)
	}

	companion object {

		private const val EXTRA_SKIP_ANNOUNCEMENT = "skip_announcement"

		fun newIntent(context: Context, skipAnnouncement: Boolean = false): Intent =
			Intent(context, WrapActivity::class.java).putExtra(EXTRA_SKIP_ANNOUNCEMENT, skipAnnouncement)
	}
}

@Composable
private fun WrapHost(
	source: WrapStatsSource,
	skipAnnouncement: Boolean,
	onFinish: () -> Unit,
	onLightBackground: (Boolean) -> Unit,
) {
	val year = remember { WrapAvailability.WRAP_YEAR }
	val stats by produceState<WrapStats?>(null, source, year) { value = source.load(year) }
	var story by rememberSaveable { mutableStateOf(skipAnnouncement) }
	val dark = isSystemInDarkTheme()
	LaunchedEffect(story, dark) {
		// Over the sheet the app shows through, so follow the app; the story reports each slide's colour.
		if (!story) onLightBackground(!dark)
	}
	val loaded = stats ?: return
	if (!story) {
		WrapAnnouncement(stats = loaded, onStart = { story = true }, onDismiss = onFinish)
	}
	BackHandler(enabled = story, onBack = onFinish)
	AnimatedVisibility(
		visible = story,
		enter = fadeIn(WrapMotion.slowEffects()) + scaleIn(WrapMotion.spatial(), initialScale = 0.92f),
	) {
		WrapStory(loaded, onClose = onFinish, onBarsLight = onLightBackground)
	}
}
