package org.koitharu.kotatsu.stats.ui

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.stats.ui.compose.StatsScreenBento
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import javax.inject.Inject

@AndroidEntryPoint
class StatsActivity : AppCompatActivity() {

	private val viewModel: StatsViewModel by viewModels()

	@Inject
	lateinit var imageLoader: ImageLoader

	override fun attachBaseContext(newBase: Context) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(newBase.applicationContext).settings
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			AppCompatDelegate.setApplicationLocales(settings.appLocales)
		}
		super.attachBaseContext(newBase)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		val settings = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(applicationContext).settings
		setTheme(settings.colorScheme.styleResId)
		if (settings.isAmoledTheme) {
			setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
		}
		enableEdgeToEdge(
			statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
			navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
		)
		super.onCreate(savedInstanceState)

		setContent {
			val state by viewModel.uiState.collectAsState()
			val covers = remember(imageLoader) { WrapCovers(applicationContext, imageLoader) }
			CompositionLocalProvider(LocalWrapCovers provides covers) {
				StatsScreenBento(
					state = state,
					onRangeSelect = viewModel::selectRange,
					onAllCategoriesClick = viewModel::clearCategories,
					onCategoryToggle = { viewModel.toggleCategory(it.id) },
					onSeriesClick = { item ->
						lifecycleScope.launch {
							viewModel.findManga(item.mangaId)?.let { manga ->
								router.showStatisticSheet(manga)
							}
						}
					},
					onWrapClick = { router.showWrapAnnouncement() },
					onBackClick = { finish() },
					onSeedDebugClick = viewModel::seedDebugStats,
					onResetDebugClick = viewModel::clearStats,
				)
			}
		}
	}

	private fun showClearConfirmDialog() {
		buildAlertDialog(this, isCentered = true) {
			setMessage(R.string.clear_stats_confirm)
			setTitle(R.string.clear_stats)
			setIcon(R.drawable.ic_delete_all)
			setNegativeButton(android.R.string.cancel, null)
			setPositiveButton(R.string.clear) { _, _ -> viewModel.clearStats() }
		}.show()
	}
}
