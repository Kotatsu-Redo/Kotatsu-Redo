package org.koitharu.kotatsu.reader.text

/** One piece of speech: a whole block of the chapter, or a sentence/part with its character offsets in the block. */
data class Utterance(
	val block: Int,
	val text: String,
	val startOffset: Int = 0,
	val endOffset: Int = -1,
)

/**
 * What is said and in which order when a chapter is read aloud. Kept apart from the speech engine so that it can be
 * tested: blocks that hold nothing to say are skipped, and text longer than the engine accepts is cut at sentences.
 */
object SpeechQueue {

	/** Below the engines' usual limit (`TextToSpeech.getMaxSpeechInputLength`, 4000), as that limit is a hard error. */
	const val DEFAULT_MAX_LENGTH = 3000

	private const val NO_BREAK_SPACE = 0xA0
	private const val ZERO_WIDTH_SPACE = 0x200B
	private const val IDEOGRAPHIC_FULL_STOP = 0x3002

	private val URL_REGEX = Regex("""(?i)\b(?:https?://|www\.)\S+""")
	private val FOOTNOTE_BRACKET_REGEX = Regex("""\[\s*(?:\d+|[*†‡§#])\s*\]""")
	private val SCENE_BREAK_REGEX = Regex("""[-=*~_•·─━═◇◆★☆※■□▪▫●○◎△▲▽▼]{2,}""")
	private val STRIP_SYMBOLS_REGEX = Regex("""[\[\]\{\}<>【】《》〈〉「」『』〔〕〖〗«»*_~`#|^\\•◆◇★☆►◄▸◂※†‡§¶■□▪▫●○◎△▲▽▼]""")
	private val EDGE_DASHES_REGEX = Regex("""(?<=^|\s)-([^-\s][^-\n]*[^-\s])-(?=$|\s)""")
	private val ARROW_PAUSE_REGEX = Regex("""\s*[→⇒➔➜⟶]\s*""")
	private val ELLIPSIS_BEFORE_TERM_REGEX = Regex("""(?:\.{2,}|…+)\s*([?!]+)""")
	private val DASH_PAUSE_REGEX = Regex("""\s*[—–]\s*""")
	private val ELLIPSIS_REGEX = Regex("""\.{2,}|…+""")
	private val MULTI_PUNCT_REGEX = Regex("""([,.!?;:])(?:\s*[,.!?;:])+""")
	private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([,.!?;:])""")

	/**
	 * Cleans novel/web-novel formatting so TTS engines never read brackets (`]`, `[`), footnote markers (`[1]`),
	 * geometric bullets (`■`), scene dividers (`***`, `---`, `───`), URLs, or stray markdown symbols aloud,
	 * while preserving natural phrasing and question/exclamation intonation (`......?` -> `?`).
	 */
	fun sanitizeForSpeech(raw: String): String {
		var s = raw
		s = URL_REGEX.replace(s, " ")
		s = FOOTNOTE_BRACKET_REGEX.replace(s, " ")
		s = SCENE_BREAK_REGEX.replace(s, " ")
		s = EDGE_DASHES_REGEX.replace(s, "$1")
		s = ARROW_PAUSE_REGEX.replace(s, ", ")
		s = STRIP_SYMBOLS_REGEX.replace(s, " ")
		s = ELLIPSIS_BEFORE_TERM_REGEX.replace(s, "$1")
		s = DASH_PAUSE_REGEX.replace(s, ", ")
		s = ELLIPSIS_REGEX.replace(s, ". ")
		s = normalize(s)
		s = SPACE_BEFORE_PUNCT_REGEX.replace(s, "$1")
		s = MULTI_PUNCT_REGEX.replace(s, "$1")
		return s.trim(' ', ',', ';', ':')
	}

	/** Whitespace of every kind becomes one space, as the page shows it; images and rules leave nothing. */
	fun normalize(raw: String): String {
		val sb = StringBuilder(raw.length)
		var space = false
		for (c in raw) {
			if (c.isWhitespace() || c.code == NO_BREAK_SPACE || c.code == ZERO_WIDTH_SPACE) {
				space = sb.isNotEmpty()
			} else {
				if (space) {
					sb.append(' ')
					space = false
				}
				sb.append(c)
			}
		}
		return sb.toString()
	}

	/** Whether there is anything to speak: a block of only punctuation or symbols is skipped too. */
	fun isSpeakable(text: String): Boolean = text.any { it.isLetterOrDigit() }

	/**
	 * @param texts the text of every block of the chapter, by block number
	 * @param startBlock where to begin; before 0 or after the end gives a queue from the start or an empty one
	 * @return the pieces to say, in order; empty when the rest of the chapter holds nothing to say
	 */
	fun build(texts: List<String>, startBlock: Int, maxLength: Int = DEFAULT_MAX_LENGTH): List<Utterance> {
		val result = ArrayList<Utterance>()
		for (block in startBlock.coerceAtLeast(0) until texts.size) {
			val text = normalize(texts[block])
			if (!isSpeakable(text)) {
				continue
			}
			for (part in split(text, maxLength)) {
				result += Utterance(block, part)
			}
		}
		return result
	}

	/**
	 * Splits each block into sentence-level [Utterance]s carrying exact `(startOffset, endOffset)`
	 * ranges into `texts[block]` so the reader can highlight the exact sentence being spoken.
	 */
	fun buildBySentence(
		texts: List<String>,
		startBlock: Int,
		maxLength: Int = DEFAULT_MAX_LENGTH,
		endBlock: Int = texts.size,
	): List<Utterance> {
		val result = ArrayList<Utterance>()
		val limit = maxLength.coerceAtLeast(1)
		val from = startBlock.coerceAtLeast(0)
		val until = endBlock.coerceAtMost(texts.size)
		for (block in from until until) {
			val raw = texts[block]
			if (!isSpeakable(raw)) continue
			for (range in sentenceRanges(raw, limit)) {
				val spoken = sanitizeForSpeech(raw.substring(range.first, range.last + 1))
				if (isSpeakable(spoken)) {
					result += Utterance(block = block, text = spoken, startOffset = range.first, endOffset = range.last)
				}
			}
		}
		return result
	}

	/** Splits [raw] into sentence character ranges (inclusive), breaking long sentences cleanly under [maxLength]. */
	internal fun sentenceRanges(raw: String, maxLength: Int = DEFAULT_MAX_LENGTH): List<IntRange> {
		val ranges = ArrayList<IntRange>()
		val len = raw.length
		var start = 0
		fun emitTrimmed(s: Int, eExclusive: Int) {
			var a = s
			var b = eExclusive - 1
			while (a <= b && raw[a].isWhitespace()) a++
			while (b >= a && raw[b].isWhitespace()) b--
			if (b < a) return
			if (b - a + 1 <= maxLength) {
				ranges += a..b
			} else {
				var cur = a
				while (cur <= b) {
					val endMax = minOf(b, cur + maxLength - 1)
					val cut = if (endMax < b) {
						val sp = raw.lastIndexOf(' ', endMax)
						if (sp > cur) sp - 1 else endMax
					} else {
						endMax
					}
					if (cut >= cur) ranges += cur..cut
					cur = cut + 1
					while (cur <= b && raw[cur].isWhitespace()) cur++
				}
			}
		}
		var i = 0
		while (i < len) {
			val c = raw[i]
			val isTerminator = c == '\n' ||
				c.code == IDEOGRAPHIC_FULL_STOP ||
				c == '！' || c == '？' ||
				((c == '.' || c == '!' || c == '?') && (i + 1 >= len || raw[i + 1].isWhitespace() || raw[i + 1] == '"' || raw[i + 1] == '”' || raw[i + 1] == '\''))
			if (isTerminator) {
				var end = i + 1
				while (end < len && (raw[end] == '"' || raw[end] == '”' || raw[end] == '\'' || raw[end] == '」' || raw[end] == '』')) {
					end++
				}
				emitTrimmed(start, end)
				start = end
				i = end
			} else {
				i++
			}
		}
		if (start < len) {
			emitTrimmed(start, len)
		}
		return ranges
	}

	/** Cuts at the last sentence end that fits, else at the last space, else in the middle of a word. */
	fun split(text: String, maxLength: Int): List<String> {
		val limit = maxLength.coerceAtLeast(1)
		if (text.length <= limit) {
			return listOf(text)
		}
		val parts = ArrayList<String>()
		var rest = text
		while (rest.length > limit) {
			var cut = lastSentenceEnd(rest, limit)
			if (cut <= 0) {
				cut = rest.lastIndexOf(' ', limit - 1) + 1
			}
			if (cut <= 0) {
				cut = limit
			}
			val part = rest.substring(0, cut).trim()
			if (part.isNotEmpty()) {
				parts += part
			}
			rest = rest.substring(cut).trim()
		}
		if (rest.isNotEmpty()) {
			parts += rest
		}
		return parts
	}

	/** @return the length of the text up to and with the last sentence end within [limit], or 0 if there is none */
	private fun lastSentenceEnd(text: String, limit: Int): Int {
		var i = minOf(limit, text.length) - 1
		while (i > 0) {
			val c = text[i]
			if ((c == '.' || c == '!' || c == '?' || c.code == IDEOGRAPHIC_FULL_STOP) && (i + 1 >= text.length || text[i + 1] == ' ')) {
				return i + 1
			}
			i--
		}
		return 0
	}

	/** The index of the first piece that belongs to [block] or a later one, or -1 when there is none. */
	fun indexOfBlock(queue: List<Utterance>, block: Int): Int = queue.indexOfFirst { it.block >= block }
}
