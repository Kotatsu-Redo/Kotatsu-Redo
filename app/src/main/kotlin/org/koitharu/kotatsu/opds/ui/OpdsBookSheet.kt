package org.koitharu.kotatsu.opds.ui

import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import coil3.ImageLoader
import com.google.android.material.button.MaterialButton
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.sheet.BaseAdaptiveSheet
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.SheetOpdsBookBinding
import org.koitharu.kotatsu.opds.data.OpdsEntry
import org.koitharu.kotatsu.opds.data.OpdsFormat
import javax.inject.Inject

/** Details of one book, the formats it comes in, and the download. Shares the browsing screen's ViewModel. */
@AndroidEntryPoint
class OpdsBookSheet : BaseAdaptiveSheet<SheetOpdsBookBinding>() {

	@Inject
	lateinit var coil: ImageLoader

	private val viewModel by activityViewModels<OpdsBrowseViewModel>()

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?): SheetOpdsBookBinding {
		return SheetOpdsBookBinding.inflate(inflater, container, false)
	}

	override fun onViewBindingCreated(binding: SheetOpdsBookBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		val entry = viewModel.selected.value
		if (entry == null) {
			dismissAllowingStateLoss()
			return
		}
		bindEntry(binding, entry)
		binding.buttonCancel.setOnClickListener { viewModel.cancelDownload() }
		viewModel.download.observe(viewLifecycleOwner) { bindDownload(binding, it) }
	}

	override fun onDestroy() {
		super.onDestroy()
		// Let the next tap on a book start from a clean state once the user has closed this one
		if (activity?.isChangingConfigurations == false) {
			viewModel.select(null)
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		viewBinding?.root?.updatePadding(bottom = insets.getInsets(typeMask).bottom)
		return insets.consume(v, typeMask, bottom = true)
	}

	private fun bindEntry(binding: SheetOpdsBookBinding, entry: OpdsEntry) {
		binding.textViewTitle.text = entry.title
		binding.textViewAuthor.text = entry.authors.joinToString(", ")
		binding.textViewAuthor.isVisible = entry.authors.isNotEmpty()
		binding.textViewSummary.text = entry.summary
		binding.textViewSummary.isVisible = !entry.summary.isNullOrEmpty()
		binding.imageViewCover.loadCover(coil, viewModel.catalogue, entry.coverUrl ?: entry.thumbnailUrl, R.drawable.ic_book_page)

		val context = binding.root.context
		binding.layoutFormats.removeAllViews()
		for (acquisition in entry.sortedAcquisitions) {
			val format = acquisition.format
			val size = acquisition.length?.let { Formatter.formatShortFileSize(context, it) }
			val label = format.name.takeUnless { format == OpdsFormat.OTHER }
				?: acquisition.mimeType.ifEmpty { getString(R.string.unknown) }
			val button = MaterialButton(context).apply {
				text = when {
					!format.isSupported -> getString(R.string.opds_format_unsupported, label)
					size != null -> getString(R.string.opds_download_format_size, label, size)
					else -> getString(R.string.opds_download_format, label)
				}
				isEnabled = format.isSupported
				setOnClickListener { viewModel.startDownload(acquisition) }
			}
			binding.layoutFormats.addView(
				button,
				ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
					.apply { topMargin = (4 * context.resources.displayMetrics.density).toInt() },
			)
		}
	}

	private fun bindDownload(binding: SheetOpdsBookBinding, state: OpdsDownloadState) {
		val running = state is OpdsDownloadState.Running
		binding.layoutFormats.isVisible = !running && state !is OpdsDownloadState.Done
		binding.layoutProgress.isVisible = running
		binding.textViewResult.isVisible = state is OpdsDownloadState.Done || state is OpdsDownloadState.Failed
		binding.buttonOpen.isVisible = state is OpdsDownloadState.Done
		when (state) {
			is OpdsDownloadState.Running -> {
				val progress = binding.progressBar
				if (state.total > 0) {
					val percent = (state.done * 100 / state.total).toInt().coerceIn(0, 100)
					progress.isIndeterminate = false
					progress.setProgressCompat(percent, true)
					binding.textViewStatus.text = getString(R.string.opds_downloading_percent, percent)
				} else {
					progress.isIndeterminate = true
					binding.textViewStatus.text = getString(R.string.opds_downloading)
				}
			}

			is OpdsDownloadState.Done -> {
				binding.textViewResult.text = getString(R.string.opds_downloaded)
				binding.buttonOpen.setOnClickListener {
					router.openDetails(state.manga.manga)
					dismiss()
				}
			}

			is OpdsDownloadState.Failed -> {
				binding.textViewResult.text = describeOpdsError(state.error, binding.root.resources)
			}

			OpdsDownloadState.Idle -> Unit
		}
	}

	companion object {

		const val TAG = "OpdsBookSheet"
	}
}
