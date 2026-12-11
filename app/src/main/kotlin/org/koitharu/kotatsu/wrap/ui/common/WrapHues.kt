package org.koitharu.kotatsu.wrap.ui.common

/**
 * The Wrap's own colour families, picked by hand rather than taken from the app theme so each slide
 * reads as a different, clearly named colour. Every family has three tones, each with an ink that
 * passes 4.5:1 on it (4:1 at the story's muted text alpha):
 * - [vivid], the slide surface in light mode;
 * - [deep], the slide surface in dark mode, darker but still saturated;
 * - [pastel], the accent tone (tiles, stickers, charts) that sits on another family's surface.
 * Values are ARGB so the Canvas-drawn share card can use them without Compose.
 */
internal enum class WrapHue(
	val vivid: Int,
	val onVivid: Int,
	val deep: Int,
	val onDeep: Int,
	val pastel: Int,
	val onPastel: Int,
) {
	COBALT(0xFF2156E8, 0xFFFFFFFF, 0xFF1C3FA8, 0xFFDCE4FF, 0xFFC9D8FF, 0xFF071A52),
	CORAL(0xFFC92F25, 0xFFFFFFFF, 0xFF8C1D14, 0xFFFFDAD4, 0xFFFFC2B8, 0xFF4A0A05),
	EMERALD(0xFF08744A, 0xFFFFFFFF, 0xFF0C5C38, 0xFFC8F5DC, 0xFFA8EBC6, 0xFF00331C),
	MARIGOLD(0xFFFFB81F, 0xFF2B1D00, 0xFF8C4F00, 0xFFFFE6A8, 0xFFFFDF8A, 0xFF3A2A00),
	VIOLET(0xFF7440DC, 0xFFFFFFFF, 0xFF4A26A0, 0xFFEADDFF, 0xFFD9C6FF, 0xFF23084F),
	TEAL(0xFF00747D, 0xFFFFFFFF, 0xFF005A61, 0xFFC2F2F5, 0xFF9EE8EE, 0xFF00363B),
	BERRY(0xFFC2185B, 0xFFFFFFFF, 0xFF85133F, 0xFFFFD9E4, 0xFFFFB8CF, 0xFF47001F),
	TANGERINE(0xFFBF4805, 0xFFFFFFFF, 0xFF8A3400, 0xFFFFDCC7, 0xFFFFC49E, 0xFF4A1A00),
	;

	constructor(vivid: Long, onVivid: Long, deep: Long, onDeep: Long, pastel: Long, onPastel: Long) : this(
		vivid.toInt(), onVivid.toInt(), deep.toInt(), onDeep.toInt(), pastel.toInt(), onPastel.toInt(),
	)

	fun surface(dark: Boolean): Int = if (dark) deep else vivid

	fun onSurface(dark: Boolean): Int = if (dark) onDeep else onVivid

	/** Two families that clash pleasantly with this one, used for a slide's second and third accents. */
	val partners: Pair<WrapHue, WrapHue>
		get() = when (this) {
			COBALT -> MARIGOLD to CORAL
			CORAL -> EMERALD to MARIGOLD
			EMERALD -> MARIGOLD to BERRY
			MARIGOLD -> VIOLET to COBALT
			VIOLET -> MARIGOLD to TEAL
			TEAL -> CORAL to MARIGOLD
			BERRY -> MARIGOLD to TEAL
			TANGERINE -> COBALT to EMERALD
		}
}
