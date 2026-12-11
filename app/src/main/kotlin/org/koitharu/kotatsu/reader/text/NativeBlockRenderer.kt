package org.koitharu.kotatsu.reader.text

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.Base64
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.reader.text.highlight.HighlightPalette
import org.koitharu.kotatsu.reader.text.highlight.TextHighlight
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Resolved visual style passed to native TextViews and paginator. */
data class NativeRenderStyle(
	val settings: TextReaderSettings,
	val palette: TextPalette,
	val typeface: Typeface,
	val marginPx: Int,
	val paragraphSpacingPx: Int,
	val firstLineIndentPx: Int,
	val insetTopPx: Int,
	val insetBottomPx: Int,
) {
	val textColor: Int get() = 0xFF000000.toInt() or palette.text
	val backgroundColor: Int get() = 0xFF000000.toInt() or palette.background
	val linkColor: Int get() = 0xFF000000.toInt() or palette.link
	val baseTextSizeSp: Float get() = 17f * settings.fontSizePercent / 100f

	fun textSizeSpFor(kind: BlockKind): Float = when (kind) {
		BlockKind.HEADING_1 -> baseTextSizeSp * 1.45f
		BlockKind.HEADING_2 -> baseTextSizeSp * 1.25f
		BlockKind.HEADING_3 -> baseTextSizeSp * 1.12f
		BlockKind.PREFORMATTED -> baseTextSizeSp * 0.88f
		else -> baseTextSizeSp
	}

	companion object {
		fun resolveTypeface(settings: TextReaderSettings, customFontFile: File?, hasCustomFont: Boolean): Typeface =
			when (settings.font) {
				TextFont.BOOK, TextFont.SERIF -> Typeface.SERIF
				TextFont.SANS -> Typeface.SANS_SERIF
				TextFont.CUSTOM -> if (hasCustomFont && customFontFile?.isFile == true) {
					runCatching { Typeface.createFromFile(customFontFile) }.getOrDefault(Typeface.SERIF)
				} else {
					Typeface.SERIF
				}
			}
	}
}

/**
 * Pure Spannable builder and styling helpers shared by Scroll (RecyclerView) and Paged (ViewPager2).
 */
object NativeBlockRenderer {

	private const val HIGHLIGHT_ALPHA = 0x55
	private const val SEARCH_MARK_COLOR = 0x66FFC107
	private const val SPEAKING_ALPHA = 0x33

	fun buildSpannable(
		block: NativeBlock,
		sliceStart: Int = 0,
		sliceEnd: Int = block.text.length,
		style: NativeRenderStyle,
		highlights: List<TextHighlight>,
		activeMark: TextMark?,
		isSpeaking: Boolean,
		speakingRange: IntRange? = null,
		onLinkClick: (href: String, linkType: String?, linkRole: String?) -> Unit,
		onHighlightClick: (highlightId: Long) -> Unit,
	): CharSequence {
		val safeStart = sliceStart.coerceIn(0, block.text.length)
		val safeEnd = sliceEnd.coerceIn(safeStart, block.text.length)
		val prefix = if (block.kind == BlockKind.LIST_ITEM && safeStart == 0) "• " else ""
		val prefixLen = prefix.length
		val bodyText = block.text.substring(safeStart, safeEnd)
		val ssb = SpannableStringBuilder(prefix).append(bodyText)
		val totalLen = ssb.length

		if (style.firstLineIndentPx > 0 &&
			safeStart == 0 &&
			block.kind == BlockKind.PARAGRAPH &&
			!block.centered &&
			totalLen > 0
		) {
			ssb.setSpan(LeadingMarginSpan.Standard(style.firstLineIndentPx, 0), 0, totalLen, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}

		if (isSpeaking && totalLen > 0) {
			val speakColor = (SPEAKING_ALPHA shl 24) or (style.palette.link and 0xFFFFFF)
			if (speakingRange != null) {
				val s = (speakingRange.first - safeStart).coerceIn(0, bodyText.length) + prefixLen
				val e = (speakingRange.last + 1 - safeStart).coerceIn(s, bodyText.length + prefixLen)
				if (e > s) {
					ssb.setSpan(BackgroundColorSpan(speakColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				} else {
					ssb.setSpan(BackgroundColorSpan(speakColor), 0, totalLen, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				}
			} else {
				ssb.setSpan(BackgroundColorSpan(speakColor), 0, totalLen, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			}
		}

		// Inline HTML formatting spans
		for (span in block.spans) {
			val s = (span.start - safeStart).coerceIn(0, bodyText.length) + prefixLen
			val e = (span.end - safeStart).coerceIn(0, bodyText.length) + prefixLen
			if (e <= s) continue
			when (span.kind) {
				InlineStyleSpan.Kind.BOLD ->
					ssb.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				InlineStyleSpan.Kind.ITALIC ->
					ssb.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				InlineStyleSpan.Kind.UNDERLINE ->
					ssb.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				InlineStyleSpan.Kind.STRIKE ->
					ssb.setSpan(StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				InlineStyleSpan.Kind.CODE -> {
					ssb.setSpan(TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					ssb.setSpan(RelativeSizeSpan(0.9f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				}
				InlineStyleSpan.Kind.SUPERSCRIPT -> {
					ssb.setSpan(SuperscriptSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					ssb.setSpan(RelativeSizeSpan(0.75f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				}
				InlineStyleSpan.Kind.SUBSCRIPT -> {
					ssb.setSpan(SubscriptSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					ssb.setSpan(RelativeSizeSpan(0.75f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				}
				InlineStyleSpan.Kind.RUBY -> {
					val ruby = span.rubyText?.takeIf { it.isNotEmpty() } ?: continue
					ssb.setSpan(RubyReplacementSpan(ruby, style.textColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				}
				InlineStyleSpan.Kind.LINK -> {
					val href = span.href ?: continue
					val linkColor = style.linkColor
					ssb.setSpan(
						object : ClickableSpan() {
							override fun onClick(widget: View) {
								onLinkClick(href, span.linkType, span.linkRole)
							}

							override fun updateDrawState(ds: TextPaint) {
								ds.color = linkColor
								ds.isUnderlineText = true
							}
						},
						s,
						e,
						Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
					)
				}
			}
		}

		// User highlights overlapping this block
		for (hl in highlights) {
			if (block.index < hl.startBlock || block.index > hl.endBlock) continue
			val hlStart = if (block.index == hl.startBlock) hl.startOffset else 0
			val hlEnd = if (block.index == hl.endBlock) hl.endOffset else block.text.length
			val s = (hlStart - safeStart).coerceIn(0, bodyText.length) + prefixLen
			val e = (hlEnd - safeStart).coerceIn(0, bodyText.length) + prefixLen
			if (e <= s) continue
			val swatch = HighlightPalette.SWATCHES[HighlightPalette.normalize(hl.color)]
			val tint = (HIGHLIGHT_ALPHA shl 24) or (swatch and 0xFFFFFF)
			ssb.setSpan(BackgroundColorSpan(tint), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			if (hl.hasNote) {
				ssb.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			}
			val hlId = hl.id
			ssb.setSpan(
				object : ClickableSpan() {
					override fun onClick(widget: View) = onHighlightClick(hlId)
					override fun updateDrawState(ds: TextPaint) {
						// Keep existing text color; highlight is shown by BackgroundColorSpan
						ds.isUnderlineText = hl.hasNote
					}
				},
				s,
				e,
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
			)
		}

		// Temporary search / highlight jump marker
		if (activeMark != null && block.index in activeMark.startBlock..activeMark.endBlock) {
			val mStart = if (block.index == activeMark.startBlock) activeMark.startOffset else 0
			val mEnd = if (block.index == activeMark.endBlock) activeMark.endOffset else block.text.length
			val s = (mStart - safeStart).coerceIn(0, bodyText.length) + prefixLen
			val e = (mEnd - safeStart).coerceIn(0, bodyText.length) + prefixLen
			if (e > s) {
				ssb.setSpan(BackgroundColorSpan(SEARCH_MARK_COLOR), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			}
		}

		return ssb
	}

	fun applyStyle(view: NativeTextView, kind: BlockKind, centered: Boolean, style: NativeRenderStyle) {
		view.setTextColor(style.textColor)
		view.setLinkTextColor(style.linkColor)
		view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.textSizeSpFor(kind))
		view.setLineSpacing(0f, style.settings.lineHeight)
		view.typeface = when (kind) {
			BlockKind.HEADING_1, BlockKind.HEADING_2, BlockKind.HEADING_3 ->
				Typeface.create(style.typeface, Typeface.BOLD)
			BlockKind.PREFORMATTED -> Typeface.MONOSPACE
			else -> style.typeface
		}
		view.gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			val allowJustify = style.settings.justify && !centered &&
				(kind == BlockKind.PARAGRAPH || kind == BlockKind.BLOCKQUOTE || kind == BlockKind.LIST_ITEM)
			view.justificationMode = if (allowJustify) {
				LineBreaker.JUSTIFICATION_MODE_INTER_WORD
			} else {
				LineBreaker.JUSTIFICATION_MODE_NONE
			}
		}
	}
}

/**
 * Draws a `<ruby><rt>` furigana annotation centered directly above its base text without
 * injecting the reading into the underlying character sequence (preserving TTS, search, and selection).
 */
class RubyReplacementSpan(
	private val rubyText: String,
	private val color: Int,
) : ReplacementSpan() {

	private val rubyPaint = Paint(Paint.ANTI_ALIAS_FLAG)

	override fun getSize(
		paint: Paint,
		text: CharSequence,
		start: Int,
		end: Int,
		fm: Paint.FontMetricsInt?,
	): Int {
		val baseWidth = paint.measureText(text, start, end)
		rubyPaint.set(paint)
		rubyPaint.textSize = paint.textSize * RUBY_SCALE
		val rubyWidth = rubyPaint.measureText(rubyText)
		if (fm != null) {
			val baseFm = paint.fontMetricsInt
			val rubyHeight = ceil(rubyPaint.textSize * 1.15f).toInt()
			fm.ascent = minOf(baseFm.ascent - rubyHeight, fm.ascent)
			fm.top = minOf(baseFm.top - rubyHeight, fm.top)
			fm.descent = maxOf(baseFm.descent, fm.descent)
			fm.bottom = maxOf(baseFm.bottom, fm.bottom)
		}
		return ceil(maxOf(baseWidth, rubyWidth)).toInt()
	}

	override fun draw(
		canvas: Canvas,
		text: CharSequence,
		start: Int,
		end: Int,
		x: Float,
		top: Int,
		y: Int,
		bottom: Int,
		paint: Paint,
	) {
		val baseWidth = paint.measureText(text, start, end)
		rubyPaint.set(paint)
		rubyPaint.textSize = paint.textSize * RUBY_SCALE
		rubyPaint.color = (0xCC shl 24) or (color and 0xFFFFFF)
		val rubyWidth = rubyPaint.measureText(rubyText)
		val slotWidth = maxOf(baseWidth, rubyWidth)

		val baseX = x + (slotWidth - baseWidth) * 0.5f
		val rubyX = x + (slotWidth - rubyWidth) * 0.5f
		val rubyY = y + paint.ascent() - (rubyPaint.descent() * 0.6f)

		canvas.drawText(text, start, end, baseX, y.toFloat(), paint)
		canvas.drawText(rubyText, rubyX, rubyY, rubyPaint)
	}

	private companion object {
		const val RUBY_SCALE = 0.5f
	}
}

/**
 * Decodes and caches inline chapter images (base64 data URIs, local EPUB zip entries, and remote
 * URLs backed by [RemoteImageFetcher] + [RemoteChapterCache]) on IO threads.
 */
class NativeImageLoader(
	private val remoteImageFetcher: RemoteImageFetcher,
	private val openArchive: (String) -> ZipFile,
) {
	private val memoryCache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
		override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
	}

	suspend fun load(
		src: String,
		location: ChapterLocation?,
		source: MangaSource?,
		maxWidthPx: Int,
	): Bitmap? {
		val cacheKey = "${location?.hashCode()}|$src|$maxWidthPx"
		memoryCache.get(cacheKey)?.let { return it }
		val bytes = withContext(Dispatchers.IO) {
			fetchBytes(src, location, source)
		} ?: return null
		val bitmap = withContext(Dispatchers.Default) {
			decodeSampled(bytes, maxWidthPx.coerceAtLeast(320))
		} ?: return null
		memoryCache.put(cacheKey, bitmap)
		return bitmap
	}

	fun clear() {
		memoryCache.evictAll()
	}

	private fun fetchBytes(src: String, location: ChapterLocation?, source: MangaSource?): ByteArray? {
		if (src.startsWith("data:", ignoreCase = true)) {
			val comma = src.indexOf(',')
			if (comma < 0) return null
			val meta = src.substring(5, comma).lowercase()
			if (!meta.contains("base64")) return null
			return runCatching { Base64.decode(src.substring(comma + 1), Base64.DEFAULT) }.getOrNull()
		}
		return when (location) {
			ChapterLocation.Remote -> {
				val mangaSource = source ?: return null
				if (!RemoteText.isRemoteFetchAllowed(src, "GET")) return null
				remoteImageFetcher.fetchImage(src, mangaSource)?.bytes
			}
			is ChapterLocation.Entry -> runCatching {
				val zip = openArchive(location.source.filePath)
				val entry = zip.getEntry(src) ?: return null
				zip.getInputStream(entry).use { it.readBytes() }
			}.getOrNull()
			null -> null
		}
	}

	private fun decodeSampled(bytes: ByteArray, maxWidth: Int): Bitmap? {
		return try {
			val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
			BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
			if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
			var sample = 1
			while (bounds.outWidth / (sample * 2) >= maxWidth) {
				sample *= 2
			}
			val opts = BitmapFactory.Options().apply { inSampleSize = sample }
			BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
		} catch (_: Throwable) {
			null
		}
	}

	private companion object {
		const val MAX_CACHE_BYTES = 16 * 1024 * 1024
	}
}
