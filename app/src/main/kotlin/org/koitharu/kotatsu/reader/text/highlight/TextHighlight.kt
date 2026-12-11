package org.koitharu.kotatsu.reader.text.highlight

/** A highlight of a book, as the reader and its lists use it. */
data class TextHighlight(
	val id: Long,
	val chapterId: Long,
	val startBlock: Int,
	val startOffset: Int,
	val endBlock: Int,
	val endOffset: Int,
	val color: Int,
	val note: String?,
	val quote: String,
	val createdAt: Long,
) {

	val hasNote: Boolean get() = !note.isNullOrBlank()
}

fun TextHighlightEntity.toHighlight() = TextHighlight(
	id = id,
	chapterId = chapterId,
	startBlock = startBlock,
	startOffset = startOffset,
	endBlock = endBlock,
	endOffset = endOffset,
	color = HighlightPalette.normalize(color),
	note = note,
	quote = quote,
	createdAt = createdAt,
)
