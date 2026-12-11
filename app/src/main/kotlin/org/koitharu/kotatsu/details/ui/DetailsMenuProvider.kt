package org.koitharu.kotatsu.details.ui

import android.app.Activity
import android.os.Build
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.MenuProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isBookOrNovel
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.AppShortcutManager
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.isHttpUrl
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.local.data.hasPdfExtension

private const val EPUB_MIME_TYPE = "application/epub+zip"

class DetailsMenuProvider(
	private val activity: FragmentActivity,
	private val viewModel: DetailsViewModel,
	private val snackbarHost: View,
	private val appShortcutManager: AppShortcutManager,
) : MenuProvider, ActivityResultCallback<ActivityResult> {

	private val activityForResultLauncher = activity.registerForActivityResult(
		ActivityResultContracts.StartActivityForResult(),
		this,
	)

	private val tools = ViewModelProvider(activity)[BookToolsViewModel::class.java]

	private val exportLauncher = activity.registerForActivityResult(
		ActivityResultContracts.CreateDocument(EPUB_MIME_TYPE),
	) { uri ->
		// The downloaded copy, not the merged title: online the merged one points at the site
		val manga = viewModel.mangaDetails.value?.local?.manga
		if (uri != null && manga != null) {
			tools.export(manga, uri)
		}
	}

	private var progressBar: Snackbar? = null

	private val router: AppRouter
		get() = activity.router

	init {
		tools.progress.observe(activity, ::onToolProgress)
		tools.results.observeEvent(activity, ::onToolResult)
		tools.exportable.observe(activity) { activity.invalidateOptionsMenu() }
	}

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_details, menu)
	}

	override fun onPrepareMenu(menu: Menu) {
		val manga = viewModel.manga.value
		menu.findItem(R.id.action_share).isVisible = manga != null && AppRouter.isShareSupported(manga)
		menu.findItem(R.id.action_save).isVisible = manga?.source != null && manga.source != LocalMangaSource
		menu.findItem(R.id.action_delete).isVisible = manga?.source == LocalMangaSource
		// Asked of the downloaded copy, so that it works online too and from the online title's details
		val localManga = viewModel.mangaDetails.value?.local?.manga
		if (localManga != null) {
			tools.checkExportable(localManga)
		}
		val isBusy = tools.progress.value != null
		menu.findItem(R.id.action_export_epub).apply {
			isVisible = localManga != null && tools.exportable.value == localManga.id
			isEnabled = !isBusy
		}
		menu.findItem(R.id.action_text_copy).apply {
			// The system gives the text of a PDF only from Android 15
			isVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && manga != null &&
				manga.isLocal && hasPdfExtension(manga.url.substringBefore('#').substringBefore('?'))
			isEnabled = !isBusy
		}
		menu.findItem(R.id.action_browser).isVisible = manga?.publicUrl?.isHttpUrl() == true
		menu.findItem(R.id.action_alternatives).isVisible = manga?.source != LocalMangaSource
		menu.findItem(R.id.action_replace_source).isVisible = manga?.source != LocalMangaSource
		menu.findItem(R.id.action_shortcut).isVisible = appShortcutManager.isPinShortcutSupported
		menu.findItem(R.id.action_scrobbling).isVisible = viewModel.isScrobblingAvailable
		menu.findItem(R.id.action_online).isVisible = viewModel.remoteManga.value != null
		menu.findItem(R.id.action_stats).isVisible = viewModel.isStatsAvailable.value
		// Only for what the reader has no stake in yet: saving or reading it already says they are interested
		menu.findItem(R.id.action_not_interested).isVisible = manga != null &&
			viewModel.favouriteCategories.value.isEmpty() && viewModel.history.value == null &&
			!viewModel.dismissedIndex.value.matches(manga)
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
		val manga = viewModel.getMangaOrNull() ?: return false
		when (menuItem.itemId) {
			R.id.action_share -> {
				router.showShareDialog(manga)
			}

			R.id.action_delete -> {
				buildAlertDialog(activity) {
					setTitle(if (manga.isBookOrNovel()) R.string.delete_book else R.string.delete_manga)
					setMessage(activity.getString(R.string.text_delete_local_manga, manga.title))
					setPositiveButton(R.string.delete) { _, _ -> viewModel.deleteLocal() }
					setNegativeButton(android.R.string.cancel, null)
				}.show()
			}

			R.id.action_save -> {
				router.showDownloadDialog(manga, snackbarHost)
			}

			R.id.action_export_epub -> {
				exportLauncher.launch(safeFileName(manga.title) + ".epub")
			}

			R.id.action_text_copy -> {
				tools.makeTextCopy(manga)
			}

			R.id.action_browser -> {
				router.openBrowser(url = manga.publicUrl, source = manga.source, title = manga.title)
			}

			R.id.action_online -> {
				router.openDetails(viewModel.remoteManga.value ?: return false)
			}

			R.id.action_related -> {
				router.openSearch(manga.title)
			}

			R.id.action_alternatives -> {
				router.openAlternatives(manga)
			}

			R.id.action_replace_source -> {
				router.openSourceReplacement(listOf(manga))
			}

			R.id.action_stats -> {
				router.showStatisticSheet(manga)
			}

			R.id.action_scrobbling -> {
				router.showScrobblingSelectorSheet(manga, null)
			}

			R.id.action_not_interested -> {
				viewModel.dismissFromSuggestions()
			}

			R.id.action_shortcut -> {
				activity.lifecycleScope.launch {
					if (!appShortcutManager.requestPinShortcut(manga)) {
						Snackbar.make(snackbarHost, R.string.operation_not_supported, Snackbar.LENGTH_SHORT)
							.show()
					}
				}
			}

			R.id.action_edit_override -> {
				val intent = AppRouter.overrideEditIntent(activity, manga)
				activityForResultLauncher.launch(intent)
			}

			else -> return false
		}
		return true
	}

	private fun onToolProgress(progress: BookToolsViewModel.Progress?) {
		if (progress == null) {
			progressBar?.dismiss()
			progressBar = null
			activity.invalidateOptionsMenu()
			return
		}
		val bar = progressBar ?: Snackbar.make(snackbarHost, "", Snackbar.LENGTH_INDEFINITE).also {
			progressBar = it
			it.show()
			activity.invalidateOptionsMenu()
		}
		bar.setText(
			activity.getString(
				if (progress.isExport) R.string.export_epub_running else R.string.text_copy_running,
				progress.done,
				progress.total,
			),
		)
	}

	private fun onToolResult(result: BookToolsViewModel.Result) {
		val text = when (result) {
			BookToolsViewModel.Result.ExportDone -> activity.getString(R.string.export_epub_done)
			BookToolsViewModel.Result.NothingToExport -> activity.getString(R.string.export_epub_nothing)
			is BookToolsViewModel.Result.TextCopyDone -> activity.getString(R.string.text_copy_done, result.fileName)
			BookToolsViewModel.Result.NoText -> activity.getString(R.string.text_copy_no_text)
			is BookToolsViewModel.Result.Failed -> activity.getString(
				if (result.isExport) R.string.export_epub_failed else R.string.text_copy_failed,
				result.error.getDisplayMessage(activity.resources),
			)
		}
		Snackbar.make(snackbarHost, text, Snackbar.LENGTH_LONG).show()
	}

	/** A name the system's file picker accepts: without the characters that separate folders or mean something. */
	private fun safeFileName(title: String): String =
		title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "book" }

	override fun onActivityResult(result: ActivityResult) {
		if (result.resultCode == Activity.RESULT_OK) {
			viewModel.reload()
		}
	}
}
