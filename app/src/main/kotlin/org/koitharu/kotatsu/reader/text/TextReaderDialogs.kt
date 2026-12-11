package org.koitharu.kotatsu.reader.text

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.databinding.ItemTextBookmarkBinding
import org.koitharu.kotatsu.databinding.ItemTextChapterBinding
import org.koitharu.kotatsu.databinding.ItemTextHighlightBinding
import org.koitharu.kotatsu.databinding.SheetTextHighlightBinding
import org.koitharu.kotatsu.databinding.SheetTextListBinding
import org.koitharu.kotatsu.databinding.SheetTextMessageBinding
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.reader.text.highlight.HighlightPalette
import org.koitharu.kotatsu.reader.text.highlight.TextHighlight
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * Material 3 bottom sheets for the Book / Novel reader: highlight (surline) & note editor,
 * chapters/contents list, bookmarks, highlights list, sleep timer, and footnotes.
 */
object TextReaderDialogs {

	internal fun searchHeader(context: Context, outcome: BookSearchOutcome): String {
		val lines = ArrayList<String>(2)
		if (outcome.hits.isEmpty()) {
			lines.add(context.getString(R.string.text_reader_search_none))
		} else if (outcome.truncated) {
			lines.add(context.getString(R.string.text_reader_search_truncated, outcome.hits.size))
		} else {
			lines.add(context.getString(R.string.text_reader_search_found, outcome.hits.size))
		}
		if (outcome.skipped > 0) {
			lines.add(context.getString(R.string.text_reader_search_skipped, outcome.skipped))
		}
		return lines.joinToString(" · ")
	}

	internal fun snippetText(snippet: BookSearch.Snippet, accent: Int): CharSequence {
		val sb = SpannableStringBuilder(snippet.before)
		val start = sb.length
		sb.append(snippet.match)
		sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		sb.setSpan(ForegroundColorSpan(accent), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		sb.append(snippet.after)
		return sb
	}

	// ---- highlight (surline) & note sheet --------------------------------------------------------------------------

	/**
	 * Centered Material 3 dialog for highlighting ("surline"), adding a note, or editing an existing highlight.
	 * Centered above the soft keyboard so typing a note is never hidden behind the IME.
	 */
	fun showHighlightEditor(
		context: Context,
		quote: String,
		initialColor: Int = HighlightPalette.DEFAULT,
		initialNote: String? = null,
		startWithNote: Boolean = false,
		canDelete: Boolean = false,
		onSave: (color: Int, note: String?) -> Unit,
		onDelete: (() -> Unit)? = null,
	) {
		val binding = SheetTextHighlightBinding.inflate(LayoutInflater.from(context))
		val scroll = NestedScrollView(context).apply {
			isFillViewport = false
			addView(
				binding.root,
				ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
			)
		}
		val dialog = MaterialAlertDialogBuilder(context)
			.setView(scroll)
			.create()

		var selectedColor = HighlightPalette.normalize(initialColor)
		val density = context.resources.displayMetrics.density
		val swatchSize = (44 * density).roundToInt()
		val primary = MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorPrimary)
		val surfaceHigh = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurfaceContainerHigh)

		binding.textTitle.setText(
			if (startWithNote || !initialNote.isNullOrBlank()) R.string.text_reader_note else R.string.text_reader_highlight,
		)
		binding.textQuote.text = "“${quote.trim().take(260)}”"

		val swatchViews = ArrayList<FrameLayout>(HighlightPalette.COUNT)

		fun applyColorTint(colorIdx: Int) {
			val swatch = HighlightPalette.SWATCHES[colorIdx]
			binding.stripe.setBackgroundColor(swatch)
			binding.cardQuote.setCardBackgroundColor(ColorUtils.blendARGB(surfaceHigh, swatch, 0.16f))
			swatchViews.forEachIndexed { idx, frame ->
				val active = idx == colorIdx
				frame.background = GradientDrawable().apply {
					shape = GradientDrawable.OVAL
					setColor(HighlightPalette.SWATCHES[idx])
					setStroke(
						((if (active) 3f else 1f) * density).roundToInt(),
						if (active) primary else ColorUtils.setAlphaComponent(Color.BLACK, 45),
					)
				}
				frame.getChildAt(0).isVisible = active
				frame.isSelected = active
			}
		}

		val colorNames = intArrayOf(
			R.string.text_reader_color_yellow,
			R.string.text_reader_color_green,
			R.string.text_reader_color_blue,
			R.string.text_reader_color_pink,
		)
		binding.rowColors.removeAllViews()
		for (idx in 0 until HighlightPalette.COUNT) {
			val frame = FrameLayout(context).apply {
				layoutParams = LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
					marginEnd = (14 * density).roundToInt()
				}
				isClickable = true
				isFocusable = true
				colorNames.getOrNull(idx)?.let { contentDescription = context.getString(it) }
				setOnClickListener {
					selectedColor = idx
					applyColorTint(idx)
				}
			}
			val check = ImageView(context).apply {
				setImageResource(R.drawable.ic_check)
				setColorFilter(Color.BLACK)
				layoutParams = FrameLayout.LayoutParams(
					(20 * density).roundToInt(),
					(20 * density).roundToInt(),
					Gravity.CENTER,
				)
			}
			frame.addView(check)
			binding.rowColors.addView(frame)
			swatchViews += frame
		}
		applyColorTint(selectedColor)

		val showNoteInitially = startWithNote || !initialNote.isNullOrBlank()
		binding.editNote.setText(initialNote.orEmpty())
		binding.editNote.setSelection(binding.editNote.text?.length ?: 0)
		binding.layoutNote.isVisible = showNoteInitially
		binding.buttonAddNote.isVisible = !showNoteInitially
		binding.buttonAddNote.setOnClickListener {
			binding.buttonAddNote.isVisible = false
			binding.layoutNote.isVisible = true
			showKeyboard(binding.editNote)
		}

		binding.buttonDelete.isVisible = canDelete && onDelete != null
		binding.buttonDelete.setOnClickListener {
			dialog.dismiss()
			onDelete?.invoke()
		}
		binding.buttonSave.setOnClickListener {
			val noteText = binding.editNote.text?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
			dialog.dismiss()
			onSave(selectedColor, noteText)
		}

		dialog.window?.apply {
			setGravity(Gravity.CENTER)
			setSoftInputMode(
				WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
					if (startWithNote) WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE else WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN,
			)
		}
		dialog.show()
		if (startWithNote) {
			showKeyboard(binding.editNote)
		}
	}

	/** Focus alone does not bring the keyboard up in touch mode; asking for a note means typing one. */
	private fun showKeyboard(edit: View) {
		edit.requestFocus()
		edit.post {
			val imm = edit.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
			imm?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
		}
	}

	// ---- chapters / contents sheet ---------------------------------------------------------------------------------

	fun showContents(
		context: Context,
		chapters: List<MangaChapter>,
		currentIndex: Int,
		chapterTitle: (Int, MangaChapter) -> String,
		onPick: (Int) -> Unit,
	) {
		val binding = SheetTextListBinding.inflate(LayoutInflater.from(context))
		val dialog = BottomSheetDialog(context)
		dialog.setContentView(binding.root)

		binding.textTitle.setText(R.string.text_reader_contents)
		binding.textSubtitle.text = context.resources.getQuantityString(R.plurals.chapters, chapters.size, chapters.size)
		binding.textSubtitle.isVisible = true
		binding.layoutFilter.isVisible = chapters.size >= 8

		val allEntries = chapters.mapIndexed { idx, ch -> idx to chapterTitle(idx, ch) }
		val filtered = ArrayList(allEntries)
		val activeBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSecondaryContainer)
		val primaryColor = MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorPrimary)
		val mutedColor = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant)
		val normalColor = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)

		class ChapterVH(val item: ItemTextChapterBinding) : RecyclerView.ViewHolder(item.root)

		val adapter = object : RecyclerView.Adapter<ChapterVH>() {
			override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
				ChapterVH(ItemTextChapterBinding.inflate(LayoutInflater.from(parent.context), parent, false))

			override fun getItemCount() = filtered.size

			override fun onBindViewHolder(holder: ChapterVH, position: Int) {
				val (index, title) = filtered[position]
				val isCurrent = index == currentIndex
				holder.item.textNumber.text = "${index + 1}"
				holder.item.textNumber.setTextColor(if (isCurrent) primaryColor else mutedColor)
				holder.item.textTitle.text = title
				holder.item.textTitle.setTextColor(if (isCurrent) primaryColor else normalColor)
				holder.item.textTitle.setTypeface(null, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
				holder.item.badgeCurrent.isVisible = isCurrent
				holder.item.root.setCardBackgroundColor(if (isCurrent) activeBg else Color.TRANSPARENT)
				holder.item.root.setOnClickListener {
					dialog.dismiss()
					onPick(index)
				}
			}
		}

		val lm = LinearLayoutManager(context)
		binding.list.layoutManager = lm
		binding.list.adapter = adapter
		capListHeight(context, binding.list, 0.58f)

		binding.editFilter.doAfterTextChanged { q ->
			val needle = q?.toString()?.trim().orEmpty()
			filtered.clear()
			if (needle.isEmpty()) {
				filtered.addAll(allEntries)
			} else {
				filtered.addAll(
					allEntries.filter { (idx, title) ->
						title.contains(needle, ignoreCase = true) || "${idx + 1}" == needle
					},
				)
			}
			adapter.notifyDataSetChanged()
			binding.layoutEmpty.isVisible = filtered.isEmpty()
			binding.list.isVisible = filtered.isNotEmpty()
			if (filtered.isEmpty()) {
				binding.imageEmpty.setImageResource(R.drawable.ic_text_search)
				binding.textEmpty.setText(R.string.text_reader_search_none)
			}
		}

		dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
		dialog.show()
		if (currentIndex in allEntries.indices) {
			binding.list.post { lm.scrollToPositionWithOffset(currentIndex, (96 * context.resources.displayMetrics.density).roundToInt()) }
		}
	}

	// ---- bookmarks sheet -------------------------------------------------------------------------------------------

	fun showBookmarks(
		context: Context,
		bookmarks: List<Bookmark>,
		chapterTitle: (Bookmark) -> String,
		onPick: (Bookmark) -> Unit,
		onDelete: (Bookmark) -> Unit,
	) {
		val binding = SheetTextListBinding.inflate(LayoutInflater.from(context))
		val dialog = BottomSheetDialog(context)
		dialog.setContentView(binding.root)

		binding.textTitle.setText(R.string.bookmarks)
		val items = ArrayList(bookmarks)
		val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)

		fun syncEmpty() {
			binding.layoutEmpty.isVisible = items.isEmpty()
			binding.list.isVisible = items.isNotEmpty()
			binding.textSubtitle.isVisible = items.isNotEmpty()
			if (items.isEmpty()) {
				binding.imageEmpty.setImageResource(R.drawable.ic_bookmark)
				binding.textEmpty.setText(R.string.text_reader_no_bookmarks)
			} else {
				binding.textSubtitle.text = "${items.size}"
			}
		}

		class BookmarkVH(val item: ItemTextBookmarkBinding) : RecyclerView.ViewHolder(item.root)

		val adapter = object : RecyclerView.Adapter<BookmarkVH>() {
			override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
				BookmarkVH(ItemTextBookmarkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

			override fun getItemCount() = items.size

			override fun onBindViewHolder(holder: BookmarkVH, position: Int) {
				val bm = items[position]
				holder.item.textTitle.text = chapterTitle(bm)
				val pct = (bm.percent * 100f).roundToInt().coerceIn(0, 100)
				holder.item.textDetail.text = "$pct% · ${fmt.format(Date.from(bm.createdAt))}"
				holder.item.root.setOnClickListener {
					dialog.dismiss()
					onPick(bm)
				}
				holder.item.buttonDelete.setOnClickListener {
					val idx = holder.bindingAdapterPosition
					if (idx in items.indices) {
						val removed = items.removeAt(idx)
						notifyItemRemoved(idx)
						syncEmpty()
						onDelete(removed)
					}
				}
			}
		}

		binding.list.layoutManager = LinearLayoutManager(context)
		binding.list.adapter = adapter
		capListHeight(context, binding.list, 0.56f)
		syncEmpty()
		dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
		dialog.show()
	}

	// ---- highlights list sheet -------------------------------------------------------------------------------------

	fun showHighlights(
		context: Context,
		highlights: List<TextHighlight>,
		chapterTitle: (TextHighlight) -> String,
		onPick: (TextHighlight) -> Unit,
		onDelete: ((TextHighlight) -> Unit)? = null,
	) {
		val binding = SheetTextListBinding.inflate(LayoutInflater.from(context))
		val dialog = BottomSheetDialog(context)
		dialog.setContentView(binding.root)

		binding.textTitle.setText(R.string.text_reader_highlights)
		val items = ArrayList(highlights)

		fun syncEmpty() {
			binding.layoutEmpty.isVisible = items.isEmpty()
			binding.list.isVisible = items.isNotEmpty()
			binding.textSubtitle.isVisible = items.isNotEmpty()
			if (items.isEmpty()) {
				binding.imageEmpty.setImageResource(R.drawable.ic_text_highlight)
				binding.textEmpty.setText(R.string.text_reader_no_highlights)
			} else {
				binding.textSubtitle.text = "${items.size}"
			}
		}

		class HighlightVH(val item: ItemTextHighlightBinding) : RecyclerView.ViewHolder(item.root)

		val adapter = object : RecyclerView.Adapter<HighlightVH>() {
			override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
				HighlightVH(ItemTextHighlightBinding.inflate(LayoutInflater.from(parent.context), parent, false))

			override fun getItemCount() = items.size

			override fun onBindViewHolder(holder: HighlightVH, position: Int) {
				val hl = items[position]
				val swatch = HighlightPalette.SWATCHES[HighlightPalette.normalize(hl.color)]
				holder.item.stripe.setBackgroundColor(swatch)
				holder.item.textChapter.text = chapterTitle(hl)
				holder.item.textQuote.text = "“${hl.quote.trim().take(200)}”"
				val note = hl.note?.trim().orEmpty()
				holder.item.layoutNote.isVisible = note.isNotEmpty()
				holder.item.textNote.text = note
				holder.item.buttonDelete.isVisible = onDelete != null
				holder.item.buttonDelete.setOnClickListener {
					val idx = holder.bindingAdapterPosition
					if (idx in items.indices) {
						val removed = items.removeAt(idx)
						notifyItemRemoved(idx)
						syncEmpty()
						onDelete?.invoke(removed)
					}
				}
				holder.item.root.setOnClickListener {
					dialog.dismiss()
					onPick(hl)
				}
			}
		}

		binding.list.layoutManager = LinearLayoutManager(context)
		binding.list.adapter = adapter
		capListHeight(context, binding.list, 0.58f)
		syncEmpty()
		dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
		dialog.show()
	}

	// ---- sleep timer & footnote sheets -----------------------------------------------------------------------------

	fun showSleepTimer(
		context: Context,
		current: SleepOption,
		subtitle: String?,
		onPick: (SleepOption) -> Unit,
	) {
		val binding = SheetTextMessageBinding.inflate(LayoutInflater.from(context))
		val dialog = BottomSheetDialog(context)
		dialog.setContentView(binding.root)

		binding.textTitle.setText(R.string.text_reader_sleep_timer)
		binding.textSubtitle.text = subtitle
		binding.textSubtitle.isVisible = !subtitle.isNullOrBlank()
		binding.chips.isVisible = true

		val inflater = LayoutInflater.from(context)
		for (option in SleepOption.entries) {
			val chip = inflater.inflate(R.layout.item_text_chip, binding.chips, false) as Chip
			chip.id = View.generateViewId()
			chip.text = when (option) {
				SleepOption.OFF -> context.getString(R.string.text_reader_sleep_off)
				SleepOption.END_OF_CHAPTER -> context.getString(R.string.text_reader_sleep_chapter)
				else -> context.getString(R.string.text_reader_sleep_minutes, option.minutes)
			}
			chip.isChecked = option == current
			chip.setOnClickListener {
				dialog.dismiss()
				onPick(option)
			}
			binding.chips.addView(chip)
		}
		dialog.show()
	}

	fun showFootnote(context: Context, text: String, onGoTo: (() -> Unit)?) {
		val binding = SheetTextMessageBinding.inflate(LayoutInflater.from(context))
		val dialog = BottomSheetDialog(context)
		dialog.setContentView(binding.root)

		binding.textTitle.setText(R.string.text_reader_footnote)
		binding.scroll.isVisible = true
		binding.textBody.text = text
		binding.layoutButtons.isVisible = true
		binding.buttonSecondary.setText(R.string.close)
		binding.buttonSecondary.isVisible = true
		binding.buttonSecondary.setOnClickListener { dialog.dismiss() }
		if (onGoTo != null) {
			binding.buttonPrimary.setText(R.string.text_reader_go_to_note)
			binding.buttonPrimary.isVisible = true
			binding.buttonPrimary.setOnClickListener {
				dialog.dismiss()
				onGoTo()
			}
		}
		dialog.show()
	}

	private fun capListHeight(context: Context, rv: RecyclerView, screenFraction: Float) {
		val maxH = (context.resources.displayMetrics.heightPixels * screenFraction).roundToInt()
		rv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
			if (v.height > maxH) {
				v.layoutParams = v.layoutParams.apply { height = maxH }
			}
		}
	}
}
