package org.koitharu.kotatsu.scrobbling.common.ui.unified

import org.koitharu.kotatsu.list.ui.ListModelDiffCallback
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus

data class UnifiedScrobblingItem(
	val mangaId: Long,
	val title: String,
	val coverUrl: String,
	val source: MangaSource,
	val status: ScrobblingStatus?,
	val rating: Float,
	val services: List<ScrobblerService>,
) : ListModel {

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is UnifiedScrobblingItem && other.mangaId == mangaId
	}

	override fun getChangePayload(previousState: ListModel): Any? = when {
		previousState !is UnifiedScrobblingItem -> null
		previousState.status != status ||
			previousState.rating != rating ||
			previousState.services != services -> ListModelDiffCallback.PAYLOAD_ANYTHING_CHANGED
		else -> super.getChangePayload(previousState)
	}
}
