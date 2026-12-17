package org.koitharu.kotatsu.sourcescore.ui

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sourcescore.data.ApiErrorDto
import org.koitharu.kotatsu.sourcescore.data.CommentDto
import org.koitharu.kotatsu.sourcescore.data.CommentRulesDto
import org.koitharu.kotatsu.sourcescore.data.CommunityApi
import org.koitharu.kotatsu.sourcescore.data.CommunityApiException
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.domain.CommunityCommentHistoryRepository
import org.koitharu.kotatsu.sourcescore.domain.CommunityWorkResolver
import java.time.Instant
import javax.inject.Inject

/** What the sheet is being asked to do, so the send button can say so and refuse to double-fire. */
enum class ComposeMode { NEW, REPLY, EDIT }

/** Optional initial action when opening a thread from a history card. */
enum class InitialCommentAction { VIEW, REPLY, EDIT }

data class ComposeTarget(
	val mode: ComposeMode = ComposeMode.NEW,
	/** The comment being replied to or edited. */
	val comment: CommentDto? = null,
) {
	val isEditing: Boolean get() = mode == ComposeMode.EDIT
}

/**
 * A rejection worth showing the user, as opposed to a network failure worth swallowing.
 *
 * Carries the server's code and its data rather than a sentence: the server holds no translations,
 * so the sentence is built in the sheet from the app's own string resources (PLAN.md §3).
 */
data class CommentRejection(val error: ApiErrorDto)

@HiltViewModel
class CommunityCommentsViewModel @Inject constructor(
	private val api: CommunityApi,
	private val resolver: CommunityWorkResolver,
	private val historyRepository: CommunityCommentHistoryRepository,
	private val settings: CommunitySettings,
) : ViewModel() {

	val comments = MutableLiveData<List<CommentDto>>(emptyList())
	val total = MutableLiveData(0)
	val otherLanguages = MutableLiveData<Map<String, Int>>(emptyMap())

	/** The server's own limits, so the app never enforces a rule the server has since relaxed. */
	val rules = MutableLiveData(CommentRulesDto())
	val isLoading = MutableLiveData(false)
	val isSending = MutableLiveData(false)
	val compose = MutableLiveData(ComposeTarget())

	/** Set once and cleared when shown: a rejection must not re-appear on every rotation. */
	val rejection = MutableLiveData<CommentRejection?>()
	val loadFailed = MutableLiveData(false)
	/** Set once when a focused comment could not be found even after paging through the thread. */
	val targetNotFound = MutableLiveData(false)

	private var workId: String? = null
	private var chapterId: Long? = null
	private var chapterLabel: String? = null
	private var sort: String = SORT_TOP
	private var inFlight: Job? = null

	fun start(
		workId: String,
		chapterId: Long?,
		focusCommentId: String? = null,
		chapterLabel: String? = null,
	) {
		if (this.workId == workId && this.chapterId == chapterId && comments.value?.isNotEmpty() == true) return
		this.workId = workId
		this.chapterId = chapterId
		this.chapterLabel = chapterLabel
		reload(focusCommentId = focusCommentId)
	}

	fun setSort(value: String) {
		if (sort == value) return
		sort = value
		reload()
	}

	fun currentSort(): String = sort

	fun reload(focusCommentId: String? = null) {
		val id = workId ?: return
		inFlight?.cancel()
		inFlight = viewModelScope.launch {
			isLoading.value = true
			loadFailed.value = false
			targetNotFound.value = false
			val scopeBefore = settings.accountScope()
			runCatchingCancellable {
				fetchPagesUntilTarget(id, focusCommentId)
			}
				.onSuccess { fetched ->
					val ordered = fetched.comments.threadOrdered()
					comments.value = ordered
					total.value = fetched.total
					otherLanguages.value = fetched.byLanguage
					rules.value = fetched.rules
					if (focusCommentId != null && ordered.none { it.id == focusCommentId }) {
						targetNotFound.value = true
					}
					val currentScope = settings.accountScope()
					if (currentScope != null && (scopeBefore == null || scopeBefore == currentScope)) {
						val effectiveWorkId = workId ?: id
						runCatchingCancellable {
							historyRepository.reconcileThread(
								workId = effectiveWorkId,
								chapterId = chapterId,
								comments = ordered,
								chapterLabel = chapterLabel,
								scopeOverride = currentScope,
							)
						}
					}
				}
				.onFailure { loadFailed.value = true }
			isLoading.value = false
		}
	}

	fun markReplyRead(commentId: String) {
		viewModelScope.launch {
			runCatchingCancellable { historyRepository.markReplyRead(commentId) }
		}
	}

	fun consumeTargetNotFound() {
		targetNotFound.value = false
	}

	private suspend fun fetchPagesUntilTarget(
		id: String,
		focusCommentId: String?,
	): FetchedThread {
		val accumulated = LinkedHashMap<String, CommentDto>()
		var offset = 0
		var firstPage: org.koitharu.kotatsu.sourcescore.data.CommentPageDto? = null
		var pagesLoaded = 0

		while (pagesLoaded < MAX_FOCUS_PAGES) {
			val page = withCanonicalWork(id) { canonical ->
				api.fetchComments(
					workId = canonical,
					chapterId = chapterId,
					sort = sort,
					limit = PAGE_LIMIT,
					offset = offset,
				)
			}
			if (firstPage == null) {
				firstPage = page
			}
			var addedAny = false
			for (comment in page.comments) {
				if (accumulated.putIfAbsent(comment.id, comment) == null) {
					addedAny = true
				}
			}
			pagesLoaded++
			if (focusCommentId == null || accumulated.containsKey(focusCommentId)) {
				break
			}
			val rootCount = page.comments.count { it.parentId == null }
			if (!addedAny || rootCount < PAGE_LIMIT || offset + PAGE_LIMIT >= page.total) {
				break
			}
			offset += PAGE_LIMIT
		}

		val meta = checkNotNull(firstPage)
		return FetchedThread(
			comments = accumulated.values.toList(),
			total = meta.total,
			byLanguage = meta.byLanguage,
			rules = meta.rules,
		)
	}

	private data class FetchedThread(
		val comments: List<CommentDto>,
		val total: Int,
		val byLanguage: Map<String, Int>,
		val rules: CommentRulesDto,
	)

	fun replyTo(comment: CommentDto) {
		compose.value = ComposeTarget(ComposeMode.REPLY, comment)
	}

	fun editOwn(comment: CommentDto) {
		compose.value = ComposeTarget(ComposeMode.EDIT, comment)
	}

	fun cancelCompose() {
		compose.value = ComposeTarget()
	}

	/**
	 * @return true when the draft was accepted, so the caller can clear the input. A rejection leaves
	 *  the text exactly where the user left it - being told to rewrite and losing what you wrote is
	 *  the worst possible combination.
	 */
	suspend fun send(body: String, isSpoiler: Boolean): Boolean {
		val id = workId ?: return false
		val target = compose.value ?: ComposeTarget()
		if (isSending.value == true) return false
		isSending.value = true
		try {
			val scopeBefore = settings.accountScope()
			val result = runCatchingCancellable {
				if (target.isEditing) {
					api.editComment(requireNotNull(target.comment).id, body)
				} else {
					withCanonicalWork(id) { canonical ->
						api.postComment(
							workId = canonical,
							body = body,
							parentId = target.comment?.id,
							chapterId = chapterId,
							isSpoiler = isSpoiler,
						)
					}
				}
			}
			val saved = result.getOrElse { error ->
				// Logged because a rejection the user never sees is indistinguishable from the send
				// button doing nothing, and that is what a lost exception looks like from outside.
				android.util.Log.w(
					"CommunityComments",
					"post failed: " + error.javaClass.simpleName + ": " + error.message,
				)
				if (error is CommunityApiException) rejection.value = CommentRejection(error.error)
				return false
			}
			val effectiveWorkId = workId ?: id
			val currentScope = settings.accountScope()
			if (currentScope != null && (scopeBefore == null || scopeBefore == currentScope)) {
				runCatchingCancellable {
					if (target.isEditing) {
						historyRepository.recordEditedComment(
							comment = saved,
							workIdHint = effectiveWorkId,
							chapterIdHint = chapterId,
							chapterLabel = chapterLabel,
							scopeOverride = currentScope,
						)
					} else {
						historyRepository.recordPostedComment(
							workId = effectiveWorkId,
							chapterId = chapterId,
							comment = saved,
							chapterLabel = chapterLabel,
							scopeOverride = currentScope,
						)
					}
				}
			}
			compose.value = ComposeTarget()
			reload(focusCommentId = saved.id)
			return true
		} finally {
			isSending.value = false
		}
	}

	/**
	 * Votes, updating the one row rather than reloading.
	 *
	 * A full reload would re-sort the list under the user's thumb, which makes voting on a second
	 * comment a game of chase.
	 */
	fun vote(comment: CommentDto, value: Int) {
		viewModelScope.launch {
			// The bound row can lag the list after a quick second tap; toggle against the latest copy.
			val current = comments.value?.firstOrNull { it.id == comment.id }?.myVote ?: comment.myVote
			// Withdrawing sends 0; the server restores whatever vote this one replaced.
			val next = if (current == value) 0 else value
			runCatchingCancellable { api.voteComment(comment.id, next) }
				.onSuccess { updated ->
					replace(updated)
					runCatchingCancellable { historyRepository.recordVotedComment(updated) }
				}
		}
	}

	fun delete(comment: CommentDto) {
		viewModelScope.launch {
			runCatchingCancellable { historyRepository.deleteComment(comment.id) }.onSuccess { reload() }
		}
	}

	fun dispute(blockId: String) {
		viewModelScope.launch { runCatchingCancellable { api.disputeFilterBlock(blockId) } }
	}

	fun consumeRejection() {
		rejection.value = null
	}

	private fun replace(updated: CommentDto) {
		comments.value = comments.value.orEmpty().map { if (it.id == updated.id) updated else it }
	}

	private suspend fun <T> withCanonicalWork(id: String, request: suspend (String) -> T): T =
		try {
			request(id)
		} catch (error: CommunityApiException) {
			val movedTo = error.error.movedTo
			if (error.error.error != ApiErrorDto.WORK_MOVED || movedTo.isNullOrBlank()) throw error
			resolver.repoint(id, movedTo)
			if (workId == id) workId = movedTo
			request(movedTo)
		}

	companion object {
		const val SORT_TOP = "top"
		const val SORT_NEW = "new"
		private const val PAGE_LIMIT = 25
		private const val MAX_FOCUS_PAGES = 20
	}
}

/**
 * Keeps the server's root ranking, then lays each reply tree out chronologically.
 *
 * The server deliberately does not sort the recursive result because doing so forces PostgreSQL to
 * materialize an arbitrarily large thread before applying its safety limit. Ordering here is cheap
 * (at most 500 comments) and also makes truncated or older-server responses deterministic.
 */
internal fun List<CommentDto>.threadOrdered(): List<CommentDto> {
	if (size < 2) return this
	val children = groupBy(CommentDto::parentId)
	val result = ArrayList<CommentDto>(size)
	val seen = HashSet<String>(size)

	fun append(comment: CommentDto) {
		if (!seen.add(comment.id)) return
		result += comment
		children[comment.id].orEmpty()
			.sortedWith(COMMENT_CHRONOLOGICAL)
			.forEach(::append)
	}

	// Root order is already the requested "top" or "new" order and must not be changed.
	children[null].orEmpty().forEach(::append)
	// Defensive fallback for a truncated response whose parent was omitted, or malformed cyclic data.
	filter { it.id !in seen }.sortedWith(COMMENT_CHRONOLOGICAL).forEach(::append)
	return result
}

private val COMMENT_CHRONOLOGICAL = compareBy<CommentDto>(
	{ runCatching { Instant.parse(it.createdAt) }.getOrNull() },
	{ it.id },
)
