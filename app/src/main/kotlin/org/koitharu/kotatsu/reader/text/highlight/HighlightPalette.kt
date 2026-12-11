package org.koitharu.kotatsu.reader.text.highlight

/**
 * The colours a highlight can have. Each is only an index; the page paints it with a see-through colour that reads on
 * the light, dark and sepia themes alike (the text keeps its own colour), see the style the script adds.
 */
object HighlightPalette {

	const val COUNT = 4
	const val DEFAULT = 0

	/** A stored value that is not one of ours (a database from a newer version) is drawn in the first colour. */
	fun normalize(color: Int): Int = if (color in 0 until COUNT) color else DEFAULT

	/** The colours as they are shown in a list of choices, for a dot in front of a name. */
	val SWATCHES: IntArray = intArrayOf(0xFFE6B800.toInt(), 0xFF3FAE4A.toInt(), 0xFF2F8BDB.toInt(), 0xFFD9467A.toInt())
}
