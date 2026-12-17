package org.koitharu.kotatsu.sourcescore.ui.avatar

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlin.random.Random

@Immutable
data class AvatarLayer(
	val name: String,
	val options: List<String>,
	/** Indices `[0, freeCount)` are free for everyone; indices `>= freeCount` require supporter. */
	val freeCount: Int = options.size,
) {
	fun isSupporterOption(index: Int): Boolean = index >= freeCount
}

@Immutable
data class AvatarPreset(
	val name: String,
	val state: List<Int>,
	val hasCrown: Boolean = false,
)

enum class AvatarFrame(
	val wireId: Int,
	val displayName: String,
	val shortLabel: String,
) {
	NONE(0, "None", "None"),
	GILDED_EDGE(1, "Gilded Edge", "Gold"),
	NORTH_STAR(2, "North Star", "Star"),
	TWILIGHT_ORBIT(3, "Twilight Orbit", "Twilight"),
	;

	val requiresSupporter: Boolean get() = wireId != 0

	companion object {
		fun fromWireId(id: Int): AvatarFrame? = entries.firstOrNull { it.wireId == id }
	}
}

enum class AvatarFamily(
	val prefix: String,
	val displayName: String,
	val shortLabel: String,
	val layers: List<AvatarLayer>,
	val presets: List<AvatarPreset>,
	val supporterPresets: List<AvatarPreset> = emptyList(),
) {
	KOTOTORO(
		prefix = "koto1:",
		displayName = "Kototoro",
		shortLabel = "Kototoro",
		layers = listOf(
			AvatarLayer(
				name = "Palette",
				options = listOf(
					"Kotatsu Purple", "Apricot", "Midnight", "Matcha", "Sakura", "Slate",
					"Royal Gold", "Obsidian Velvet", "Astral Pearl", "Rose Gold",
				),
				freeCount = 6,
			),
			AvatarLayer("Coat", listOf("Solid", "Tabby", "Spots", "Patch")),
			AvatarLayer("Eyes", listOf("Half moons", "Bright", "Happy", "Sleepy")),
			AvatarLayer("Reading", listOf("Phone", "Manga", "E-reader", "Spellbook")),
			AvatarLayer(
				name = "Sky",
				options = listOf("Quiet", "Moon", "Twinkles", "Planet", "Solar Eclipse"),
				freeCount = 4,
			),
		),
		presets = listOf(
			AvatarPreset("Classic", listOf(0, 0, 0, 0, 0)),
			AvatarPreset("Midnight", listOf(2, 1, 1, 3, 1)),
			AvatarPreset("Sunday Manga", listOf(1, 1, 0, 1, 2)),
			AvatarPreset("E-reader", listOf(5, 2, 3, 2, 0)),
			AvatarPreset("Matcha", listOf(3, 0, 2, 1, 3)),
			AvatarPreset("Sakura", listOf(4, 3, 1, 3, 2)),
		),
		supporterPresets = listOf(
			AvatarPreset("Little King", listOf(6, 0, 0, 1, 2), hasCrown = true),
			AvatarPreset("Eclipse Reader", listOf(7, 1, 3, 3, 4), hasCrown = true),
			AvatarPreset("Pearl Moon", listOf(8, 2, 1, 3, 1), hasCrown = false),
		),
	),
	GEOMETRIC_CAT(
		prefix = "gcat1:",
		displayName = "Geometric Cat",
		shortLabel = "Cat",
		layers = listOf(
			AvatarLayer(
				name = "Palette",
				options = listOf(
					"Mulberry", "Honey", "Lilac", "Coral", "Mint", "Dusk",
					"Royal Gold", "Obsidian Velvet", "Astral Pearl", "Rose Gold",
				),
				freeCount = 6,
			),
			AvatarLayer("Face", listOf("Chubby", "Fluffy", "Oval", "Mochi")),
			AvatarLayer("Ears", listOf("Pointed", "Petite", "Folded", "Rounded")),
			AvatarLayer("Coat", listOf("Solid", "Tabby", "Patch", "Tuxedo")),
			AvatarLayer("Eyes", listOf("Sparkle", "Joy", "Dreamy", "Wink")),
			AvatarLayer("Mouth", listOf("Classic :3", "Happy", "Blep", "Surprised")),
			AvatarLayer(
				name = "Accessory",
				options = listOf("Bell", "Scarf", "Bow", "Medallion", "Starlight Halo", "Velvet Cloak"),
				freeCount = 4,
			),
		),
		presets = listOf(
			AvatarPreset("Honey Bun", listOf(1, 0, 0, 1, 0, 0, 0)),
			AvatarPreset("Cloud Puff", listOf(2, 1, 1, 3, 1, 2, 2)),
			AvatarPreset("Pepper", listOf(3, 2, 2, 2, 3, 1, 1)),
			AvatarPreset("Mint Mochi", listOf(4, 3, 3, 0, 0, 3, 3)),
			AvatarPreset("Plum Jam", listOf(0, 0, 2, 1, 2, 0, 1)),
			AvatarPreset("Bluebell", listOf(5, 1, 0, 3, 0, 2, 0)),
		),
		supporterPresets = listOf(
			AvatarPreset("Honey Monarch", listOf(6, 0, 0, 1, 0, 0, 1), hasCrown = true),
			AvatarPreset("Velvet Prince", listOf(7, 1, 1, 3, 2, 0, 5), hasCrown = false),
			AvatarPreset("Star Mochi", listOf(8, 3, 3, 0, 1, 2, 4), hasCrown = false),
		),
	),
	FANTASY_FOLK(
		prefix = "gfolk1:",
		displayName = "Fantasy Folk",
		shortLabel = "Fantasy",
		layers = listOf(
			AvatarLayer(
				name = "Palette",
				options = listOf(
					"Mulberry", "Honey", "Lilac", "Coral", "Mint", "Dusk",
					"Royal Gold", "Obsidian Velvet", "Astral Pearl", "Rose Gold",
				),
				freeCount = 6,
			),
			AvatarLayer("Heritage", listOf("Human", "Neko-mimi", "Elf", "Mage", "Kitsune")),
			AvatarLayer("Face", listOf("Soft", "Anime", "Chubby", "Sharp")),
			AvatarLayer("Fringe", listOf("Spiky", "Sweep", "Blunt", "Tousled", "Wavy")),
			AvatarLayer("Eyes", listOf("Sparkle", "Joy", "Dreamy", "Wink")),
			AvatarLayer("Mouth", listOf("Smile", "Laugh", "Calm", "Fang", "Surprised")),
			AvatarLayer(
				name = "Outfit",
				options = listOf("Cape", "Scarf", "Robe", "Uniform", "Sovereign Tiara", "Astral Crown", "Noble Mantle"),
				freeCount = 4,
			),
		),
		presets = listOf(
			AvatarPreset("Guild Cat", listOf(1, 1, 2, 0, 3, 1, 0)),
			AvatarPreset("Forest Elf", listOf(4, 2, 1, 1, 0, 0, 2)),
			AvatarPreset("Starlight Mage", listOf(2, 3, 0, 2, 2, 4, 3)),
			AvatarPreset("Cozy Human", listOf(5, 0, 2, 4, 1, 0, 1)),
			AvatarPreset("Shrine Kitsune", listOf(0, 4, 1, 2, 0, 2, 2)),
		),
		supporterPresets = listOf(
			AvatarPreset("Crown Princess", listOf(6, 0, 1, 1, 0, 0, 4), hasCrown = false),
			AvatarPreset("Night Scholar", listOf(7, 3, 0, 2, 2, 0, 5), hasCrown = false),
			AvatarPreset("Rose Regent", listOf(9, 2, 1, 4, 0, 1, 6), hasCrown = true),
		),
	),
	FANTASY_CREATURES(
		prefix = "gfant1:",
		displayName = "Familiars",
		shortLabel = "Familiars",
		layers = listOf(
			AvatarLayer(
				name = "Palette",
				options = listOf(
					"Mulberry", "Honey", "Lilac", "Coral", "Mint", "Dusk",
					"Royal Gold", "Obsidian Velvet", "Astral Pearl", "Rose Gold",
				),
				freeCount = 6,
			),
			AvatarLayer("Species", listOf("Kitsune", "Owl", "Wolf", "Frog")),
			AvatarLayer("Eyes", listOf("Sparkle", "Joy", "Dreamy", "Wink")),
			AvatarLayer("Mouth", listOf("Smile", "Playful", "Happy", "Blep")),
			AvatarLayer(
				name = "Accessory",
				options = listOf("Bell", "Scarf", "Bow", "Medallion", "Starlight Halo", "Velvet Cloak"),
				freeCount = 4,
			),
		),
		presets = listOf(
			AvatarPreset("Ember Fox", listOf(1, 0, 0, 1, 0)),
			AvatarPreset("Moonwatch", listOf(0, 1, 2, 0, 1)),
			AvatarPreset("Snow Howl", listOf(5, 2, 0, 2, 3)),
			AvatarPreset("Puddle", listOf(4, 3, 1, 2, 1)),
		),
		supporterPresets = listOf(
			AvatarPreset("Sun Fox", listOf(6, 0, 0, 1, 1), hasCrown = true),
			AvatarPreset("Astral Owl", listOf(8, 1, 2, 0, 4), hasCrown = false),
			AvatarPreset("Velvet Wolf", listOf(7, 2, 0, 2, 5), hasCrown = false),
		),
	),
	;

	val layerSizes: List<Int> = layers.map { it.options.size }

	val defaultState: List<Int> = presets.first().state

	val combinations: Int = layerSizes.fold(1) { total, size -> total * size }

	fun accepts(state: List<Int>): Boolean =
		state.size == layerSizes.size && state.indices.all { i -> state[i] in 0 until layerSizes[i] }

	fun swatchColor(paletteIndex: Int): Color = when (this) {
		KOTOTORO -> KOTO_PALETTES[paletteIndex.coerceIn(0, KOTO_PALETTES.lastIndex)].main
		else -> SHARED_PALETTES[paletteIndex.coerceIn(0, SHARED_PALETTES.lastIndex)].primary
	}
}

@Immutable
data class AvatarSpec(
	val family: AvatarFamily,
	val state: List<Int> = family.defaultState,
	val hasCrown: Boolean = false,
	val frame: AvatarFrame = AvatarFrame.NONE,
) {
	init {
		require(family.accepts(state)) { "Invalid avatar state $state for ${family.name}" }
	}

	val requiresSupporter: Boolean
		get() {
			if (hasCrown || frame.requiresSupporter) return true
			return family.layers.indices.any { i -> family.layers[i].isSupporterOption(state[i]) }
		}

	fun encode(): String = AvatarCodec.encode(this)

	fun withLayer(index: Int, value: Int): AvatarSpec {
		val next = state.toMutableList()
		next[index] = value
		return copy(state = next)
	}

	/**
	 * Strips supporter-only layers, crown, and frame into a clean free equivalent matching the
	 * server's legacy fallback rules.
	 */
	fun toFreeEquivalent(fallbackSpec: AvatarSpec? = null): AvatarSpec {
		if (!requiresSupporter) return this
		val s = state.toMutableList()
		when (family) {
			AvatarFamily.KOTOTORO -> {
				s[0] = mapKotoPaletteToFree(s[0])
				if (s[4] >= 4) s[4] = 1
			}
			AvatarFamily.GEOMETRIC_CAT -> {
				s[0] = mapSharedPaletteToFree(s[0])
				s[6] = mapCompanionAccessoryToFree(s[6])
			}
			AvatarFamily.FANTASY_FOLK -> {
				s[0] = mapSharedPaletteToFree(s[0])
				s[6] = mapFolkOutfitToFree(s[6])
			}
			AvatarFamily.FANTASY_CREATURES -> {
				s[0] = mapSharedPaletteToFree(s[0])
				s[4] = mapCompanionAccessoryToFree(s[4])
			}
		}
		return AvatarSpec(family = family, state = s, hasCrown = false, frame = AvatarFrame.NONE)
	}

	private companion object {
		fun mapKotoPaletteToFree(p: Int): Int = when (p) {
			6 -> 1
			7 -> 5
			8 -> 2
			9 -> 4
			else -> p.coerceIn(0, 5)
		}

		fun mapSharedPaletteToFree(p: Int): Int = when (p) {
			6 -> 1
			7 -> 5
			8 -> 2
			9 -> 3
			else -> p.coerceIn(0, 5)
		}

		fun mapCompanionAccessoryToFree(a: Int): Int = when (a) {
			4 -> 3
			5 -> 1
			else -> a.coerceIn(0, 3)
		}

		fun mapFolkOutfitToFree(o: Int): Int = when (o) {
			4 -> 0
			5 -> 3
			6 -> 1
			else -> o.coerceIn(0, 3)
		}
	}
}

object AvatarCodec {

	const val MAX_LENGTH = 24

	val Default: AvatarSpec = AvatarSpec(AvatarFamily.KOTOTORO, AvatarFamily.KOTOTORO.defaultState)

	fun encode(spec: AvatarSpec): String = buildString {
		append(spec.family.prefix)
		spec.state.forEach { append(it) }
		if (spec.hasCrown) append("+c1")
		if (spec.frame != AvatarFrame.NONE) {
			append("+f")
			append(spec.frame.wireId)
		}
	}

	fun decode(raw: String?): AvatarSpec? {
		if (raw.isNullOrBlank()) return null
		val trimmed = raw.trim()
		if (trimmed.length > MAX_LENGTH) return null
		val family = AvatarFamily.entries.firstOrNull { trimmed.startsWith(it.prefix) } ?: return null
		val rest = trimmed.substring(family.prefix.length)
		val tokens = rest.split('+')
		val digits = tokens[0]
		if (digits.length != family.layerSizes.size) return null

		val state = ArrayList<Int>(digits.length)
		for (i in digits.indices) {
			val ch = digits[i]
			if (ch !in '0'..'9') return null
			val value = ch - '0'
			if (value >= family.layerSizes[i]) return null
			state.add(value)
		}

		var hasCrown = false
		var frame = AvatarFrame.NONE
		var seenFrame = false
		for (i in 1 until tokens.size) {
			val token = tokens[i]
			when {
				token == "c1" && !hasCrown && !seenFrame -> hasCrown = true
				token.length == 2 && token[0] == 'f' && !seenFrame -> {
					val id = token[1] - '0'
					if (id <= 0) return null
					frame = AvatarFrame.fromWireId(id) ?: return null
					seenFrame = true
				}
				else -> return null
			}
		}
		return AvatarSpec(family, state, hasCrown = hasCrown, frame = frame)
	}

	fun decodePreferred(avatarV2: String?, avatar: String?): AvatarSpec? =
		decode(avatarV2) ?: decode(avatar)

	/**
	 * Deterministic fallback for commenters who have not chosen a custom avatar yet (or while talking
	 * to an older server). Uses the iconic Kototoro family with varied free palettes so threads feel alive.
	 */
	fun decodeOrFallback(raw: String?, seed: String): AvatarSpec {
		decode(raw)?.let { return it }
		if (seed.isEmpty()) return Default
		val hash = seed.hashCode().let { if (it == Int.MIN_VALUE) 0 else kotlin.math.abs(it) }
		val palette = hash % 6
		val coat = (hash / 6) % 4
		val eyes = (hash / 24) % 4
		val reading = (hash / 96) % 4
		val sky = (hash / 384) % 4
		return AvatarSpec(AvatarFamily.KOTOTORO, listOf(palette, coat, eyes, reading, sky))
	}

	fun random(
		family: AvatarFamily,
		allowSupporter: Boolean = false,
		rng: Random = Random,
	): AvatarSpec {
		val state = family.layers.map { layer ->
			val bound = if (allowSupporter) {
				layer.options.size
			} else {
				layer.freeCount.coerceAtLeast(1)
			}
			rng.nextInt(bound)
		}
		return AvatarSpec(family, state)
	}
}

internal data class KotoPalette(
	val bg: Color,
	val main: Color,
	val light: Color,
	val accent: Color,
	val shade: Color,
)

internal data class SharedPalette(
	val bg: Color,
	val primary: Color,
	val shadow: Color,
	val highlight: Color,
	val accent: Color,
	val skin: Color,
)

internal val KOTO_PALETTES = listOf(
	KotoPalette(Color(0xFF222222), Color(0xFFA00080), Color(0xFFFFE5F5), Color(0xFFFF89C9), Color(0xFF602053)),
	KotoPalette(Color(0xFFFFE6C9), Color(0xFFFFAD73), Color(0xFFFFF5DD), Color(0xFFE46149), Color(0xFF804247)),
	KotoPalette(Color(0xFF272942), Color(0xFF808DE6), Color(0xFFE9EDFF), Color(0xFFFFCB74), Color(0xFF49497E)),
	KotoPalette(Color(0xFFE1EFCE), Color(0xFF90C28B), Color(0xFFFFF9D8), Color(0xFFF78C69), Color(0xFF396658)),
	KotoPalette(Color(0xFFFFE3ED), Color(0xFFEF94B0), Color(0xFFFFF1E4), Color(0xFFB54B78), Color(0xFF673952)),
	KotoPalette(Color(0xFFDAE6EF), Color(0xFF8FAABE), Color(0xFFF2FAFF), Color(0xFF49C6B1), Color(0xFF435574)),
	// Supporter palettes (indices 6..9)
	KotoPalette(Color(0xFF38263F), Color(0xFFF6BD55), Color(0xFFFFF0C4), Color(0xFF52CDB7), Color(0xFF9F5039)),
	KotoPalette(Color(0xFF241F33), Color(0xFF9484AF), Color(0xFFF4E7FF), Color(0xFFFFCF60), Color(0xFF503B65)),
	KotoPalette(Color(0xFF26365D), Color(0xFFB6CFFF), Color(0xFFEBFAFF), Color(0xFF70E2D6), Color(0xFF5366AD)),
	KotoPalette(Color(0xFFFFE6DC), Color(0xFFEC9999), Color(0xFFFFF1DB), Color(0xFF76496B), Color(0xFFA04463)),
)

internal val SHARED_PALETTES = listOf(
	SharedPalette(Color(0xFFFAD4EB), Color(0xFFB80B88), Color(0xFF800E68), Color(0xFFFFE1F0), Color(0xFF52DACE), Color(0xFFFFD2B1)),
	SharedPalette(Color(0xFFBDEADE), Color(0xFFFFBD76), Color(0xFFD87346), Color(0xFFFFF2CE), Color(0xFF268683), Color(0xFFC77F5C)),
	SharedPalette(Color(0xFFD7E9FF), Color(0xFFA993EF), Color(0xFF654EB1), Color(0xFFF2E9FF), Color(0xFFF37691), Color(0xFFFFDCBF)),
	SharedPalette(Color(0xFFFFE0B6), Color(0xFFF07368), Color(0xFFAF384E), Color(0xFFFFF1DA), Color(0xFF405485), Color(0xFF99553F)),
	SharedPalette(Color(0xFFFFE2ED), Color(0xFF66CFBA), Color(0xFF258882), Color(0xFFDFFFF1), Color(0xFFF96F69), Color(0xFFF2B58B)),
	SharedPalette(Color(0xFFB8CEFF), Color(0xFF8499C3), Color(0xFF475A87), Color(0xFFECF4FF), Color(0xFFFFB74F), Color(0xFF804D44)),
	// Supporter palettes (indices 6..9)
	SharedPalette(Color(0xFF38263F), Color(0xFFF6BD55), Color(0xFF9F5039), Color(0xFFFFF0C4), Color(0xFF52CDB7), Color(0xFFD99870)),
	SharedPalette(Color(0xFF241F33), Color(0xFF9484AF), Color(0xFF503B65), Color(0xFFF4E7FF), Color(0xFFFFCF60), Color(0xFFB97859)),
	SharedPalette(Color(0xFF26365D), Color(0xFFB6CFFF), Color(0xFF5366AD), Color(0xFFEBFAFF), Color(0xFF70E2D6), Color(0xFFFFDCBF)),
	SharedPalette(Color(0xFFFFE6DC), Color(0xFFEC9999), Color(0xFFA04463), Color(0xFFFFF1DB), Color(0xFF76496B), Color(0xFF92533E)),
)
