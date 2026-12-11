package org.koitharu.kotatsu.local.data.importer.txt

/**
 * @param showHeading whether the title is a heading found in the text, and so is also written at the top of the
 * chapter. A title made up by the splitter ("Part 2") is for the table of contents only.
 */
class TextChapter(
	val title: String,
	val paragraphs: List<String>,
	val showHeading: Boolean,
)

/** Cuts the text of a plain file into chapters. */
object TextChapters {

	/** Longest line that can be a heading: a longer one is a sentence. */
	const val MAX_HEADING_LENGTH = 80

	/** About how much text one part holds when the text has no headings to cut at. */
	const val PART_SIZE = 50_000

	private const val MIN_HEADINGS = 2

	private const val KEYWORDS = "(?iu:chapter|chap|chapitre|cap[ií]tulo|capitolo|kapitel|глава|часть|part|partie|parte|" +
		"teil|book|livre)"

	// Case-sensitive on purpose: a lower case "i" after "Part" is a word of the sentence, not the numeral
	private const val NUMBER = "(?:\\d+|[IVXLCDM]+|(?i:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|" +
		"thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|hundred))"

	private val NUMBERED = Regex("^$KEYWORDS\\.?\\s+$NUMBER(?:$|[\\s.:)\\-–—].*)")

	private val STANDALONE = Regex(
		"^(?iu:prologue|prolog|pr[óo]logo|epilogue|epilog|[ée]pilogue|epilogo|ep[ií]logo|preface|pr[ée]face|foreword|" +
			"afterword|introduction|interlude|пролог|эпилог)\\s*[.:!]?$",
	)

	private val CJK = Regex("^第[0-9０-９〇零一二三四五六七八九十百千万两]+[章回节節话話卷部篇集幕].*")

	fun isHeading(line: String): Boolean {
		val text = line.trim()
		if (text.isEmpty() || text.length > MAX_HEADING_LENGTH) {
			return false
		}
		// A line cut off in the middle of a sentence is not a title, even if it starts like one
		if (text.last() == ',' || text.last() == ';') {
			return false
		}
		return NUMBERED.matches(text) || STANDALONE.matches(text) || CJK.matches(text)
	}

	/**
	 * @param defaultTitle the title of text that is not under any heading, and of a short text with none at all
	 * @param partLabel the title of the nth part of a text cut by size, in the reader's language
	 */
	fun split(
		text: String,
		defaultTitle: String,
		partLabel: (Int) -> String = { "Part $it" },
	): List<TextChapter> {
		val lines = text.replace("\r\n", "\n").replace('\r', '\n').trim().split('\n')
		// Without any blank line the paragraphs cannot be told apart by them, so each line is one
		val lineIsParagraph = lines.none { it.isBlank() }

		val blocks = ArrayList<Block>()
		val current = ArrayList<String>()
		fun closeParagraph() {
			if (current.isNotEmpty()) {
				blocks.add(Block(current.joinToString(" "), isHeading = false))
				current.clear()
			}
		}
		for (raw in lines) {
			val line = raw.trim()
			when {
				line.isEmpty() -> closeParagraph()
				isHeading(line) -> {
					closeParagraph()
					blocks.add(Block(line.replace(WHITESPACE, " "), isHeading = true))
				}

				else -> {
					current.add(line)
					if (lineIsParagraph) closeParagraph()
				}
			}
		}
		closeParagraph()

		return if (blocks.count { it.isHeading } >= MIN_HEADINGS) {
			splitAtHeadings(blocks, defaultTitle)
		} else {
			splitBySize(blocks.map { it.text }, defaultTitle, partLabel)
		}
	}

	private fun splitAtHeadings(blocks: List<Block>, defaultTitle: String): List<TextChapter> {
		val result = ArrayList<TextChapter>()
		var title: String? = null
		var paragraphs = ArrayList<String>()
		fun close() {
			val name = title
			if (name != null) {
				result.add(TextChapter(name, paragraphs, showHeading = true))
			} else if (paragraphs.isNotEmpty()) {
				// What comes before the first heading is a chapter only if there is anything in it
				result.add(TextChapter(defaultTitle, paragraphs, showHeading = false))
			}
			paragraphs = ArrayList()
		}
		for (block in blocks) {
			if (block.isHeading) {
				close()
				title = block.text
			} else {
				paragraphs.add(block.text)
			}
		}
		close()
		return result
	}

	private fun splitBySize(
		paragraphs: List<String>,
		defaultTitle: String,
		partLabel: (Int) -> String,
	): List<TextChapter> {
		val parts = ArrayList<MutableList<String>>()
		var size = 0
		for (paragraph in paragraphs) {
			if (parts.isEmpty() || (size + paragraph.length > PART_SIZE && parts.last().isNotEmpty())) {
				parts.add(ArrayList())
				size = 0
			}
			parts.last().add(paragraph)
			size += paragraph.length
		}
		if (parts.size <= 1) {
			return listOf(TextChapter(defaultTitle, parts.firstOrNull().orEmpty(), showHeading = false))
		}
		return parts.mapIndexed { i, part -> TextChapter(partLabel(i + 1), part, showHeading = false) }
	}

	private class Block(val text: String, val isHeading: Boolean)

	private val WHITESPACE = Regex("\\s+")
}
