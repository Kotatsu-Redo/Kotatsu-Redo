package org.koitharu.kotatsu.tracker.ui.debug

import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.systemBarsInsets
import org.koitharu.kotatsu.databinding.ActivityTrackerDebugBinding
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.tracker.domain.ReleaseSimulator
import org.koitharu.kotatsu.tracker.work.TestReleaseUseCase

@AndroidEntryPoint
class TrackerDebugActivity : BaseActivity<ActivityTrackerDebugBinding>(), OnListItemClickListener<TrackDebugItem> {

	private val viewModel by viewModels<TrackerDebugViewModel>()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityTrackerDebugBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		val tracksAdapter = BaseListAdapter<TrackDebugItem>()
			.addDelegate(ListItemType.FEED, trackDebugAD(this) { item, _ -> showTestDialog(item) })
		with(viewBinding.recyclerView) {
			setHasFixedSize(true)
			adapter = tracksAdapter
			addItemDecoration(TypedListSpacingDecoration(context, false))
		}
		viewModel.content.observe(this, tracksAdapter)
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.recyclerView, null))
		viewModel.onTestResult.observeEvent(this) { showTestResult(it) }
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.systemBarsInsets
		viewBinding.recyclerView.updatePadding(
			left = barsInsets.left,
			right = barsInsets.right,
			bottom = barsInsets.bottom,
		)
		viewBinding.appbar.updatePadding(
			left = barsInsets.left,
			right = barsInsets.right,
			top = barsInsets.top,
		)
		return insets.consumeAllSystemBarsInsets()
	}

	override fun onItemClick(item: TrackDebugItem, view: View) {
		router.openDetails(item.manga)
	}

	private fun showTestDialog(item: TrackDebugItem) {
		buildAlertDialog(this) {
			setTitle(R.string.tracker_test)
			setItems(
				arrayOf(
					getString(R.string.tracker_test_same_translation),
					getString(R.string.tracker_test_other_translation),
					getString(R.string.tracker_test_known_chapter),
				),
			) { _, which ->
				Snackbar.make(viewBinding.recyclerView, R.string.processing_, Snackbar.LENGTH_LONG).show()
				viewModel.testRelease(item.manga, ReleaseSimulator.Scenario.entries[which])
			}
			setNegativeButton(android.R.string.cancel, null)
		}.show()
	}

	private fun showTestResult(result: TestReleaseUseCase.Result) {
		val text = when (result) {
			TestReleaseUseCase.Result.NOTIFIED -> R.string.tracker_test_notified
			TestReleaseUseCase.Result.BLOCKED -> R.string.tracker_test_blocked
			TestReleaseUseCase.Result.MUTED -> R.string.tracker_test_muted
			TestReleaseUseCase.Result.KNOWN_CHAPTER -> R.string.tracker_test_known_chapter_result
			TestReleaseUseCase.Result.OTHER_TRANSLATIONS_OFF -> R.string.tracker_test_translations_off
			TestReleaseUseCase.Result.NO_NUMBERS -> R.string.tracker_test_no_numbers
			TestReleaseUseCase.Result.NOT_FOUND -> R.string.tracker_test_not_found
		}
		Snackbar.make(viewBinding.recyclerView, text, Snackbar.LENGTH_LONG).show()
	}
}
