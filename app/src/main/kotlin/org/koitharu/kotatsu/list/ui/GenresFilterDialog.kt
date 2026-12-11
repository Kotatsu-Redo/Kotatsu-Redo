package org.koitharu.kotatsu.list.ui

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R

/**
 * Multi-choice genre filter dialog shared by Favourites and History quick filters.
 */
fun showGenresFilterDialog(
	context: Context,
	genres: List<String>,
	selected: Set<String>,
	onApply: (Set<String>) -> Unit,
) {
	if (genres.isEmpty()) {
		return
	}
	val selectedLower = selected.mapTo(HashSet(selected.size)) { it.lowercase() }
	val items = genres.toTypedArray()
	val checked = BooleanArray(items.size) { index -> items[index].lowercase() in selectedLower }
	val chosen = LinkedHashSet<String>()
	for (i in items.indices) {
		if (checked[i]) {
			chosen.add(items[i])
		}
	}
	MaterialAlertDialogBuilder(context)
		.setTitle(R.string.genres)
		.setMultiChoiceItems(items, checked) { _, which, isChecked ->
			if (isChecked) {
				chosen.add(items[which])
			} else {
				chosen.remove(items[which])
			}
		}
		.setPositiveButton(android.R.string.ok) { _, _ ->
			onApply(chosen)
		}
		.setNeutralButton(R.string.reset) { _, _ ->
			onApply(emptySet())
		}
		.setNegativeButton(android.R.string.cancel, null)
		.show()
}
