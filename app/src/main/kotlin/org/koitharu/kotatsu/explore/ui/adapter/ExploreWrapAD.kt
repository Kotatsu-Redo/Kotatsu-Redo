package org.koitharu.kotatsu.explore.ui.adapter

import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegate
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.explore.ui.model.ExploreWrapBanner
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.wrap.ui.WrapBanner
import org.koitharu.kotatsu.wrap.ui.WrapTheme

/**
 * The Wrap banner is Compose inside the RecyclerView: the view keeps the id the fragment's click
 * listener switches on, and the composition is released with the view holder.
 */
fun exploreWrapBannerAD(
	clickListener: View.OnClickListener,
) = adapterDelegate<ExploreWrapBanner, ListModel>(
	layout = 0,
	layoutInflater = { parent: ViewGroup, _: Int ->
		ComposeView(parent.context).apply {
			id = R.id.button_wrap
			layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
		}
	},
) {
	val year = mutableIntStateOf(0)
	val view = itemView as ComposeView
	view.setContent {
		WrapTheme {
			WrapBanner(year = year.intValue, onClick = { clickListener.onClick(view) })
		}
	}
	bind {
		year.intValue = item.year
	}
}
