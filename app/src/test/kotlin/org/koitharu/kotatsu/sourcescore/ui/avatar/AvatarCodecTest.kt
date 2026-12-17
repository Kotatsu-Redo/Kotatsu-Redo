package org.koitharu.kotatsu.sourcescore.ui.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarCodecTest {

	@Test
	fun `all family presets, supporter presets, crowns, and frames round-trip cleanly`() {
		for (family in AvatarFamily.entries) {
			assertTrue(family.presets.isNotEmpty())
			for (preset in family.presets + family.supporterPresets) {
				for (crown in listOf(false, true)) {
					for (frame in AvatarFrame.entries) {
						val spec = AvatarSpec(family, preset.state, hasCrown = crown, frame = frame)
						val encoded = AvatarCodec.encode(spec)
						val decoded = AvatarCodec.decode(encoded)
						assertEquals("round-trip failed for $encoded", spec, decoded)
					}
				}
			}
		}
	}

	@Test
	fun `family sizes match server allowlist bounds`() {
		assertEquals(listOf(10, 4, 4, 4, 5), AvatarFamily.KOTOTORO.layerSizes)
		assertEquals(listOf(10, 4, 4, 4, 4, 4, 6), AvatarFamily.GEOMETRIC_CAT.layerSizes)
		assertEquals(listOf(10, 5, 4, 5, 4, 5, 7), AvatarFamily.FANTASY_FOLK.layerSizes)
		assertEquals(listOf(10, 4, 4, 4, 6), AvatarFamily.FANTASY_CREATURES.layerSizes)
	}

	@Test
	fun `supporter requirements and free fallback mapping match server rules`() {
		val freeKoto = AvatarCodec.decode("koto1:00000")!!
		assertFalse(freeKoto.requiresSupporter)
		assertEquals(freeKoto, freeKoto.toFreeEquivalent())

		val royalKoto = AvatarCodec.decode("koto1:70034+c1+f2")!!
		assertTrue(royalKoto.requiresSupporter)
		assertEquals("koto1:50031", royalKoto.toFreeEquivalent().encode())
		assertFalse(royalKoto.toFreeEquivalent().requiresSupporter)
	}

	@Test
	fun `decodePreferred prefers avatarV2 and falls back to legacy avatar`() {
		val preferred = AvatarCodec.decodePreferred("koto1:70034+c1+f2", "koto1:50031")
		assertEquals("koto1:70034+c1+f2", preferred?.encode())

		val legacyOnly = AvatarCodec.decodePreferred(null, "koto1:00000")
		assertEquals("koto1:00000", legacyOnly?.encode())
	}

	@Test
	fun `removed heritages, species, removed perks, bad suffixes, and invalid codes are rejected`() {
		listOf(
			null,
			"",
			"   ",
			"koto1:00040",      // Crowned Spellbook removed
			"koto1:00005",      // back crown removed
			"koto1:0000",
			"koto1:00000+f0",
			"koto1:00000+f4",   // only f1..f3
			"koto1:00000+f1+c1", // wrong token order
			"koto1:00000+c1+c1",
			"koto1:00000+f1+f2",
			"gcat1:000000",
			"gcat1:0000006",
			"gfolk1:0500000",   // Oni removed
			"gfant1:04000",     // Dragon & Slime removed
			"gfant1:00006",
			"folio1:00000",     // Folio removed
			"relay1:00000",     // Page Relays removed
			"nook1:00000",      // Reading Nooks removed
			"gmanga1:00000",
			"https://example.com/avatar.png",
		).forEach { bad ->
			assertNull("expected $bad to fail decoding", AvatarCodec.decode(bad))
		}
	}

	@Test
	fun `fallback is deterministic per author seed and stays free`() {
		val first = AvatarCodec.decodeOrFallback(null, "reader#4f2a")
		val second = AvatarCodec.decodeOrFallback(null, "reader#4f2a")
		assertEquals(first, second)
		assertEquals(AvatarFamily.KOTOTORO, first.family)
		assertFalse(first.requiresSupporter)
		assertNotNull(AvatarCodec.decode(first.encode()))
	}
}
