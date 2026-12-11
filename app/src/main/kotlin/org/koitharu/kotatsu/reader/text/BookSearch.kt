package org.koitharu.kotatsu.reader.text

import java.text.Normalizer
import java.util.Locale

/**
 * Finding words in the text of a chapter, ignoring case and accents. Pure, so that it can be tested on the JVM.
 *
 * Offsets are always those of the original block text (what the page calls the block's textContent), never of the
 * folded copy: folding may change the length of a letter (an accent taken off, an "İ" that becomes two letters), so
 * each folded character remembers where it came from.
 */
object BookSearch {

	const val MAX_RESULTS = 500
	const val MIN_QUERY_LENGTH = 2

	private const val CONTEXT = 40

	/** A text folded for matching, and for each of its characters the index in the original text it came from. */
	class Folded(val text: String, val origin: IntArray, val originEnd: IntArray)

	/** What surrounds a match, from the original text, whitespace collapsed; [before] and [after] may carry an ellipsis. */
	data class Snippet(val before: String, val match: String, val after: String)

	/** [start] and [end] are offsets in the block's original text, [end] excluded. */
	data class Match(val block: Int, val start: Int, val end: Int, val snippet: Snippet)

	/**
	 * Lower case, without accents (canonical decomposition, combining marks dropped), and with every run of white space
	 * made one space. Uses a zero-allocation ASCII fast-path for speed across full novels.
	 */
	fun fold(text: String): Folded {
		val n = text.length
		val out = StringBuilder(n)
		var origin = IntArray(n + 16)
		var originEnd = IntArray(n + 16)
		var length = 0
		var i = 0
		while (i < n) {
			val c = text[i]
			if (c.code < 128) {
				val foldedCh = when {
					c in 'A'..'Z' -> (c.code + 32).toChar()
					c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' || c == '\u000B' -> ' '
					else -> c
				}
				if (foldedCh == ' ' && length > 0 && out[length - 1] == ' ') {
					originEnd[length - 1] = i + 1
				} else {
					if (length >= origin.size) {
						val grown = origin.size * 2
						origin = origin.copyOf(grown)
						originEnd = originEnd.copyOf(grown)
					}
					out.append(foldedCh)
					origin[length] = i
					originEnd[length] = i + 1
					length++
				}
				i++
				continue
			}
			val cp = text.codePointAt(i)
			val width = Character.charCount(cp)
			val piece = foldCodePoint(cp)
			for (ch in piece) {
				if (ch == ' ' && length > 0 && out[length - 1] == ' ') {
					// A run of white space is one space; the run's last character is where the match may end
					originEnd[length - 1] = i + width
					continue
				}
				if (length >= origin.size) {
					val grown = origin.size * 2
					origin = origin.copyOf(grown)
					originEnd = originEnd.copyOf(grown)
				}
				out.append(ch)
				origin[length] = i
				originEnd[length] = i + width
				length++
			}
			i += width
		}
		return Folded(out.toString(), origin.copyOf(length), originEnd.copyOf(length))
	}

	private fun foldCodePoint(cp: Int): String {
		if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
			return " "
		}
		val decomposed = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFD)
		val sb = StringBuilder(decomposed.length)
		var j = 0
		while (j < decomposed.length) {
			val part = decomposed.codePointAt(j)
			j += Character.charCount(part)
			val type = Character.getType(part)
			if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() ||
				type == Character.ENCLOSING_MARK.toInt()
			) {
				continue
			}
			sb.appendCodePoint(part)
		}
		return sb.toString().lowercase(Locale.ROOT)
	}

	/** The query as it is matched: folded and trimmed. Empty when there is nothing to look for. */
	fun normalizeQuery(query: String): String = fold(query).text.trim()

	fun isSearchable(query: String): Boolean = normalizeQuery(query).length >= MIN_QUERY_LENGTH

	/**
	 * Every non-overlapping place of [query] in [text], in order, as offsets of [text].
	 * @return pairs of start and end (excluded); empty for a query that is too short
	 */
	fun findAll(text: String, query: String, limit: Int = Int.MAX_VALUE): List<IntRange> =
		findAll(fold(text), normalizeQuery(query), limit)

	private fun findAll(folded: Folded, needle: String, limit: Int): List<IntRange> {
		if (needle.length < MIN_QUERY_LENGTH) {
			return emptyList()
		}
		val found = ArrayList<IntRange>()
		var from = 0
		while (found.size < limit) {
			val at = folded.text.indexOf(needle, from)
			if (at < 0) {
				break
			}
			val last = at + needle.length - 1
			// end is excluded; stored as the range's last so that an empty match cannot exist
			found.add(folded.origin[at]..<folded.originEnd[last])
			from = at + needle.length
		}
		return found
	}

	/**
	 * The matches of [query] in the blocks of one chapter, in reading order.
	 * @param limit how many to return at most
	 */
	fun searchBlocks(blocks: List<String>, query: String, limit: Int = MAX_RESULTS): List<Match> {
		val needle = normalizeQuery(query)
		if (needle.length < MIN_QUERY_LENGTH || limit <= 0) {
			return emptyList()
		}
		val matches = ArrayList<Match>()
		for ((index, text) in blocks.withIndex()) {
			val folded = fold(text)
			for (range in findAll(folded, needle, limit - matches.size)) {
				matches.add(Match(index, range.first, range.last + 1, snippet(text, range.first, range.last + 1)))
			}
			if (matches.size >= limit) {
				break
			}
		}
		return matches
	}

	/** Fast search over pre-folded blocks (cached per chapter by [BookSearcher]). */
	fun searchFolded(
		blocks: List<String>,
		foldedBlocks: List<Folded>,
		needle: String,
		limit: Int = MAX_RESULTS,
	): List<Match> {
		if (needle.length < MIN_QUERY_LENGTH || limit <= 0) {
			return emptyList()
		}
		val matches = ArrayList<Match>()
		val count = minOf(blocks.size, foldedBlocks.size)
		for (index in 0 until count) {
			val folded = foldedBlocks[index]
			if (!folded.text.contains(needle)) continue
			val text = blocks[index]
			for (range in findAll(folded, needle, limit - matches.size)) {
				matches.add(Match(index, range.first, range.last + 1, snippet(text, range.first, range.last + 1)))
			}
			if (matches.size >= limit) {
				break
			}
		}
		return matches
	}

	/**
	 * Single-pass HTML tag stripper + ASCII/Unicode folder used by [BookSearcher] to quickly eliminate non-matching
	 * chapters without invoking Jsoup DOM parsing. Decodes common named/numeric entities so entity-encoded text
	 * (e.g. `&eacute;`, `&#39;`) is never missed; if an unknown entity appears, returns null to signal full parse.
	 */
	fun fastFoldHtmlForPrefilter(html: String): String {
		val n = html.length
		val sb = StringBuilder(n / 2 + 16)
		var i = 0
		var inTag = false
		var lastWasSpace = true
		while (i < n) {
			val c = html[i]
			if (inTag) {
				if (c == '>') {
					inTag = false
				}
				i++
				continue
			}
			if (c == '<') {
				inTag = true
				// Block-level tags act as whitespace separators between adjacent paragraphs
				if (!lastWasSpace && i + 1 < n) {
					val next = html[i + 1]
					val isBlockish = next == 'p' || next == 'P' || next == 'd' || next == 'D' ||
						next == 'h' || next == 'H' || next == 'l' || next == 'L' ||
						next == 'b' || next == 'B' || next == 't' || next == 'T' || next == '/'
					if (isBlockish) {
						// Preserve contiguous inline tags (<i>d</i>ragon) while still allowing block words not to glue
						val tagStart = if (next == '/') i + 2 else i + 1
						if (tagStart < n) {
							val t0 = html[tagStart].lowercaseChar()
							val t1 = if (tagStart + 1 < n) html[tagStart + 1].lowercaseChar() else ' '
							val inline = (t0 == 'i' && !t1.isLetter()) ||
								(t0 == 'b' && !t1.isLetter()) ||
								(t0 == 'u' && !t1.isLetter()) ||
								(t0 == 'a' && !t1.isLetter()) ||
								(t0 == 'e' && t1 == 'm') ||
								(t0 == 's' && (t1 == 'p' || t1 == 't' || t1 == 'u')) ||
								(t0 == 'r' && (t1 == 'u' || t1 == 'b' || t1 == 't' || t1 == 'p'))
							if (!inline) {
								sb.append(' ')
								lastWasSpace = true
							}
						}
					}
				}
				i++
				continue
			}
			if (c == '&') {
				val semi = html.indexOf(';', i + 1)
				if (semi > i + 1 && semi - i <= 10) {
					val ent = html.substring(i + 1, semi)
					val decoded = decodeSimpleEntity(ent)
					if (decoded != null) {
						for (ch in fold(decoded).text) {
							if (ch == ' ') {
								if (!lastWasSpace) {
									sb.append(' ')
									lastWasSpace = true
								}
							} else {
								sb.append(ch)
								lastWasSpace = false
							}
						}
						i = semi + 1
						continue
					}
				}
			}
			if (c.code < 128) {
				val foldedCh = when {
					c in 'A'..'Z' -> (c.code + 32).toChar()
					c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' || c == '\u000B' -> ' '
					else -> c
				}
				if (foldedCh == ' ') {
					if (!lastWasSpace) {
						sb.append(' ')
						lastWasSpace = true
					}
				} else {
					sb.append(foldedCh)
					lastWasSpace = false
				}
				i++
			} else {
				val cp = html.codePointAt(i)
				val width = Character.charCount(cp)
				for (ch in foldCodePoint(cp)) {
					if (ch == ' ') {
						if (!lastWasSpace) {
							sb.append(' ')
							lastWasSpace = true
						}
					} else {
						sb.append(ch)
						lastWasSpace = false
					}
				}
				i += width
			}
		}
		return sb.toString()
	}

	private fun decodeSimpleEntity(ent: String): String? = when (ent) {
		"nbsp" -> " "
		"amp" -> "&"
		"lt" -> "<"
		"gt" -> ">"
		"quot" -> "\""
		"apos" -> "'"
		"mdash", "ndash" -> "-"
		"lsquo", "rsquo" -> "'"
		"ldquo", "rdquo" -> "\""
		"hellip" -> "..."
		else -> if (ent.startsWith("#")) {
			val code = if (ent.startsWith("#x", ignoreCase = true)) {
				ent.substring(2).toIntOrNull(16)
			} else {
				ent.substring(1).toIntOrNull(10)
			}
			if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else null
		} else {
			null
		}
	}

	fun snippet(text: String, start: Int, end: Int): Snippet {
		val from = (start - CONTEXT).coerceAtLeast(0)
		val to = (end + CONTEXT).coerceAtMost(text.length)
		var before = collapse(text.substring(from, start))
		var after = collapse(text.substring(end, to))
		val match = collapse(text.substring(start, end))
		if (from > 0) {
			before = "…" + before.trimStart()
		}
		if (to < text.length) {
			after = after.trimEnd() + "…"
		}
		return Snippet(before, match, after)
	}

	private fun collapse(text: String): String {
		val sb = StringBuilder(text.length)
		for (ch in text) {
			val space = ch.isWhitespace() || Character.isSpaceChar(ch)
			if (space) {
				if (sb.isEmpty() || sb[sb.length - 1] != ' ') sb.append(' ')
			} else {
				sb.append(ch)
			}
		}
		return sb.toString()
	}
}
