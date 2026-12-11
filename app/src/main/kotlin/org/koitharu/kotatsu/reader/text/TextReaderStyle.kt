package org.koitharu.kotatsu.reader.text

import java.util.Locale

/** [CUSTOM] is a font file the reader picked; see [CustomFont]. Without that file it looks like [BOOK]. */
enum class TextFont { BOOK, SERIF, SANS, CUSTOM }

enum class TextTheme { APP, LIGHT, SEPIA, DARK, BLACK }

/** Whether the chapter is one long page to scroll, or is cut into screens that are turned like the pages of a book. */
enum class TextFlow {
	SCROLL, PAGES;

	companion object {
		/** A stored name, or the default for one that is missing or from a version that does not know it. */
		fun fromName(name: String?): TextFlow = entries.firstOrNull { it.name == name } ?: SCROLL
	}
}

/**
 * Which way the lines of the text run. [AUTO] follows the book: vertical when the book asks for it (see
 * [TextDirections]), horizontal otherwise.
 */
enum class TextDirection {
	AUTO, HORIZONTAL, VERTICAL;

	/** What the page script is told. */
	val scriptName: String get() = name.lowercase(Locale.ROOT)

	companion object {
		/** A stored name, or the default for one that is missing or from a version that does not know it. */
		fun fromName(name: String?): TextDirection = entries.firstOrNull { it.name == name } ?: AUTO
	}
}

/** Page transition style used in Paged mode (`TextFlow.PAGES`). */
enum class TextPageAnimation {
	SLIDE, FADE, INSTANT;

	companion object {
		fun fromName(name: String?): TextPageAnimation = entries.firstOrNull { it.name == name } ?: SLIDE
	}
}

/** What the reader of a book can change. The ranges are enforced by [coerced], so a bad stored value is harmless. */
data class TextReaderSettings(
	val fontSizePercent: Int = DEFAULT_FONT_SIZE,
	val lineHeight: Float = DEFAULT_LINE_HEIGHT,
	val marginDp: Int = DEFAULT_MARGIN,
	val paragraphSpacingDp: Int = DEFAULT_PARAGRAPH_SPACING,
	val firstLineIndent: Boolean = false,
	val justify: Boolean = false,
	val showFooter: Boolean = true,
	val showTtsButton: Boolean = true,
	val seamlessChapters: Boolean = true,
	val pageAnimation: TextPageAnimation = TextPageAnimation.SLIDE,
	val font: TextFont = TextFont.BOOK,
	val theme: TextTheme = TextTheme.APP,
	val flow: TextFlow = TextFlow.SCROLL,
	val direction: TextDirection = TextDirection.AUTO,
	/** Autoscroll speed from 0 to 1, see [TextAutoscroll]. */
	val autoscrollSpeed: Float = DEFAULT_AUTOSCROLL_SPEED,
	/** Speech rate as the speech engine takes it: 1 is normal. */
	val speechRate: Float = DEFAULT_SPEECH_RATE,
	/** The file name the custom font was picked under, for showing; the font itself is kept by [CustomFont]. */
	val customFontName: String? = null,
) {

	fun coerced() = copy(
		fontSizePercent = fontSizePercent.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE),
		lineHeight = lineHeight.coerceIn(MIN_LINE_HEIGHT, MAX_LINE_HEIGHT),
		marginDp = marginDp.coerceIn(MIN_MARGIN, MAX_MARGIN),
		paragraphSpacingDp = paragraphSpacingDp.coerceIn(MIN_PARAGRAPH_SPACING, MAX_PARAGRAPH_SPACING),
		autoscrollSpeed = autoscrollSpeed.coerceIn(0f, 1f),
		speechRate = speechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE),
	)

	/**
	 * These settings with everything that is about how the text looks and flows taken from [other]. The speeds are not
	 * part of that: they stay what they are, whichever book is open.
	 */
	fun withLookOf(other: TextReaderSettings) = copy(
		fontSizePercent = other.fontSizePercent,
		lineHeight = other.lineHeight,
		marginDp = other.marginDp,
		paragraphSpacingDp = other.paragraphSpacingDp,
		firstLineIndent = other.firstLineIndent,
		justify = other.justify,
		showFooter = other.showFooter,
		showTtsButton = other.showTtsButton,
		seamlessChapters = other.seamlessChapters,
		pageAnimation = other.pageAnimation,
		font = other.font,
		theme = other.theme,
		flow = other.flow,
		direction = other.direction,
		customFontName = other.customFontName,
	)

	companion object {
		const val MIN_FONT_SIZE = 70
		const val MAX_FONT_SIZE = 200
		const val DEFAULT_FONT_SIZE = 100
		const val MIN_LINE_HEIGHT = 1.2f
		const val MAX_LINE_HEIGHT = 2.0f
		const val DEFAULT_LINE_HEIGHT = 1.5f
		const val MIN_MARGIN = 0
		const val MAX_MARGIN = 48
		const val DEFAULT_MARGIN = 16
		const val MIN_PARAGRAPH_SPACING = 0
		const val MAX_PARAGRAPH_SPACING = 32
		const val DEFAULT_PARAGRAPH_SPACING = 10
		const val MAX_COLUMN_WIDTH_DP = 680
		const val DEFAULT_AUTOSCROLL_SPEED = 0.35f
		const val MIN_SPEECH_RATE = 0.5f
		const val MAX_SPEECH_RATE = 2.0f
		const val DEFAULT_SPEECH_RATE = 1.0f
	}
}

/**
 * Colours as `0xRRGGBB`, with no alpha: an Android view given one of these as it is draws nothing. Views take the
 * opaque `0xAARRGGBB` forms below.
 */
data class TextPalette(val background: Int, val text: Int, val link: Int) {
	val backgroundCss get() = hex(background)
	val textCss get() = hex(text)
	val linkCss get() = hex(link)

	val backgroundArgb: Int get() = opaque(background)
	val textArgb: Int get() = opaque(text)
	val linkArgb: Int get() = opaque(link)

	private fun opaque(color: Int) = (0xFF shl 24) or (color and 0xFFFFFF)

	private fun hex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xFFFFFF)
}

/** The style sheet that goes into the chapter's `#kr-user` element. Colours win over the book's own, as asked. */
object TextReaderStyle {

	/** The name the custom font is declared under; the book cannot be using it for anything else. */
	const val CUSTOM_FAMILY = "kr-custom"

	/** The space at the two ends of the lines of vertical text, left and right of the screen. */
	private const val VERTICAL_SIDE = 16

	private val LIGHT = TextPalette(0xFFFFFF, 0x1A1A1A, 0x1565C0)
	private val SEPIA = TextPalette(0xF4ECD8, 0x5B4636, 0x8A4B08)
	private val DARK = TextPalette(0x1E1E1E, 0xD6D6D6, 0x8AB4F8)
	private val BLACK = TextPalette(0x000000, 0xBDBDBD, 0x8AB4F8)

	fun palette(theme: TextTheme, isAppNight: Boolean): TextPalette = when (theme) {
		TextTheme.APP -> if (isAppNight) DARK else LIGHT
		TextTheme.LIGHT -> LIGHT
		TextTheme.SEPIA -> SEPIA
		TextTheme.DARK -> DARK
		TextTheme.BLACK -> BLACK
	}

	/**
	 * @param customFontVersion the version of the custom font file when there is one, else null: [TextFont.CUSTOM] with
	 * no file looks like [TextFont.BOOK], and the file is only declared when it is used
	 * @param insetTopDp room for the status bar, so that the text starts below it whether the bars are shown or not;
	 * a changing inset would move the text under the reader's finger
	 */
	fun css(
		settings: TextReaderSettings,
		isAppNight: Boolean,
		insetTopDp: Int = 0,
		insetBottomDp: Int = 0,
		customFontVersion: Long? = null,
	): String {
		val s = settings.coerced()
		val p = palette(s.theme, isAppNight)
		val lineHeight = String.format(Locale.ROOT, "%.2f", s.lineHeight)
		val family = when (s.font) {
			TextFont.BOOK -> null
			TextFont.SERIF -> "Georgia, 'Noto Serif', serif"
			TextFont.SANS -> "Roboto, 'Noto Sans', sans-serif"
			TextFont.CUSTOM -> if (customFontVersion != null) "\"$CUSTOM_FAMILY\", 'Noto Serif', serif" else null
		}
		val sb = StringBuilder()
		if (s.font == TextFont.CUSTOM && customFontVersion != null) {
			sb.append("@font-face{font-family:\"").append(CUSTOM_FAMILY).append("\";src:url(\"")
				.append(BookPaths.fontUrl(customFontVersion)).append("\")}\n")
		}
		sb.append("html{font-size:").append(s.fontSizePercent).append("% !important;")
		sb.append("background:").append(p.backgroundCss).append(" !important;color:").append(p.textCss)
			.append(" !important}\n")
		sb.append("body{font-size:1em !important;line-height:").append(lineHeight).append(" !important;")
		sb.append("margin:0 !important;box-sizing:border-box !important;")
		sb.append("padding:").append(insetTopDp + 8).append("px ").append(s.marginDp).append("px ")
			.append(insetBottomDp + 8).append("px ").append(s.marginDp).append("px !important;")
		sb.append("background:").append(p.backgroundCss).append(" !important;color:").append(p.textCss)
			.append(" !important;overflow-wrap:break-word}\n")
		sb.append("body *{background:transparent !important;color:").append(p.textCss).append(" !important}\n")
		if (family != null) {
			sb.append("body, body *:not(pre):not(code):not(kbd):not(samp){font-family:").append(family)
				.append(" !important}\n")
		}
		sb.append("body p, body li, body blockquote, body dd, body dt{line-height:").append(lineHeight)
			.append(" !important}\n")
		if (s.justify) {
			sb.append("body p, body li, body dd, body blockquote{text-align:justify !important;hyphens:auto}\n")
		}
		sb.append("a, a *{color:").append(p.linkCss).append(" !important}\n")
		sb.append(".kr-nav{text-align:center;margin:1.5em 0}\n")
		sb.append("body .kr-nav button{font:inherit;padding:.6em 1.4em;border:1px solid ").append(p.linkCss)
			.append(" !important;border-radius:2em;background:transparent !important;color:").append(p.linkCss)
			.append(" !important}\n")
		// The block being read aloud; more specific than the rule that clears every background above
		sb.append("body *.kr-speaking{background:").append(p.linkCss).append("33 !important;border-radius:.25em}\n")
		sb.append("html:not(.kr-v) body *{box-sizing:border-box !important;max-width:100% !important}\n")
		sb.append("html:not(.kr-v) body pre{white-space:pre-wrap !important;overflow-wrap:anywhere !important}\n")
		if (s.flow == TextFlow.PAGES) {
			appendPages(sb, s, insetTopDp, insetBottomDp)
		} else {
			appendScroll(sb)
		}
		appendDirection(sb, s, insetTopDp, insetBottomDp)
		return sb.toString()
	}

	/**
	 * Horizontal scroll mode: lock the document to the viewport width so wide tables, fixed-width
	 * containers, inline-sized media, or margins in a book never create sideways scrolling. Scoped to
	 * `html:not(.kr-v)` so vertical writing mode (`kr-v` / `kr-vs`) keeps its sideways flow untouched.
	 */
	private fun appendScroll(sb: StringBuilder) {
		sb.append("html:not(.kr-v){margin:0 !important;padding:0 !important;width:100% !important;")
			.append("max-width:100% !important;overflow-x:hidden !important}\n")
		sb.append("html:not(.kr-v) body{width:100% !important;max-width:100% !important;min-width:0 !important;")
			.append("height:auto !important;max-height:none !important;overflow-x:hidden !important;")
			.append("overflow-x:clip !important;overflow-wrap:break-word !important}\n")
		sb.append("html:not(.kr-v) body img, html:not(.kr-v) body video{max-width:100% !important;height:auto !important}\n")
		sb.append("html:not(.kr-v) body svg{max-width:100% !important;height:auto}\n")
		// Skip layout/paint of off-screen blocks on large single-document books so opening/resuming is instant
		sb.append("html:not(.kr-v) body [data-kr-b]{content-visibility:auto;contain-intrinsic-size:auto 3em}\n")
		// Block horizontal pan gestures in the browser compositor so scroll mode can never drift sideways
		sb.append("html:not(.kr-v), html:not(.kr-v) body{touch-action:pan-y !important}\n")
	}

	/**
	 * What the direction of the text adds. The page script decides, once it has seen the book, whether the page is
	 * vertical, and marks the document with `kr-v` or `kr-h`; these rules only apply under those marks, so that a
	 * book that is left alone is styled exactly as before. They come last and are more specific than the rules above,
	 * so they win over them.
	 */
	private fun appendDirection(sb: StringBuilder, s: TextReaderSettings, insetTopDp: Int, insetBottomDp: Int) {
		// A book that is forced horizontal must not keep its own vertical writing mode
		sb.append("html.kr-h, html.kr-h body, html.kr-h body *{writing-mode:horizontal-tb !important}\n")
		// The lines run down the screen, so the margin the reader chose is what the lines start and end away from
		val top = insetTopDp + 8 + s.marginDp
		val bottom = insetBottomDp + 8 + s.marginDp
		sb.append("html.kr-v, html.kr-v body{writing-mode:vertical-rl !important}\n")
		sb.append("html.kr-v body{height:100vh !important;padding:").append(top).append("px ").append(VERTICAL_SIDE)
			.append("px ").append(bottom).append("px ").append(VERTICAL_SIDE).append("px !important}\n")
		// The chapter buttons keep their text horizontal, and sit at the ends of the lines of the book
		sb.append("html.kr-v .kr-nav{margin:0 1.5em}\n")
		sb.append("html.kr-v body .kr-nav button{writing-mode:horizontal-tb !important}\n")
		// Vertical text that is scrolled (the script marks the page kr-vs and puts the body's content into #kr-vs): the
		// page itself must not scroll, so the root and the body are exactly one screen and the container takes the
		// screen and scrolls sideways by itself. The reader's margins are the container's padding then
		sb.append("html.kr-vs, html.kr-vs body{overflow:hidden !important;width:100vw !important;")
			.append("height:100vh !important;margin:0 !important;padding:0 !important}\n")
		sb.append("html.kr-vs #kr-vs{writing-mode:vertical-rl !important;overflow-x:auto !important;")
			.append("overflow-y:hidden !important;width:100vw;height:100vh;box-sizing:border-box;padding:")
			.append(top).append("px ").append(VERTICAL_SIDE).append("px ").append(bottom).append("px ")
			.append(VERTICAL_SIDE).append("px}\n")
		if (s.flow == TextFlow.PAGES) {
			// Columns of vertical text are stacked down the page, not set side by side: each is one screen high and as
			// wide as the screen, so a page is one column and the pages follow each other downwards. The script turns
			// them right to left in the reader's eyes (the way the book reads) by what it does with taps and swipes
			val gap = top + bottom
			sb.append("html.kr-v body{width:100vw !important;column-width:calc(100vh - ").append(gap)
				.append("px) !important;column-gap:").append(gap).append("px !important;column-fill:auto !important}\n")
			sb.append("html.kr-v body img, html.kr-v body svg, html.kr-v body video{max-height:calc(100vh - ")
				.append(gap).append("px) !important;max-width:calc(100vw - ").append(VERTICAL_SIDE * 2)
				.append("px) !important}\n")
		}
	}

	/**
	 * One column per screen: the column is as wide as the text area and the gap is the two margins, so that the
	 * columns sit exactly one screen width apart and a page is a multiple of the screen width. The columns fill the
	 * height of the screen and the rest runs on to the right.
	 */
	private fun appendPages(sb: StringBuilder, s: TextReaderSettings, insetTopDp: Int, insetBottomDp: Int) {
		val gap = s.marginDp * 2
		// Parts of the body cannot be pushed out of a column, so what would be taller than one is made to fit
		val maxMedia = insetTopDp + insetBottomDp + 32
		sb.append("html{overflow:hidden !important;height:100% !important}\n")
		sb.append("body{height:100vh !important;column-width:calc(100vw - ").append(gap)
			.append("px) !important;column-gap:").append(gap).append("px !important;column-fill:auto !important}\n")
		sb.append("body img, body svg, body video{max-height:calc(100vh - ").append(maxMedia)
			.append("px) !important;width:auto;max-width:100% !important;object-fit:contain}\n")
		sb.append("body img, body svg, body figure, body tr, body pre{break-inside:avoid}\n")
		// Pages are turned by tap and swipe; the buttons that scroll mode ends its chapters with have no place
		sb.append(".kr-nav{display:none !important}\n")
	}
}
