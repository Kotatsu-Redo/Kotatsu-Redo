package org.koitharu.kotatsu.scrobbling.common.ui.pending

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.data.PendingTrackerMatch
import org.koitharu.kotatsu.scrobbling.common.data.TrackingPendingStore
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import javax.inject.Inject

@HiltViewModel
class PendingTrackerMatchViewModel @Inject constructor(
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val pendingStore: TrackingPendingStore,
) : ViewModel() {

	data class UiState(
		val pending: PendingTrackerMatch? = null,
		val query: String = "",
		val candidates: List<ScrobblerManga> = emptyList(),
		val isSearching: Boolean = false,
		val isLinking: Boolean = false,
		val errorMessage: String? = null,
		val isDone: Boolean = false,
	)

	private val _uiState = MutableStateFlow(UiState())
	val uiState: StateFlow<UiState> = _uiState.asStateFlow()

	fun load(mangaId: Long, serviceId: Int) {
		val match = pendingStore.peekForManga(mangaId).firstOrNull { it.serviceId == serviceId }
			?: pendingStore.peekForManga(mangaId).firstOrNull()
		if (match == null) {
			_uiState.update { it.copy(isDone = true) }
			return
		}
		_uiState.value = UiState(
			pending = match,
			query = match.mangaTitle,
			candidates = match.toScrobblerMangaList(),
		)
	}

	fun updateQuery(newQuery: String) {
		_uiState.update { it.copy(query = newQuery) }
	}

	fun search() {
		val pending = _uiState.value.pending ?: return
		val service = pending.service ?: return
		val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return
		val q = _uiState.value.query.trim()
		if (q.isEmpty()) return

		viewModelScope.launch(Dispatchers.Default) {
			_uiState.update { it.copy(isSearching = true, errorMessage = null) }
			val results = runCatchingCancellable {
				scrobbler.findManga(q, 0)
			}
			results.onSuccess { list ->
				_uiState.update { it.copy(isSearching = false, candidates = list) }
			}.onFailure { err ->
				err.printStackTraceDebug()
				_uiState.update { it.copy(isSearching = false, errorMessage = err.message ?: "Search failed") }
			}
		}
	}

	fun linkCandidate(candidate: ScrobblerManga) {
		val pending = _uiState.value.pending ?: return
		val service = pending.service ?: return
		val scrobbler = scrobblers.firstOrNull { it.scrobblerService == service } ?: return

		viewModelScope.launch(Dispatchers.Default) {
			_uiState.update { it.copy(isLinking = true, errorMessage = null) }
			val result = runCatchingCancellable {
				scrobbler.linkAndSyncNonDowngrading(
					mangaId = pending.mangaId,
					targetId = candidate.id,
					localChapter = pending.localChapter,
				)
			}
			result.onSuccess {
				pendingStore.consume(pending.mangaId, service)
				_uiState.update { it.copy(isLinking = false, isDone = true) }
			}.onFailure { err ->
				err.printStackTraceDebug()
				_uiState.update { it.copy(isLinking = false, errorMessage = err.message ?: "Link failed") }
			}
		}
	}

	fun skipSeries() {
		val pending = _uiState.value.pending ?: return
		val service = pending.service ?: return
		pendingStore.dismiss(service, pending.mangaId)
		_uiState.update { it.copy(isDone = true) }
	}

	fun dismissForNow() {
		val pending = _uiState.value.pending ?: return
		val service = pending.service ?: return
		pendingStore.consume(pending.mangaId, service)
		_uiState.update { it.copy(isDone = true) }
	}
}
