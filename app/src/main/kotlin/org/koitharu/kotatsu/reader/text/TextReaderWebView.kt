package org.koitharu.kotatsu.reader.text

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import org.koitharu.kotatsu.R

/** The text reader's WebView. It adds Highlight and Note to the menu that comes up when text is selected. */
class TextReaderWebView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : WebView(context, attrs) {

	/** What the two entries do; null leaves the system's menu as it is. */
	interface SelectionActions {
		fun onHighlight(mode: ActionMode)
		fun onNote(mode: ActionMode)
	}

	var selectionActions: SelectionActions? = null

	override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
		val actions = selectionActions
		if (callback == null || actions == null) {
			return super.startActionMode(callback, type)
		}
		return super.startActionMode(Wrapper(context, callback, actions), type)
	}

	private class Wrapper(
		private val context: Context,
		private val inner: ActionMode.Callback,
		private val actions: SelectionActions,
	) : ActionMode.Callback2() {

		override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
			val created = inner.onCreateActionMode(mode, menu)
			if (created) {
				addEntries(menu)
			}
			return created
		}

		// The system's menu may rebuild itself as the selection grows, so the entries are made sure of each time
		override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
			val changed = inner.onPrepareActionMode(mode, menu)
			addEntries(menu)
			return changed
		}

		override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = when (item.itemId) {
			ID_HIGHLIGHT -> {
				actions.onHighlight(mode)
				true
			}

			ID_NOTE -> {
				actions.onNote(mode)
				true
			}

			else -> inner.onActionItemClicked(mode, item)
		}

		override fun onDestroyActionMode(mode: ActionMode) = inner.onDestroyActionMode(mode)

		override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
			if (inner is ActionMode.Callback2) {
				inner.onGetContentRect(mode, view, outRect)
			} else {
				super.onGetContentRect(mode, view, outRect)
			}
		}

		// The floating toolbar shows items in menu order and puts the rest in its overflow. The menu refuses a negative
		// order, so both take 0, the lowest there is: the system's items start higher, and an equal order keeps Highlight
		// before Note
		private fun addEntries(menu: Menu) {
			val missing = menu.findItem(ID_HIGHLIGHT) == null || menu.findItem(ID_NOTE) == null
			if (missing) {
				menu.removeItem(ID_HIGHLIGHT)
				menu.removeItem(ID_NOTE)
				// The floating toolbar puts the items that must be shown before the others, and only then goes by
				// order; the WebView's own (Copy, Share…) are of that kind, so ours have to be too to come first
				menu.add(Menu.NONE, ID_HIGHLIGHT, 0, context.getString(R.string.text_reader_highlight))
					.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
				menu.add(Menu.NONE, ID_NOTE, 0, context.getString(R.string.text_reader_note))
					.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
			}
		}
	}

	private companion object {
		const val ID_HIGHLIGHT = 0x4b520001
		const val ID_NOTE = 0x4b520002
	}
}
