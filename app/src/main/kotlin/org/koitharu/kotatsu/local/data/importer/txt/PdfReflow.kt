package org.koitharu.kotatsu.local.data.importer.txt

/**
 * Turns the lines of text a PDF gives, page by page, back into paragraphs. A PDF only knows where each line is drawn,
 * so a paragraph comes out as a pile of short lines, with words cut by hyphens at their ends; this joins them again.
 *
 * Pure, and tuned on how books are typeset, not on one file: the rules are small and each one only ever splits or joins
 * where a reader would.
 */
object PdfReflow {

	/**
	 * One line of a page. [top] and [bottom] are where it sits on the page, growing downwards, or null when the PDF
	 * does not say; they are only compared with each other, so their unit does not matter.
	 */
	class Line(val text: String, val top: Float? = null, val bottom: Float? = null)

	/** A line shorter than this share of the usual one that ends a sentence also ends its paragraph. */
	private const val SHORT_LINE_SHARE = 0.6

	/** Space between two lines, in lines of text, from which a new paragraph starts. */
	private const val PARAGRAPH_GAP = 0.6

	/**
	 * A line that ends a sentence and is clearly shorter than a full one also ends its paragraph, when the next line starts
	 * like a new sentence: a paragraph's last line is short, and a full line that happens to end a sentence is not.
	 */
	private const val CLEARLY_SHORT_LINE_SHARE = 0.88

	/** A line shorter than this share of the usual one, with no end of sentence, followed by a new sentence, is a heading. */
	private const val HEADING_LINE_SHARE = 0.5

	/** Fewer lines than this and what is "the usual line" cannot be told, so the length rule is not used. */
	private const val MIN_LINES_FOR_LENGTH = 4

	private const val SOFT_HYPHEN = '­'

	private const val SENTENCE_OPENERS = "\"“«‘¿¡—–"

	private const val TERMINAL = ".!?…:;\"”’»)]。！？"

	/**
	 * @param pages the lines of each page in reading order
	 * @return the paragraphs that start on each page. A paragraph that goes on over a page break stays with the page it
	 * began on, so the list has one entry per page, empty for a page without text.
	 */
	fun paragraphs(pages: List<List<Line>>): List<List<String>> {
		val cleaned = pages.map { dropPageNumber(it.map { line -> trimmed(line) }) }
		val usual = usualLength(cleaned.flatten().filter { it.text.isNotEmpty() })
		val medianHeight = medianHeight(cleaned.flatten())
		val result = ArrayList<MutableList<String>>(pages.size)
		// The next line of the text, wherever it falls: a heading is told from the line that follows it, even over a page
		val flat = cleaned.flatten()
		var flatIndex = -1
		var previousWasHeading = false
		// The paragraph still open at the end of the previous page, and the list it will be written to
		var open: StringBuilder? = null
		var openOn: MutableList<String>? = null
		var previous: Line? = null

		for (page in cleaned) {
			val onPage = ArrayList<String>()
			result.add(onPage)
			var startOfPage = true
			for (line in page) {
				flatIndex++
				if (line.text.isEmpty()) {
					flush(open, openOn)
					open = null
					previous = null
					previousWasHeading = false
					startOfPage = false
					continue
				}
				val next = flat.getOrNull(flatIndex + 1)?.takeIf { it.text.isNotEmpty() }
				val heading = isHeading(line, next, usual)
				val current = open
				if (current == null) {
					open = StringBuilder(line.text)
					openOn = onPage
				} else if (heading || previousWasHeading) {
					// A heading stands alone, and so does what follows it start a paragraph
					flush(open, openOn)
					open = StringBuilder(line.text)
					openOn = onPage
				} else if (startOfPage) {
					// Over a page break the gap and the position tell nothing; only how the last line ended does
					if (endsParagraph(previous, line, usual)) {
						flush(open, openOn)
						open = StringBuilder(line.text)
						openOn = onPage
					} else {
						join(current, line.text)
					}
				} else if (startsParagraph(previous, line, usual, medianHeight)) {
					flush(open, openOn)
					open = StringBuilder(line.text)
					openOn = onPage
				} else {
					join(current, line.text)
				}
				previous = line
				previousWasHeading = heading
				startOfPage = false
			}
		}
		flush(open, openOn)
		return result
	}

	private fun flush(open: StringBuilder?, into: MutableList<String>?) {
		if (open != null && into != null && open.isNotEmpty()) {
			into.add(open.toString())
		}
	}

	private fun trimmed(line: Line): Line {
		val text = line.text.replace(' ', ' ').trim().replace(Regex("\\s+"), " ")
		return if (text == line.text) line else Line(text, line.top, line.bottom)
	}

	/** A lone number at the top or the bottom of a page is the page's own number, not part of the text. */
	private fun dropPageNumber(page: List<Line>): List<Line> {
		val texts = page.filter { it.text.isNotEmpty() }
		if (texts.size < 2) {
			return page
		}
		val drop = HashSet<Line>()
		for (candidate in listOf(texts.first(), texts.last())) {
			if (candidate.text.length <= 4 && candidate.text.all { it.isDigit() }) {
				drop.add(candidate)
			}
		}
		return if (drop.isEmpty()) page else page.filter { it !in drop }
	}

	/** About how long a full line is: a high percentile, so that short lines of verse or dialogue do not drag it down. */
	private fun usualLength(lines: List<Line>): Int {
		if (lines.size < MIN_LINES_FOR_LENGTH) {
			return 0
		}
		val lengths = lines.map { it.text.length }.sorted()
		return lengths[(lengths.size * 0.9).toInt().coerceAtMost(lengths.size - 1)]
	}

	private fun medianHeight(lines: List<Line>): Float? {
		val heights = lines.mapNotNull { line ->
			val top = line.top
			val bottom = line.bottom
			if (top != null && bottom != null && bottom > top) bottom - top else null
		}.sorted()
		return heights.getOrNull(heights.size / 2)
	}

	private fun startsParagraph(
		previous: Line?,
		line: Line,
		usual: Int,
		medianHeight: Float?,
	): Boolean {
		val before = previous
		if (before != null && medianHeight != null) {
			val bottom = before.bottom
			val top = line.top
			if (bottom != null && top != null && top - bottom > PARAGRAPH_GAP * medianHeight) {
				return true
			}
		}
		return endsParagraph(before, line, usual)
	}

	/** Whether the paragraph so far is finished by the way its last line looks, and by how [next] starts. */
	private fun endsParagraph(last: Line?, next: Line, usual: Int): Boolean {
		val lastText = last?.text ?: return false
		if (usual <= 0 || lastText.last() !in TERMINAL) {
			return false
		}
		if (lastText.length < usual * SHORT_LINE_SHARE) {
			return true
		}
		return lastText.length < usual * CLEARLY_SHORT_LINE_SHARE && startsSentence(next.text)
	}

	/** A short line that ends no sentence and is followed by a new one: a title, which is not part of the text around it. */
	private fun isHeading(line: Line, next: Line?, usual: Int): Boolean {
		if (usual <= 0 || next == null || line.text.isEmpty()) {
			return false
		}
		return line.text.length < usual * HEADING_LINE_SHARE && line.text.last() !in TERMINAL && startsSentence(next.text)
	}

	private fun startsSentence(text: String): Boolean {
		val first = text.firstOrNull() ?: return false
		return first.isUpperCase() || first.isDigit() || first in SENTENCE_OPENERS
	}

	/** Adds a line to a paragraph: a word cut at the end of the line is made whole again, anything else gets a space. */
	private fun join(paragraph: StringBuilder, line: String) {
		val last = paragraph.lastOrNull() ?: run {
			paragraph.append(line)
			return
		}
		val beforeLast = if (paragraph.length >= 2) paragraph[paragraph.length - 2] else ' '
		val first = line.first()
		when {
			last == SOFT_HYPHEN -> {
				paragraph.setLength(paragraph.length - 1)
				paragraph.append(line)
			}

			(last == '-' || last == '‐') && beforeLast.isLetter() && first.isLetter() -> {
				if (first.isLowerCase()) {
					// "informa-" and "tion" are one word
					paragraph.setLength(paragraph.length - 1)
				}
				// Anything else ("Jean-" and "Paul") is a word that has a hyphen of its own
				paragraph.append(line)
			}

			else -> paragraph.append(' ').append(line)
		}
	}
}
