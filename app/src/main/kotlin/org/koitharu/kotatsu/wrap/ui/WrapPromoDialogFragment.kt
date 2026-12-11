package org.koitharu.kotatsu.wrap.ui

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.wrap.domain.WrapAvailability
import org.koitharu.kotatsu.wrap.ui.common.LocalWrapCovers
import org.koitharu.kotatsu.wrap.ui.common.WrapCovers
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Hosts [WrapPromoPopup] as a centred dialog over a dimmed screen. Before the card appears it looks
 * up the reader's three most-read series of the Wrap year (by reading time), falling back to the
 * most recent history, so the header deals real covers from their own library.
 */
@AndroidEntryPoint
class WrapPromoDialogFragment : DialogFragment() {

	@Inject
	lateinit var imageLoader: ImageLoader

	@Inject
	lateinit var database: MangaDatabase

	/** Null until the lookup finishes; the card waits for it so its header is laid out once. */
	private var covers by mutableStateOf<List<PromoCover>?>(null)

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setStyle(STYLE_NO_TITLE, 0)
		lifecycleScope.launch {
			covers = withTimeoutOrNull(LOOKUP_BUDGET_MS) { findCovers() }.orEmpty()
		}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
		super.onCreateDialog(savedInstanceState).apply {
			setCanceledOnTouchOutside(true)
		}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		val wrapCovers = WrapCovers(requireContext().applicationContext, imageLoader)
		return ComposeView(requireContext()).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent {
				CompositionLocalProvider(LocalWrapCovers provides wrapCovers) {
					WrapTheme {
						val found = covers
						if (found != null) {
							val urls = remember(found) { found.map { it.url } }
							val sources = remember(found) { found.map { it.source } }
							WrapPromoPopup(
								year = WrapAvailability.WRAP_YEAR,
								coverUrls = urls,
								coverSources = sources,
								onOpenWrap = ::openWrap,
								onDismiss = ::dismissAllowingStateLoss,
							)
						}
					}
				}
			}
		}
	}

	override fun onStart() {
		super.onStart()
		// The card draws its own shape and margins; the window only spans the width and dims behind.
		dialog?.window?.run {
			setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
			setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
			setDimAmount(DIM_AMOUNT)
		}
	}

	private fun openWrap() {
		// Taken from the activity before dismissing: once detached, the fragment has no context to start from.
		val router = activity?.router
		dismissAllowingStateLoss()
		router?.showWrapAnnouncement(skipAnnouncement = true)
	}

	private suspend fun findCovers(): List<PromoCover> = withContext(Dispatchers.Default) {
		try {
			topCoversOfYear().ifEmpty { recentCovers() }
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
			emptyList()
		}
	}

	/** One query over the year's reading sessions, summed per series. */
	private suspend fun topCoversOfYear(): List<PromoCover> {
		val zone = ZoneId.systemDefault()
		val year = WrapAvailability.WRAP_YEAR
		val from = LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
		val to = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
		return database.getStatsDao().getSessionRows(from, to, emptySet())
			.filter { it.coverUrl.isNotBlank() }
			.groupBy { it.mangaId }
			.values
			.sortedByDescending { group -> group.sumOf { it.duration } }
			.take(MAX_COVERS)
			.map { group -> group.first().let { PromoCover(it.coverUrl, MangaSource(it.source)) } }
	}

	/** Without reading stats (tracking off, or a fresh install with history restored): the latest history. */
	private suspend fun recentCovers(): List<PromoCover> =
		database.getHistoryDao().findAll(offset = 0, limit = MAX_COVERS * 2)
			.map { it.manga }
			.filter { it.coverUrl.isNotBlank() }
			.distinctBy { it.id }
			.take(MAX_COVERS)
			.map { PromoCover(it.coverUrl, MangaSource(it.source)) }

	private data class PromoCover(val url: String, val source: MangaSource)

	companion object {

		private const val TAG = "wrap_promo_popup"
		private const val MAX_COVERS = 3
		private const val LOOKUP_BUDGET_MS = 1000L
		private const val DIM_AMOUNT = 0.6f

		fun show(fm: FragmentManager) {
			if (fm.findFragmentByTag(TAG) == null && !fm.isStateSaved) {
				WrapPromoDialogFragment().show(fm, TAG)
			}
		}
	}
}
