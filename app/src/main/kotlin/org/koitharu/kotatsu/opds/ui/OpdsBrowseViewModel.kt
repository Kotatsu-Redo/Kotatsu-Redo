package org.koitharu.kotatsu.opds.ui

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.EventFlow
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.opds.data.OpdsAcquisition
import org.koitharu.kotatsu.opds.data.OpdsCatalogue
import org.koitharu.kotatsu.opds.data.OpdsCatalogueStore
import org.koitharu.kotatsu.opds.data.OpdsClient
import org.koitharu.kotatsu.opds.data.OpdsEntry
import org.koitharu.kotatsu.opds.data.OpdsFeed
import javax.inject.Inject

sealed interface OpdsDownloadState {

	data object Idle : OpdsDownloadState

	/** [total] is -1 when the server did not say how big the file is. */
	class Running(val done: Long, val total: Long) : OpdsDownloadState

	class Done(val manga: LocalManga) : OpdsDownloadState

	class Failed(val error: Throwable) : OpdsDownloadState
}

class OpdsFeedRequest(val url: String, val title: String)

@HiltViewModel
class OpdsBrowseViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	store: OpdsCatalogueStore,
	private val client: OpdsClient,
) : BaseViewModel() {

	val catalogue: OpdsCatalogue? = store.get(savedStateHandle.get<String>(OpdsBrowseActivity.KEY_CATALOGUE).orEmpty())

	private val startUrl: String? = savedStateHandle.get<String>(OpdsBrowseActivity.KEY_URL) ?: catalogue?.url

	val title = MutableStateFlow(savedStateHandle.get<String>(OpdsBrowseActivity.KEY_TITLE) ?: catalogue?.name.orEmpty())
	val entries = MutableStateFlow<List<OpdsEntry>>(emptyList())
	val error = MutableStateFlow<Throwable?>(null)
	val canSearch = MutableStateFlow(false)
	val openFeed: EventFlow<OpdsFeedRequest>
		get() = openFeedEvent

	val selected = MutableStateFlow<OpdsEntry?>(null)
	val download: StateFlow<OpdsDownloadState>
		get() = downloadState

	private val openFeedEvent = MutableEventFlow<OpdsFeedRequest>()
	private val downloadState = MutableStateFlow<OpdsDownloadState>(OpdsDownloadState.Idle)
	private var feed: OpdsFeed? = null
	private var nextUrl: String? = null
	private var loadJob: Job? = null
	private var downloadJob: Job? = null

	init {
		reload()
	}

	fun reload() {
		val url = startUrl
		if (catalogue == null || url == null) {
			error.value = IllegalStateException("Catalogue not found")
			return
		}
		loadJob?.cancel()
		error.value = null
		loadJob = launchLoadingJob {
			try {
				val loaded = client.loadFeed(catalogue, url)
				feed = loaded
				nextUrl = loaded.nextUrl
				entries.value = loaded.entries
				canSearch.value = loaded.searchUrl != null
				if (title.value.isEmpty()) title.value = loaded.title
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				if (isActive) error.value = e
			}
		}
	}

	fun loadMore() {
		val url = nextUrl ?: return
		val c = catalogue ?: return
		if (loadJob?.isActive == true) return
		loadJob = launchLoadingJob {
			try {
				val page = client.loadFeed(c, url)
				nextUrl = page.nextUrl
				entries.value = entries.value + page.entries
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				// Keep what is on screen; the next scroll to the end tries this page again
				errorEvent.call(e)
			}
		}
	}

	fun search(terms: String) {
		val c = catalogue ?: return
		val f = feed ?: return
		launchLoadingJob {
			try {
				val url = client.buildSearchUrl(c, f, terms)
				openFeedEvent.call(OpdsFeedRequest(url, terms))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				errorEvent.call(e)
			}
		}
	}

	fun select(entry: OpdsEntry?) {
		if (downloadJob?.isActive == true && entry != selected.value) return
		selected.value = entry
		downloadState.value = OpdsDownloadState.Idle
	}

	fun startDownload(acquisition: OpdsAcquisition) {
		val c = catalogue ?: return
		val entry = selected.value ?: return
		if (downloadJob?.isActive == true) return
		downloadState.value = OpdsDownloadState.Running(0, acquisition.length ?: -1)
		downloadJob = launchJob {
			var lastUpdate = 0L
			try {
				val manga = client.download(c, acquisition, entry.title, entry.authors) { done, total ->
					val now = System.currentTimeMillis()
					if (now - lastUpdate >= PROGRESS_INTERVAL_MS) {
						lastUpdate = now
						downloadState.value = OpdsDownloadState.Running(done, total)
					}
				}
				downloadState.value = OpdsDownloadState.Done(manga)
			} catch (e: CancellationException) {
				downloadState.value = OpdsDownloadState.Idle
				throw e
			} catch (e: Exception) {
				// Cancelling aborts the request, which surfaces as an IOException
				downloadState.value = if (isActive) OpdsDownloadState.Failed(e) else OpdsDownloadState.Idle
			}
		}
	}

	fun cancelDownload() {
		downloadJob?.cancel()
	}

	private companion object {

		const val PROGRESS_INTERVAL_MS = 200L
	}
}
