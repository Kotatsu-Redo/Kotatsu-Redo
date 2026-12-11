package org.koitharu.kotatsu.stats.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.stats.ui.compose.StatsScreenBento
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import javax.inject.Inject

@AndroidEntryPoint
class StatsFragment : Fragment() {

	private val viewModel: StatsViewModel by viewModels()

	@Inject
	lateinit var imageLoader: ImageLoader

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		val appContext = requireContext().applicationContext
		return ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				val state by viewModel.uiState.collectAsState()
				val covers = remember(imageLoader) { WrapCovers(appContext, imageLoader) }
				CompositionLocalProvider(LocalWrapCovers provides covers) {
					StatsScreenBento(
						state = state,
						onRangeSelect = viewModel::selectRange,
						onAllCategoriesClick = viewModel::clearCategories,
						onCategoryToggle = { viewModel.toggleCategory(it.id) },
						onSeriesClick = { item ->
							viewLifecycleOwner.lifecycleScope.launch {
								viewModel.findManga(item.mangaId)?.let { manga ->
									router.showStatisticSheet(manga)
								}
							}
						},
						onWrapClick = { router.showWrapAnnouncement() },
						onBackClick = null,
						onSeedDebugClick = viewModel::seedDebugStats,
						onResetDebugClick = viewModel::clearStats,
						applyStatusBarsPadding = false,
					)
				}
			}
		}
	}

	override fun onResume() {
		super.onResume()
		viewModel.refresh()
	}
}
