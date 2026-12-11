package org.koitharu.kotatsu.reader.text

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.reader.text.highlight.TextHighlight
import kotlin.math.roundToInt

/**
 * Scroll-mode RecyclerView adapter rendering native book blocks lazily (only ~10 visible blocks
 * are laid out at any time, making resume into a 10,000-paragraph book instantaneous).
 */
class NativeScrollAdapter(
	private val scope: CoroutineScope,
	private val imageLoader: NativeImageLoader,
	private val textCallbacks: NativeTextView.Callbacks,
	private val onLinkClick: (href: String, linkType: String?, linkRole: String?) -> Unit,
	private val onHighlightClick: (Long) -> Unit,
	private val onPrevChapter: () -> Unit,
	private val onNextChapter: () -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

	private var blocks: List<NativeBlock> = emptyList()
	private var hasPrev: Boolean = false
	private var hasNext: Boolean = false
	private var prevLabel: String = ""
	private var nextLabel: String = ""
	private var style: NativeRenderStyle? = null
	private var location: ChapterLocation? = null
	private var source: MangaSource? = null
	private var highlightsByBlock: Map<Int, List<TextHighlight>> = emptyMap()
	private var activeMark: TextMark? = null
	private var speakingBlock: Int = -1
	private var speakingRange: IntRange? = null

	fun submitChapter(
		blocks: List<NativeBlock>,
		hasPrev: Boolean,
		hasNext: Boolean,
		prevLabel: String,
		nextLabel: String,
		style: NativeRenderStyle,
		location: ChapterLocation?,
		source: MangaSource?,
		highlights: List<TextHighlight>,
		activeMark: TextMark?,
		speakingBlock: Int,
		speakingRange: IntRange? = null,
	) {
		this.blocks = blocks
		this.hasPrev = hasPrev
		this.hasNext = hasNext
		this.prevLabel = prevLabel
		this.nextLabel = nextLabel
		this.style = style
		this.location = location
		this.source = source
		this.highlightsByBlock = indexHighlights(highlights)
		this.activeMark = activeMark
		this.speakingBlock = speakingBlock
		this.speakingRange = speakingRange
		notifyDataSetChanged()
	}

	fun updateStyle(newStyle: NativeRenderStyle) {
		if (style == newStyle) return
		style = newStyle
		notifyDataSetChanged()
	}

	fun updateHighlights(highlights: List<TextHighlight>) {
		val oldKeys = highlightsByBlock.keys
		val updated = indexHighlights(highlights)
		highlightsByBlock = updated
		val affected = HashSet<Int>(oldKeys.size + updated.size)
		affected.addAll(oldKeys)
		affected.addAll(updated.keys)
		for (blockIdx in affected) {
			val pos = blockIndexToAdapterPosition(blockIdx)
			if (pos in 0 until itemCount) {
				notifyItemChanged(pos)
			}
		}
	}

	fun updateActiveMark(mark: TextMark?) {
		val prev = activeMark
		activeMark = mark
		if (prev != null) {
			for (b in prev.startBlock..prev.endBlock) {
				val pos = blockIndexToAdapterPosition(b)
				if (pos in 0 until itemCount) notifyItemChanged(pos)
			}
		}
		if (mark != null) {
			for (b in mark.startBlock..mark.endBlock) {
				val pos = blockIndexToAdapterPosition(b)
				if (pos in 0 until itemCount) notifyItemChanged(pos)
			}
		}
	}

	fun updateSpeakingBlock(blockIndex: Int, range: IntRange? = null) {
		val prev = speakingBlock
		if (prev == blockIndex && speakingRange == range) return
		speakingBlock = blockIndex
		speakingRange = range
		if (prev >= 0 && prev != blockIndex) {
			val pos = blockIndexToAdapterPosition(prev)
			if (pos in 0 until itemCount) notifyItemChanged(pos)
		}
		if (blockIndex >= 0) {
			val pos = blockIndexToAdapterPosition(blockIndex)
			if (pos in 0 until itemCount) notifyItemChanged(pos)
		}
	}

	fun blockIndexToAdapterPosition(blockIndex: Int): Int {
		val clamped = blockIndex.coerceIn(0, (blocks.size - 1).coerceAtLeast(0))
		return clamped + if (hasPrev) 1 else 0
	}

	fun adapterPositionToBlockIndex(position: Int): Int {
		if (blocks.isEmpty()) return 0
		val raw = position - if (hasPrev) 1 else 0
		return raw.coerceIn(0, blocks.lastIndex)
	}

	override fun getItemCount(): Int {
		if (blocks.isEmpty()) return 0
		return blocks.size + (if (hasPrev) 1 else 0) + (if (hasNext) 1 else 0)
	}

	override fun getItemViewType(position: Int): Int = when {
		hasPrev && position == 0 -> TYPE_NAV_PREV
		hasNext && position == itemCount - 1 -> TYPE_NAV_NEXT
		else -> TYPE_BLOCK
	}

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
		val context = parent.context
		if (viewType == TYPE_NAV_PREV || viewType == TYPE_NAV_NEXT) {
			val container = FrameLayout(context).apply {
				layoutParams = RecyclerView.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT,
					ViewGroup.LayoutParams.WRAP_CONTENT,
				)
			}
			val density = context.resources.displayMetrics.density
			val padV = (18 * density).roundToInt()
			container.setPadding(0, padV, 0, padV)
			val button = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
				layoutParams = FrameLayout.LayoutParams(
					ViewGroup.LayoutParams.WRAP_CONTENT,
					ViewGroup.LayoutParams.WRAP_CONTENT,
					Gravity.CENTER,
				)
				cornerRadius = (24 * density).roundToInt()
			}
			container.addView(button)
			return NavViewHolder(container, button)
		}

		val density = context.resources.displayMetrics.density
		val root = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			layoutParams = RecyclerView.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			)
		}
		val textRow = LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			)
		}
		val quoteBar = View(context).apply {
			layoutParams = LinearLayout.LayoutParams((3 * density).roundToInt(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
				marginEnd = (12 * density).roundToInt()
			}
			isVisible = false
		}
		val textView = NativeTextView(context).apply {
			layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
			callbacks = textCallbacks
		}
		textRow.addView(quoteBar)
		textRow.addView(textView)

		val hrView = View(context).apply {
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				(1 * density).roundToInt().coerceAtLeast(1),
			).apply {
				topMargin = (14 * density).roundToInt()
				bottomMargin = (14 * density).roundToInt()
			}
			isVisible = false
		}

		val imageContainer = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.CENTER_HORIZONTAL
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			)
			isVisible = false
		}

		root.addView(textRow)
		root.addView(hrView)
		root.addView(imageContainer)
		return BlockViewHolder(root, textRow, quoteBar, textView, hrView, imageContainer)
	}

	override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
		val currentStyle = style ?: return
		when (holder) {
			is NavViewHolder -> {
				val isPrev = getItemViewType(position) == TYPE_NAV_PREV
				holder.button.text = if (isPrev) prevLabel else nextLabel
				holder.button.setTextColor(currentStyle.linkColor)
				holder.button.strokeColor = ColorStateList.valueOf(currentStyle.linkColor)
				holder.button.setOnClickListener { if (isPrev) onPrevChapter() else onNextChapter() }
			}

			is BlockViewHolder -> {
				val blockIndex = adapterPositionToBlockIndex(position)
				val block = blocks[blockIndex]
				bindBlock(holder, block, currentStyle)
			}
		}
	}

	override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
		if (holder is BlockViewHolder) {
			holder.cancelImageJobs()
		}
		super.onViewRecycled(holder)
	}

	private fun bindBlock(holder: BlockViewHolder, block: NativeBlock, currentStyle: NativeRenderStyle) {
		val density = holder.root.resources.displayMetrics.density
		val topPad: Int
		val bottomPad: Int
		when (block.kind) {
			BlockKind.HEADING_1 -> {
				topPad = (20 * density).roundToInt()
				bottomPad = (12 * density).roundToInt()
			}
			BlockKind.HEADING_2, BlockKind.HEADING_3 -> {
				topPad = (16 * density).roundToInt()
				bottomPad = (8 * density).roundToInt()
			}
			BlockKind.LIST_ITEM -> {
				topPad = (3 * density).roundToInt()
				bottomPad = (4 * density).roundToInt()
			}
			BlockKind.BLOCKQUOTE -> {
				topPad = (8 * density).roundToInt()
				bottomPad = (10 * density).roundToInt()
			}
			BlockKind.PREFORMATTED -> {
				topPad = (8 * density).roundToInt()
				bottomPad = currentStyle.paragraphSpacingPx
			}
			else -> {
				topPad = (2 * density).roundToInt()
				bottomPad = currentStyle.paragraphSpacingPx
			}
		}
		val extraStart = when (block.kind) {
			BlockKind.LIST_ITEM -> (12 * density).roundToInt()
			BlockKind.BLOCKQUOTE -> (8 * density).roundToInt()
			else -> 0
		}
		holder.root.updatePadding(left = extraStart, top = topPad, right = 0, bottom = bottomPad)

		holder.hrView.isVisible = block.kind == BlockKind.HR
		if (block.kind == BlockKind.HR) {
			holder.hrView.setBackgroundColor((0x33 shl 24) or (currentStyle.palette.text and 0xFFFFFF))
		}

		val hasText = block.text.isNotEmpty()
		holder.textRow.isVisible = hasText
		if (hasText) {
			holder.quoteBar.isVisible = block.kind == BlockKind.BLOCKQUOTE
			if (block.kind == BlockKind.BLOCKQUOTE) {
				holder.quoteBar.setBackgroundColor((0x66 shl 24) or (currentStyle.palette.link and 0xFFFFFF))
			}
			holder.textView.blockIndex = block.index
			holder.textView.sliceOffset = 0
			NativeBlockRenderer.applyStyle(holder.textView, block.kind, block.centered, currentStyle)
			val blockHighlights = highlightsByBlock[block.index].orEmpty()
			holder.textView.text = NativeBlockRenderer.buildSpannable(
				block = block,
				style = currentStyle,
				highlights = blockHighlights,
				activeMark = activeMark,
				isSpeaking = speakingBlock == block.index,
				speakingRange = if (speakingBlock == block.index) speakingRange else null,
				onLinkClick = onLinkClick,
				onHighlightClick = onHighlightClick,
			)
		}

		holder.cancelImageJobs()
		holder.imageContainer.removeAllViews()
		holder.imageContainer.isVisible = block.images.isNotEmpty()
		if (block.images.isNotEmpty()) {
			val maxWidth = (holder.root.resources.displayMetrics.widthPixels - currentStyle.marginPx * 2)
				.coerceAtLeast(320)
			val marginV = (8 * density).roundToInt()
			for (src in block.images) {
				val imageView = ImageView(holder.root.context).apply {
					layoutParams = LinearLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						ViewGroup.LayoutParams.WRAP_CONTENT,
					).apply {
						topMargin = marginV
						bottomMargin = marginV
					}
					adjustViewBounds = true
					scaleType = ImageView.ScaleType.FIT_CENTER
					setOnClickListener { textCallbacks.onTap(0.5f) }
				}
				holder.imageContainer.addView(imageView)
				val job = scope.launch {
					val bmp = imageLoader.load(src, location, source, maxWidth)
					if (bmp != null) {
						imageView.setImageBitmap(bmp)
					} else {
						imageView.isVisible = false
					}
				}
				holder.imageJobs.add(job)
			}
		}
	}

	private fun indexHighlights(highlights: List<TextHighlight>): Map<Int, List<TextHighlight>> {
		if (highlights.isEmpty()) return emptyMap()
		val map = HashMap<Int, MutableList<TextHighlight>>()
		for (hl in highlights) {
			val start = hl.startBlock.coerceAtLeast(0)
			val end = hl.endBlock.coerceAtLeast(start)
			for (b in start..end) {
				map.getOrPut(b) { ArrayList(2) }.add(hl)
			}
		}
		return map
	}

	private class NavViewHolder(
		val container: FrameLayout,
		val button: MaterialButton,
	) : RecyclerView.ViewHolder(container)

	private class BlockViewHolder(
		val root: LinearLayout,
		val textRow: LinearLayout,
		val quoteBar: View,
		val textView: NativeTextView,
		val hrView: View,
		val imageContainer: LinearLayout,
	) : RecyclerView.ViewHolder(root) {
		val imageJobs = ArrayList<Job>(2)
		fun cancelImageJobs() {
			for (job in imageJobs) job.cancel()
			imageJobs.clear()
		}
	}

	private companion object {
		const val TYPE_NAV_PREV = 0
		const val TYPE_BLOCK = 1
		const val TYPE_NAV_NEXT = 2
	}
}

/** A slice of one [NativeBlock] placed onto a single screen in Paged mode. */
data class NativePageSlice(
	val block: NativeBlock,
	val startOffset: Int,
	val endOffset: Int,
	val showImages: Boolean,
)

/** One screenful of content in Paged mode. */
data class NativePage(
	val slices: List<NativePageSlice>,
) {
	val firstBlockIndex: Int get() = slices.firstOrNull()?.block?.index ?: 0
	val firstCharOffset: Int get() = slices.firstOrNull()?.startOffset ?: 0
}

/**
 * Splits a [NativeChapter]'s blocks into exact screen-sized [NativePage]s using Android's
 * [StaticLayout], splitting tall paragraphs cleanly across pages at line boundaries.
 */
object NativeTextPaginator {

	fun paginate(
		blocks: List<NativeBlock>,
		contentWidthPx: Int,
		contentHeightPx: Int,
		style: NativeRenderStyle,
		density: Float,
		scaledDensity: Float,
	): List<NativePage> {
		if (blocks.isEmpty() || contentWidthPx <= 0 || contentHeightPx <= 0) {
			return listOf(NativePage(emptyList()))
		}
		val pages = ArrayList<NativePage>()
		var current = ArrayList<NativePageSlice>()
		var usedHeight = 0

		fun flushPage() {
			if (current.isNotEmpty()) {
				pages.add(NativePage(current))
				current = ArrayList()
				usedHeight = 0
			}
		}

		val paint = TextPaint().apply {
			isAntiAlias = true
		}

		for (block in blocks) {
			if (block.kind == BlockKind.HR) {
				val hrHeight = (28 * density).roundToInt()
				if (usedHeight + hrHeight > contentHeightPx && current.isNotEmpty()) {
					flushPage()
				}
				current.add(NativePageSlice(block, 0, 0, showImages = false))
				usedHeight += hrHeight
				continue
			}

			val blockSpacing = when (block.kind) {
				BlockKind.HEADING_1, BlockKind.HEADING_2 -> (22 * density).roundToInt()
				else -> style.paragraphSpacingPx
			}
			val text = block.text
			if (text.isNotEmpty()) {
				paint.textSize = style.textSizeSpFor(block.kind) * scaledDensity
				paint.typeface = when (block.kind) {
					BlockKind.HEADING_1, BlockKind.HEADING_2, BlockKind.HEADING_3 ->
						Typeface.create(style.typeface, Typeface.BOLD)
					BlockKind.PREFORMATTED -> Typeface.MONOSPACE
					else -> style.typeface
				}
				val extraIndent = when (block.kind) {
					BlockKind.LIST_ITEM, BlockKind.BLOCKQUOTE -> (16 * density).roundToInt()
					else -> 0
				}
				val availWidth = (contentWidthPx - extraIndent).coerceAtLeast(64)
				val displayText = if (block.kind == BlockKind.LIST_ITEM) "• $text" else text
				val prefixLen = if (block.kind == BlockKind.LIST_ITEM) 2 else 0
				val layout = StaticLayout.Builder.obtain(displayText, 0, displayText.length, paint, availWidth)
					.setAlignment(Layout.Alignment.ALIGN_NORMAL)
					.setLineSpacing(0f, style.settings.lineHeight)
					.setIncludePad(false)
					.build()

				var lineStart = 0
				val lineCount = layout.lineCount
				while (lineStart < lineCount) {
					val remainingHeight = contentHeightPx - usedHeight
					val firstLineTop = layout.getLineTop(lineStart)
					val firstLineHeight = layout.getLineBottom(lineStart) - firstLineTop
					if (firstLineHeight > remainingHeight && current.isNotEmpty()) {
						flushPage()
						continue
					}
					var lineEnd = lineStart
					while (lineEnd + 1 < lineCount) {
						val nextBottom = layout.getLineBottom(lineEnd + 1) - firstLineTop
						if (nextBottom > (contentHeightPx - usedHeight)) break
						lineEnd++
					}
					val sliceHeight = layout.getLineBottom(lineEnd) - firstLineTop
					val rawStart = (layout.getLineStart(lineStart) - prefixLen).coerceIn(0, text.length)
					val rawEnd = (layout.getLineEnd(lineEnd) - prefixLen).coerceIn(rawStart, text.length)
					val isLastSlice = lineEnd == lineCount - 1
					val attachImages = isLastSlice && block.images.isNotEmpty()
					if (rawEnd > rawStart || attachImages) {
						current.add(NativePageSlice(block, rawStart, rawEnd, showImages = attachImages))
						usedHeight += sliceHeight + if (isLastSlice) blockSpacing else 0
					}
					lineStart = lineEnd + 1
					if (lineStart < lineCount) {
						flushPage()
					}
				}
			} else if (block.images.isNotEmpty()) {
				val imgEstimate = (contentHeightPx * 0.55f).roundToInt()
				if (usedHeight + imgEstimate > contentHeightPx && current.isNotEmpty()) {
					flushPage()
				}
				current.add(NativePageSlice(block, 0, 0, showImages = true))
				usedHeight += imgEstimate
			}
		}

		flushPage()
		if (pages.isEmpty()) {
			pages.add(NativePage(emptyList()))
		}
		return pages
	}

	fun findPageIndex(pages: List<NativePage>, blockIndex: Int, charOffset: Int): Int {
		if (pages.isEmpty()) return 0
		for (i in pages.indices) {
			for (slice in pages[i].slices) {
				if (slice.block.index == blockIndex) {
					if (charOffset <= slice.endOffset || slice.endOffset == slice.block.text.length) {
						return i
					}
				} else if (slice.block.index > blockIndex) {
					return (i - 1).coerceAtLeast(0)
				}
			}
		}
		return pages.lastIndex
	}
}

/**
 * ViewPager2 adapter for Paged mode (`TextFlow.PAGES`).
 */
class NativePageAdapter(
	private val scope: CoroutineScope,
	private val imageLoader: NativeImageLoader,
	private val textCallbacks: NativeTextView.Callbacks,
	private val onLinkClick: (href: String, linkType: String?, linkRole: String?) -> Unit,
	private val onHighlightClick: (Long) -> Unit,
) : RecyclerView.Adapter<NativePageAdapter.PageViewHolder>() {

	private var pages: List<NativePage> = emptyList()
	private var style: NativeRenderStyle? = null
	private var location: ChapterLocation? = null
	private var source: MangaSource? = null
	private var highlights: List<TextHighlight> = emptyList()
	private var activeMark: TextMark? = null
	private var speakingBlock: Int = -1
	private var speakingRange: IntRange? = null

	fun submitPages(
		pages: List<NativePage>,
		style: NativeRenderStyle,
		location: ChapterLocation?,
		source: MangaSource?,
		highlights: List<TextHighlight>,
		activeMark: TextMark?,
		speakingBlock: Int,
		speakingRange: IntRange? = null,
	) {
		this.pages = pages
		this.style = style
		this.location = location
		this.source = source
		this.highlights = highlights
		this.activeMark = activeMark
		this.speakingBlock = speakingBlock
		this.speakingRange = speakingRange
		notifyDataSetChanged()
	}

	fun updateHighlights(newHighlights: List<TextHighlight>) {
		highlights = newHighlights
		notifyDataSetChanged()
	}

	fun updateActiveMark(mark: TextMark?) {
		activeMark = mark
		notifyDataSetChanged()
	}

	fun updateSpeakingBlock(blockIndex: Int, range: IntRange? = null) {
		if (speakingBlock == blockIndex && speakingRange == range) return
		speakingBlock = blockIndex
		speakingRange = range
		notifyDataSetChanged()
	}

	fun getPage(position: Int): NativePage? = pages.getOrNull(position)

	override fun getItemCount(): Int = pages.size

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
		val context = parent.context
		val root = FrameLayout(context).apply {
			layoutParams = ViewGroup.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT,
			)
		}
		val column = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			layoutParams = FrameLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT,
			)
		}
		root.addView(column)
		return PageViewHolder(root, column)
	}

	override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
		val page = pages.getOrNull(position) ?: return
		val currentStyle = style ?: return
		val context = holder.root.context
		val density = context.resources.displayMetrics.density
		holder.cancelImageJobs()
		holder.column.removeAllViews()
		holder.root.setBackgroundColor(currentStyle.backgroundColor)
		holder.column.setPadding(
			currentStyle.marginPx,
			currentStyle.insetTopPx + (8 * density).roundToInt(),
			currentStyle.marginPx,
			currentStyle.insetBottomPx + (8 * density).roundToInt(),
		)
		holder.root.setOnClickListener {
			// Taps on empty page area toggle toolbar (center)
			textCallbacks.onTap(0.5f)
		}

		val maxImgWidth = (context.resources.displayMetrics.widthPixels - currentStyle.marginPx * 2).coerceAtLeast(320)
		val maxImgHeight = ((context.resources.displayMetrics.heightPixels - currentStyle.insetTopPx - currentStyle.insetBottomPx) * 0.65f).roundToInt()

		for (slice in page.slices) {
			val block = slice.block
			if (block.kind == BlockKind.HR) {
				val hr = View(context).apply {
					layoutParams = LinearLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						(1 * density).roundToInt().coerceAtLeast(1),
					).apply {
						topMargin = (12 * density).roundToInt()
						bottomMargin = (12 * density).roundToInt()
					}
					setBackgroundColor((0x33 shl 24) or (currentStyle.palette.text and 0xFFFFFF))
				}
				holder.column.addView(hr)
				continue
			}

			if (slice.endOffset > slice.startOffset) {
				val tv = NativeTextView(context).apply {
					layoutParams = LinearLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						ViewGroup.LayoutParams.WRAP_CONTENT,
					).apply {
						bottomMargin = when (block.kind) {
							BlockKind.HEADING_1, BlockKind.HEADING_2 -> (12 * density).roundToInt()
							else -> currentStyle.paragraphSpacingPx
						}
					}
					blockIndex = block.index
					sliceOffset = slice.startOffset
					callbacks = textCallbacks
				}
				NativeBlockRenderer.applyStyle(tv, block.kind, block.centered, currentStyle)
				tv.text = NativeBlockRenderer.buildSpannable(
					block = block,
					sliceStart = slice.startOffset,
					sliceEnd = slice.endOffset,
					style = currentStyle,
					highlights = highlights,
					activeMark = activeMark,
					isSpeaking = speakingBlock == block.index,
					speakingRange = if (speakingBlock == block.index) speakingRange else null,
					onLinkClick = onLinkClick,
					onHighlightClick = onHighlightClick,
				)
				holder.column.addView(tv)
			}

			if (slice.showImages && block.images.isNotEmpty()) {
				for (src in block.images) {
					val iv = ImageView(context).apply {
						layoutParams = LinearLayout.LayoutParams(
							ViewGroup.LayoutParams.MATCH_PARENT,
							ViewGroup.LayoutParams.WRAP_CONTENT,
						).apply {
							topMargin = (6 * density).roundToInt()
							bottomMargin = (6 * density).roundToInt()
						}
						adjustViewBounds = true
						maxHeight = maxImgHeight
						scaleType = ImageView.ScaleType.FIT_CENTER
					}
					holder.column.addView(iv)
					val job = scope.launch {
						val bmp = imageLoader.load(src, location, source, maxImgWidth)
						if (bmp != null) {
							iv.setImageBitmap(bmp)
						} else {
							iv.isVisible = false
						}
					}
					holder.imageJobs.add(job)
				}
			}
		}
	}

	override fun onViewRecycled(holder: PageViewHolder) {
		holder.cancelImageJobs()
		super.onViewRecycled(holder)
	}

	class PageViewHolder(
		val root: FrameLayout,
		val column: LinearLayout,
	) : RecyclerView.ViewHolder(root) {
		val imageJobs = ArrayList<Job>(2)
		fun cancelImageJobs() {
			for (job in imageJobs) job.cancel()
			imageJobs.clear()
		}
	}
}
