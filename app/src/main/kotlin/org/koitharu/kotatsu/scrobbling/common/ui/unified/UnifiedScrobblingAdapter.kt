package org.koitharu.kotatsu.scrobbling.common.ui.unified

import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.emptyStateListAD
import org.koitharu.kotatsu.list.ui.model.ListModel

class UnifiedScrobblingAdapter(
	clickListener: OnListItemClickListener<UnifiedScrobblingItem>,
) : BaseListAdapter<ListModel>() {

	init {
		addDelegate(ListItemType.STATE_EMPTY, emptyStateListAD(null))
		addDelegate(ListItemType.MANGA_SCROBBLING, unifiedScrobblingAD(clickListener))
	}
}
