package org.koitharu.kotatsu.scrobbling.common.ui.unified

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.activity.viewModels
import androidx.core.view.MenuProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.showOrHide
import org.koitharu.kotatsu.core.util.ext.systemBarsInsets
import org.koitharu.kotatsu.databinding.ActivityUnifiedScrobblingBinding
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration

@AndroidEntryPoint
class UnifiedScrobblingActivity : BaseActivity<ActivityUnifiedScrobblingBinding>(),
	OnListItemClickListener<UnifiedScrobblingItem> {

	private val viewModel: UnifiedScrobblingViewModel by viewModels()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityUnifiedScrobblingBinding.inflate(layoutInflater))
		setTitle(R.string.tracked_series)
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		addMenuProvider(
			object : MenuProvider {
				override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
					val ascending = viewModel.isAscending.value
					val item = menu.add(
						Menu.NONE,
						MENU_SORT,
						0,
						if (ascending) R.string.sort_order_asc else R.string.sort_order_desc,
					)
					item.setIcon(if (ascending) R.drawable.ic_sort_asc else R.drawable.ic_sort_desc)
					item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
				}

				override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
					MENU_SORT -> {
						viewModel.toggleSortOrder()
						true
					}

					else -> false
				}
			},
		)

		val listAdapter = UnifiedScrobblingAdapter(this)
		with(viewBinding.recyclerView) {
			adapter = listAdapter
			setHasFixedSize(true)
			addItemDecoration(TypedListSpacingDecoration(context, false))
		}

		viewModel.content.observe(this, listAdapter)
		viewModel.isAscending.observe(this) {
			invalidateMenu()
		}
		viewModel.isLoading.observe(this) { isLoading ->
			viewBinding.progressBar.showOrHide(isLoading)
		}
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.recyclerView, null))
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.systemBarsInsets
		val basePadding = v.resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		viewBinding.appbar.updatePadding(
			top = barsInsets.top,
			left = barsInsets.left,
			right = barsInsets.right,
		)
		viewBinding.recyclerView.setPadding(
			barsInsets.left + basePadding,
			barsInsets.top + basePadding,
			barsInsets.right + basePadding,
			barsInsets.bottom + basePadding,
		)
		return insets.consumeAllSystemBarsInsets()
	}

	override fun onItemClick(item: UnifiedScrobblingItem, view: View) {
		router.openDetails(item.mangaId)
	}

	companion object {
		private const val MENU_SORT = 1001
	}
}
