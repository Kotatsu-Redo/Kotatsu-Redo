package org.koitharu.kotatsu.explore.ui.model

import org.koitharu.kotatsu.list.ui.model.ListModel

data class ExploreWrapBanner(
	val year: Int,
) : ListModel {

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is ExploreWrapBanner
	}
}
