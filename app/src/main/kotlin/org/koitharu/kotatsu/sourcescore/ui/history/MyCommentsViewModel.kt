package org.koitharu.kotatsu.sourcescore.ui.history

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sourcescore.data.CommentHistoryItem
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.domain.CommunityCommentHistoryRepository
import javax.inject.Inject

enum class CommentHistorySegment {
	ALL,
	POSTED,
	REPLIES,
}

sealed interface MyCommentsStatusMessage {
	data object CommentDeleted : MyCommentsStatusMessage
	data object DeleteFailed : MyCommentsStatusMessage
	data class MarkedAllRead(val undoIds: List<String>) : MyCommentsStatusMessage
	data object OfflineOpenThread : MyCommentsStatusMessage
}

@Immutable
data class MyCommentsUiState(
	val isCommunityEnabled: Boolean = true,
	val isLoaded: Boolean = false,
	val isOnline: Boolean = true,
	val segment: CommentHistorySegment = CommentHistorySegment.ALL,
	val allItems: List<CommentHistoryItem> = emptyList(),
	val unreadRepliesCount: Int = 0,
	val ownAvatar: String? = null,
	val deletingIds: Set<String> = emptySet(),
	val statusMessage: MyCommentsStatusMessage? = null,
) {
	val visibleItems: List<CommentHistoryItem>
		get() = when (segment) {
			CommentHistorySegment.ALL -> allItems
			CommentHistorySegment.POSTED -> allItems.filter { it.isPosted }
			CommentHistorySegment.REPLIES -> allItems.filter { it.isReceivedReply }
		}
}

@HiltViewModel
class MyCommentsViewModel @Inject constructor(
	private val repository: CommunityCommentHistoryRepository,
	private val settings: CommunitySettings,
	networkState: NetworkState,
) : ViewModel() {

	private val selectedSegment = MutableStateFlow(CommentHistorySegment.ALL)
	private val deletingIds = MutableStateFlow<Set<String>>(emptySet())
	private val statusMessage = MutableStateFlow<MyCommentsStatusMessage?>(null)
	private val hasLoaded = MutableStateFlow(false)

	private val _openSeries = MutableSharedFlow<Manga>(extraBufferCapacity = 1)
	val openSeries: SharedFlow<Manga> = _openSeries.asSharedFlow()

	private val historyFlow = combine(
		repository.observeHistory(),
		repository.observeUnreadRepliesCount(),
		settings.observeEnabled(),
		networkState,
	) { items, unreadCount, enabled, online ->
		hasLoaded.value = true
		HistorySnapshot(
			items = items,
			unreadCount = unreadCount,
			isEnabled = enabled,
			isOnline = online,
		)
	}

	val uiState: StateFlow<MyCommentsUiState> = combine(
		historyFlow,
		selectedSegment,
		deletingIds,
		statusMessage,
	) { snapshot, segment, deleting, message ->
		MyCommentsUiState(
			isCommunityEnabled = snapshot.isEnabled,
			isLoaded = hasLoaded.value,
			isOnline = snapshot.isOnline,
			segment = segment,
			allItems = snapshot.items,
			unreadRepliesCount = snapshot.unreadCount,
			ownAvatar = settings.avatar,
			deletingIds = deleting,
			statusMessage = message,
		)
	}.stateIn(
		scope = viewModelScope,
		started = SharingStarted.WhileSubscribed(5_000L),
		initialValue = MyCommentsUiState(
			isCommunityEnabled = settings.isEnabled,
			isOnline = networkState.value,
			ownAvatar = settings.avatar,
		),
	)

	fun selectSegment(segment: CommentHistorySegment) {
		selectedSegment.value = segment
	}

	fun markReplyRead(commentId: String) {
		viewModelScope.launch {
			runCatchingCancellable { repository.markReplyRead(commentId) }
		}
	}

	fun markAllRepliesRead() {
		viewModelScope.launch {
			val marked = runCatchingCancellable { repository.markAllRepliesRead() }.getOrDefault(emptyList())
			if (marked.isNotEmpty()) {
				statusMessage.value = MyCommentsStatusMessage.MarkedAllRead(marked)
			}
		}
	}

	fun undoMarkAllRepliesRead(ids: List<String>) {
		if (ids.isEmpty()) return
		viewModelScope.launch {
			runCatchingCancellable { repository.undoMarkRepliesRead(ids) }
		}
	}

	fun deleteComment(commentId: String) {
		if (commentId in deletingIds.value) return
		deletingIds.update { it + commentId }
		viewModelScope.launch {
			try {
				val ok = runCatchingCancellable { repository.deleteComment(commentId) }.isSuccess
				statusMessage.value = if (ok) {
					MyCommentsStatusMessage.CommentDeleted
				} else {
					MyCommentsStatusMessage.DeleteFailed
				}
			} finally {
				deletingIds.update { it - commentId }
			}
		}
	}

	fun reportOfflineThreadTap() {
		statusMessage.value = MyCommentsStatusMessage.OfflineOpenThread
	}

	fun clearStatusMessage() {
		statusMessage.value = null
	}

	fun openSeriesDetails(item: CommentHistoryItem) {
		val mangaId = item.workMangaId ?: return
		viewModelScope.launch {
			val manga = runCatchingCancellable {
				repository.findLocalManga(item.entry.workId, mangaId)
			}.getOrNull()
			if (manga != null) {
				_openSeries.tryEmit(manga)
			}
		}
	}

	private data class HistorySnapshot(
		val items: List<CommentHistoryItem>,
		val unreadCount: Int,
		val isEnabled: Boolean,
		val isOnline: Boolean,
	)
}
