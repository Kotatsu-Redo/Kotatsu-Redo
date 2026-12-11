package org.koitharu.kotatsu.opds.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Menu
import android.view.View
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import coil3.ImageLoader
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.list.PaginationScrollListener
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.ActivityOpdsBrowseBinding
import org.koitharu.kotatsu.opds.data.OpdsEntry
import javax.inject.Inject

@AndroidEntryPoint
class OpdsBrowseActivity : BaseActivity<ActivityOpdsBrowseBinding>(), PaginationScrollListener.Callback,
	SearchView.OnQueryTextListener {

	@Inject
	lateinit var coil: ImageLoader

	private val viewModel: OpdsBrowseViewModel by viewModels()
	private lateinit var adapter: OpdsEntryAdapter
	private var lastSearch: String? = null
	private var lastSearchAt = 0L

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityOpdsBrowseBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		adapter = OpdsEntryAdapter(coil, viewModel.catalogue, ::onEntryClick)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.recyclerView.addOnScrollListener(PaginationScrollListener(4, this))
		viewBinding.layoutError.buttonRetry.setOnClickListener { viewModel.reload() }

		viewModel.title.observe(this) { title = it }
		viewModel.entries.observe(this) {
			adapter.submitList(it)
			updateEmptyState()
		}
		viewModel.error.observe(this) { error ->
			viewBinding.layoutError.root.isVisible = error != null
			if (error != null) {
				viewBinding.layoutError.textViewError.text = describeOpdsError(error, resources)
			}
			updateEmptyState()
		}
		viewModel.isLoading.observe(this) {
			viewBinding.progressBar.isVisible = it
			updateEmptyState()
		}
		viewModel.canSearch.observe(this) { invalidateOptionsMenu() }
		viewModel.onError.observeEvent(this) {
			Snackbar.make(viewBinding.recyclerView, describeOpdsError(it, resources), Snackbar.LENGTH_LONG).show()
		}
		viewModel.openFeed.observeEvent(this) {
			start(this, viewModel.catalogue?.id.orEmpty(), it.url, it.title)
		}
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menuInflater.inflate(R.menu.opt_opds_browse, menu)
		val item = menu.findItem(R.id.action_search)
		item.isVisible = viewModel.canSearch.value
		(item.actionView as? SearchView)?.apply {
			queryHint = getString(R.string.opds_search_hint)
			setOnQueryTextListener(this@OpdsBrowseActivity)
		}
		return true
	}

	override fun onQueryTextSubmit(query: String?): Boolean {
		val terms = query?.trim().orEmpty()
		if (terms.isEmpty()) return false
		// A hardware Enter submits twice (key down and up): one search, one screen, one request
		val now = SystemClock.elapsedRealtime()
		if (terms == lastSearch && now - lastSearchAt < SEARCH_REPEAT_MS) return true
		lastSearch = terms
		lastSearchAt = now
		viewModel.search(terms)
		return true
	}

	override fun onQueryTextChange(newText: String?): Boolean = false

	override fun onScrolledToEnd() = viewModel.loadMore()

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = barsInsets.left, right = barsInsets.right, top = barsInsets.top)
		viewBinding.recyclerView.updatePadding(left = barsInsets.left, right = barsInsets.right, bottom = barsInsets.bottom)
		return insets.consumeAllSystemBarsInsets()
	}

	private fun onEntryClick(entry: OpdsEntry) {
		val link = entry.navigationUrl
		if (entry.isBook) {
			viewModel.select(entry)
			if (supportFragmentManager.findFragmentByTag(OpdsBookSheet.TAG) == null) {
				OpdsBookSheet().show(supportFragmentManager, OpdsBookSheet.TAG)
			}
		} else if (link != null) {
			start(this, viewModel.catalogue?.id.orEmpty(), link, entry.title)
		}
	}

	private fun updateEmptyState() {
		val isEmpty = viewModel.entries.value.isEmpty() && viewModel.error.value == null && !viewModel.isLoading.value
		viewBinding.textViewEmpty.isVisible = isEmpty
	}

	companion object {

		const val KEY_CATALOGUE = "opds_catalogue"
		const val KEY_URL = "opds_url"
		const val KEY_TITLE = "opds_title"
		private const val SEARCH_REPEAT_MS = 1_000L

		fun start(context: Context, catalogueId: String, url: String? = null, title: String? = null) {
			context.startActivity(
				Intent(context, OpdsBrowseActivity::class.java)
					.putExtra(KEY_CATALOGUE, catalogueId)
					.putExtra(KEY_URL, url)
					.putExtra(KEY_TITLE, title),
			)
		}
	}
}
