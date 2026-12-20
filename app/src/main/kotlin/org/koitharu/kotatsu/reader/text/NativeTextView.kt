package org.koitharu.kotatsu.reader.text

import android.content.Context
import android.graphics.Rect
import android.text.Spanned
import android.text.style.ClickableSpan
import android.util.AttributeSet
import android.view.ActionMode
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.widget.AppCompatTextView
import org.koitharu.kotatsu.R

/**
 * Native selectable book TextView with custom Highlight and Note entries in the floating selection
 * toolbar, clickable links/highlights, and tap-zone detection that never interferes with scrolling.
 */
class NativeTextView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = android.R.attr.textViewStyle,
) : AppCompatTextView(context, attrs, defStyleAttr) {

	interface Callbacks {
		fun onHighlightSelection(blockIndex: Int, start: Int, end: Int, quote: String)
		fun onNoteSelection(blockIndex: Int, start: Int, end: Int, quote: String)
		fun onDefineSelection(text: String)
		fun onTranslateSelection(text: String)
		fun onTap(fractionX: Float, blockIndex: Int = -1, charOffset: Int = 0)
	}

	var blockIndex: Int = 0
	var sliceOffset: Int = 0
	var callbacks: Callbacks? = null

	private val tapDetector = GestureDetector(
		context,
		object : GestureDetector.SimpleOnGestureListener() {
			override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
				if (hasSelection()) {
					return false
				}
				if (tryClickSpan(e)) {
					return true
				}
				val rootWidth = rootView.width.coerceAtLeast(1).toFloat()
				val fraction = (e.rawX / rootWidth).coerceIn(0f, 1f)
				val tapOffset = tapCharOffset(e)
				callbacks?.onTap(fraction, blockIndex, tapOffset)
				return true
			}
		},
	)

	init {
		setTextIsSelectable(true)
		isLongClickable = true
		customSelectionActionModeCallback = SelectionCallback()
	}

	override fun onTouchEvent(event: MotionEvent): Boolean {
		tapDetector.onTouchEvent(event)
		return super.onTouchEvent(event)
	}

	private fun tapCharOffset(event: MotionEvent): Int {
		val layout = layout ?: return sliceOffset
		val x = (event.x - totalPaddingLeft + scrollX).coerceAtLeast(0f)
		val y = (event.y - totalPaddingTop + scrollY).toInt().coerceIn(0, layout.height.coerceAtLeast(0))
		val line = layout.getLineForVertical(y)
		val localOffset = layout.getOffsetForHorizontal(line, x).coerceIn(0, text.length)
		return sliceOffset + localOffset
	}

	private fun tryClickSpan(event: MotionEvent): Boolean {
		val spanned = text as? Spanned ?: return false
		val layout = layout ?: return false
		val x = (event.x - totalPaddingLeft + scrollX).toInt()
		val y = (event.y - totalPaddingTop + scrollY).toInt()
		if (y < 0 || y > layout.height) return false
		val line = layout.getLineForVertical(y)
		if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return false
		val offset = layout.getOffsetForHorizontal(line, x.toFloat())
		val spans = spanned.getSpans(offset, offset, ClickableSpan::class.java)
		if (spans.isNotEmpty()) {
			spans[0].onClick(this)
			return true
		}
		return false
	}

	private inner class SelectionCallback : ActionMode.Callback2() {

		override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
			addEntries(menu)
			return true
		}

		override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
			addEntries(menu)
			return true
		}

		override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
			if (item.itemId != ID_HIGHLIGHT &&
				item.itemId != ID_NOTE &&
				item.itemId != ID_DEFINE &&
				item.itemId != ID_TRANSLATE
			) {
				return false
			}
			val selStart = selectionStart
			val selEnd = selectionEnd
			val min = minOf(selStart, selEnd).coerceAtLeast(0)
			val max = maxOf(selStart, selEnd).coerceAtMost(text.length)
			if (max <= min) {
				mode.finish()
				return true
			}
			val quote = text.subSequence(min, max).toString().trim().take(1000)
			val absStart = sliceOffset + min
			val absEnd = sliceOffset + max
			mode.finish()
			if (quote.isNotEmpty()) {
				when (item.itemId) {
					ID_HIGHLIGHT -> callbacks?.onHighlightSelection(blockIndex, absStart, absEnd, quote)
					ID_NOTE -> callbacks?.onNoteSelection(blockIndex, absStart, absEnd, quote)
					ID_DEFINE -> callbacks?.onDefineSelection(quote)
					ID_TRANSLATE -> callbacks?.onTranslateSelection(quote)
				}
			}
			return true
		}

		override fun onDestroyActionMode(mode: ActionMode) = Unit

		override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
			super.onGetContentRect(mode, view, outRect)
		}

		private fun addEntries(menu: Menu) {
			if (menu.findItem(ID_HIGHLIGHT) == null) {
				menu.add(Menu.NONE, ID_HIGHLIGHT, 0, context.getString(R.string.text_reader_highlight))
					.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
			}
			if (menu.findItem(ID_NOTE) == null) {
				menu.add(Menu.NONE, ID_NOTE, 0, context.getString(R.string.text_reader_note))
					.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
			}
			if (menu.findItem(ID_DEFINE) == null) {
				menu.add(Menu.NONE, ID_DEFINE, 1, context.getString(R.string.text_reader_define))
					.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			}
			if (menu.findItem(ID_TRANSLATE) == null) {
				menu.add(Menu.NONE, ID_TRANSLATE, 1, context.getString(R.string.text_reader_translate))
					.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			}
		}
	}

	private companion object {
		const val ID_HIGHLIGHT = 0x4b520001
		const val ID_NOTE = 0x4b520002
		const val ID_DEFINE = 0x4b520003
		const val ID_TRANSLATE = 0x4b520004
	}
}
