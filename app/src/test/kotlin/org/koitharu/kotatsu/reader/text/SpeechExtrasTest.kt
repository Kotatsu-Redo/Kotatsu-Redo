package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechExtrasTest {

	@Test
	fun `a timer with minutes ends that long after it began`() {
		val state = SleepTimer.start(SleepOption.MINUTES_30, nowMs = 1_000L)!!
		assertEquals(1_000L + 30 * 60_000L, state.deadlineMs)
		assertFalse(SleepTimer.hasEnded(state, 1_000L + 30 * 60_000L - 1))
		assertTrue(SleepTimer.hasEnded(state, 1_000L + 30 * 60_000L))
		assertEquals(60_000L, SleepTimer.remainingMs(state, 1_000L + 29 * 60_000L))
		assertEquals(0L, SleepTimer.remainingMs(state, 99_999_999L))
	}

	@Test
	fun `off is no timer`() {
		assertNull(SleepTimer.start(SleepOption.OFF, 5L))
	}

	@Test
	fun `the end of the chapter has no clock`() {
		val state = SleepTimer.start(SleepOption.END_OF_CHAPTER, 5L)!!
		assertNull(SleepTimer.remainingMs(state, 10L))
		assertFalse(SleepTimer.hasEnded(state, Long.MAX_VALUE))
	}

	@Test
	fun `the choices are the ones that were asked for`() {
		assertEquals(
			listOf(0, 15, 30, 45, 60, 0),
			SleepOption.entries.map { it.minutes },
		)
	}

	@Test
	fun `the time left is shown as minutes and seconds, a started second counting whole`() {
		assertEquals("0:01", SleepTimer.format(1))
		assertEquals("0:59", SleepTimer.format(59_000))
		assertEquals("12:05", SleepTimer.format(12 * 60_000L + 5_000L))
		assertEquals("1:00:00", SleepTimer.format(3_600_000L))
		assertEquals("0:00", SleepTimer.format(-5))
	}

	private val voices = listOf(
		VoiceChoice("en-gb-x-rjs-local", "en-GB", needsNetwork = false, quality = 400),
		VoiceChoice("en-us-x-sfg-network", "en-US", needsNetwork = true, quality = 500),
		VoiceChoice("en-us-x-iom-local", "en-US", needsNetwork = false, quality = 300),
		VoiceChoice("en-us-x-tpd-local", "en-US", needsNetwork = false, quality = 400),
		VoiceChoice("ja-jp-x-htm-local", "ja-JP", needsNetwork = false, quality = 400),
		VoiceChoice("fr-fr-x-vlf-local", "fr_FR", needsNetwork = false, quality = 400),
	)

	@Test
	fun `only the voices of the language are offered`() {
		val names = SpeechVoices.forLanguage(voices, "ja").map { it.name }
		assertEquals(listOf("ja-jp-x-htm-local"), names)
		assertEquals(listOf("fr-fr-x-vlf-local"), SpeechVoices.forLanguage(voices, "fr").map { it.name })
		assertTrue(SpeechVoices.forLanguage(voices, "de").isEmpty())
		assertTrue(SpeechVoices.forLanguage(voices, null).isEmpty())
	}

	@Test
	fun `voices of the exact country come first, then offline ones, then the better ones`() {
		val names = SpeechVoices.forLanguage(voices, "en-US").map { it.name }
		assertEquals(
			listOf("en-us-x-tpd-local", "en-us-x-iom-local", "en-us-x-sfg-network", "en-gb-x-rjs-local"),
			names,
		)
	}

	@Test
	fun `a language is remembered whatever its country`() {
		assertEquals("en", SpeechVoices.languageKey("en-GB"))
		assertEquals("en", SpeechVoices.languageKey("EN_us"))
		assertEquals("", SpeechVoices.languageKey(null))
		assertEquals("", SpeechVoices.languageKey("  "))
	}

	@Test
	fun `a saved voice that is gone leaves the default`() {
		val candidates = SpeechVoices.forLanguage(voices, "en-US")
		assertEquals("en-us-x-iom-local", SpeechVoices.pick("en-us-x-iom-local", candidates)?.name)
		assertNull(SpeechVoices.pick("en-us-x-gone", candidates))
		assertNull(SpeechVoices.pick(null, candidates))
		assertNull(SpeechVoices.pick("", candidates))
		// A voice of another language is not a candidate
		assertNull(SpeechVoices.pick("ja-jp-x-htm-local", candidates))
	}
}
