package org.koitharu.kotatsu.scrobbling.common.ui.unified

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.onFirst
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingWithManga
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import javax.inject.Inject

@HiltViewModel
class UnifiedScrobblingViewModel @Inject constructor(
	db: MangaDatabase,
	private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val settings: AppSettings,
) : BaseViewModel() {

	private val scrobblersById = scrobblers.associateBy { it.scrobblerService.id }

	private val _isAscending = MutableStateFlow(settings.isUnifiedScrobblerSortAscending)
	val isAscending: StateFlow<Boolean> = _isAscending.asStateFlow()

	val content: StateFlow<List<ListModel>> = combine(
		db.getScrobblingDao().observeAllWithManga()
			.onStart { loadingCounter.increment() }
			.onFirst { loadingCounter.decrement() },
		_isAscending,
	) { rows, ascending ->
		val enabledIds = scrobblers.filter { it.isEnabled }.mapTo(HashSet()) { it.scrobblerService.id }
		val items = buildUnifiedItems(
			rows = rows,
			enabledServiceIds = enabledIds,
			statusResolver = { serviceId, rawStatus ->
				scrobblersById[serviceId]?.resolveStatus(rawStatus)
			},
			ascending = ascending,
		)
		if (items.isEmpty()) {
			listOf(
				EmptyState(
					icon = R.drawable.ic_empty_history,
					textPrimary = R.string.nothing_here,
					textSecondary = R.string.scrobbling_empty_hint,
					actionStringRes = 0,
				),
			)
		} else {
			items
		}
	}.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

	fun toggleSortOrder() {
		val next = !_isAscending.value
		_isAscending.value = next
		settings.isUnifiedScrobblerSortAscending = next
	}

	companion object {

		private val serviceById = ScrobblerService.entries.associateBy { it.id }

		private val statusPriority = mapOf(
			ScrobblingStatus.READING to 0,
			ScrobblingStatus.RE_READING to 1,
			ScrobblingStatus.ON_HOLD to 2,
			ScrobblingStatus.COMPLETED to 3,
			ScrobblingStatus.PLANNED to 4,
			ScrobblingStatus.DROPPED to 5,
		)

		internal fun buildUnifiedItems(
			rows: List<ScrobblingWithManga>,
			enabledServiceIds: Set<Int>,
			statusResolver: (serviceId: Int, rawStatus: String?) -> ScrobblingStatus?,
			ascending: Boolean,
		): List<UnifiedScrobblingItem> {
			val filtered = rows.filter { it.scrobbler in enabledServiceIds }
			if (filtered.isEmpty()) {
				return emptyList()
			}
			val items = filtered.groupBy { it.mangaId }.map { (mangaId, group) ->
				val first = group.first()
				val services = group.mapNotNull { serviceById[it.scrobbler] }
					.distinct()
					.sortedBy { it.ordinal }
				val resolvedStatuses = group.mapNotNull { statusResolver(it.scrobbler, it.status) }
				val primaryStatus = resolvedStatuses.minByOrNull { statusPriority[it] ?: Int.MAX_VALUE }
				val ratedValues = group.map { it.rating }.filter { it > 0f }
				val avgRating = if (ratedValues.isNotEmpty()) {
					ratedValues.average().toFloat().coerceIn(0f, 1f)
				} else {
					0f
				}
				UnifiedScrobblingItem(
					mangaId = mangaId,
					title = first.title,
					coverUrl = first.coverUrl,
					source = MangaSource(first.source),
					status = primaryStatus,
					rating = avgRating,
					services = services,
				)
			}
			val comparator = compareBy<UnifiedScrobblingItem, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
				.thenBy { it.mangaId }
			return if (ascending) {
				items.sortedWith(comparator)
			} else {
				items.sortedWith(comparator.reversed())
			}
		}
	}
}
