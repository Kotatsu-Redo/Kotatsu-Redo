package org.koitharu.kotatsu.reader.text

import java.util.Locale

/** How long reading aloud (or autoscroll) goes on before it stops by itself. */
enum class SleepOption(val minutes: Int) {
	OFF(0),
	MINUTES_15(15),
	MINUTES_30(30),
	MINUTES_45(45),
	MINUTES_60(60),

	/** Until the chapter that is being read has been read to its end; there is no clock for it. */
	END_OF_CHAPTER(0),
}

/** A running sleep timer: the option that was chosen and, for one with a clock, the moment it ends. */
data class SleepTimerState(val option: SleepOption, val deadlineMs: Long)

/** The sums of the sleep timer, on a clock the caller reads. Pure, so that it can be tested on the JVM. */
object SleepTimer {

	/** The timer for [option] started at [nowMs]; null for [SleepOption.OFF]. */
	fun start(option: SleepOption, nowMs: Long): SleepTimerState? = when (option) {
		SleepOption.OFF -> null
		SleepOption.END_OF_CHAPTER -> SleepTimerState(option, 0L)
		else -> SleepTimerState(option, nowMs + option.minutes * 60_000L)
	}

	/** Milliseconds left, or null for the timer that ends with the chapter. */
	fun remainingMs(state: SleepTimerState, nowMs: Long): Long? =
		if (state.option == SleepOption.END_OF_CHAPTER) null else (state.deadlineMs - nowMs).coerceAtLeast(0L)

	fun hasEnded(state: SleepTimerState, nowMs: Long): Boolean =
		state.option != SleepOption.END_OF_CHAPTER && nowMs >= state.deadlineMs

	/** `12:05` for a bit over twelve minutes, `1:02:03` from an hour on; a started second counts as a whole one. */
	fun format(remainingMs: Long): String {
		val seconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
		val h = seconds / 3600
		val m = seconds % 3600 / 60
		val s = seconds % 60
		return if (h > 0) {
			String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
		} else {
			String.format(Locale.ROOT, "%d:%02d", m, s)
		}
	}
}

/** What the voice list needs to know of one voice of the speech engine. */
data class VoiceChoice(
	val name: String,
	/** The voice's language as a tag, `en-US`. */
	val languageTag: String,
	val needsNetwork: Boolean,
	/** The engine's own grade of it, higher is better; see `Voice.getQuality`. */
	val quality: Int,
)

/** Which voices to offer for a book, and which one to use. Pure, so that it can be tested on the JVM. */
object SpeechVoices {

	/** What a choice is remembered under: the language alone, so that `en-GB` and `en-US` share it. Empty when unknown. */
	fun languageKey(tag: String?): String = TextLanguages.primary(tag).orEmpty()

	/**
	 * The voices that speak [languageTag]'s language. The ones that fit the whole tag (the country too) come first, then
	 * the ones that work without the network, then the better ones, then by name, so that the list is steady.
	 */
	fun forLanguage(all: List<VoiceChoice>, languageTag: String?): List<VoiceChoice> {
		val key = languageKey(languageTag)
		if (key.isEmpty()) {
			return emptyList()
		}
		val wanted = languageTag.orEmpty().replace('_', '-').lowercase(Locale.ROOT)
		return all.filter { languageKey(it.languageTag) == key }
			.sortedWith(
				compareBy<VoiceChoice> { if (it.languageTag.replace('_', '-').lowercase(Locale.ROOT) == wanted) 0 else 1 }
					.thenBy { if (it.needsNetwork) 1 else 0 }
					.thenByDescending { it.quality }
					.thenBy { it.name },
			)
	}

	/** The remembered voice if the engine still has it among [candidates]; null means to use the engine's default. */
	fun pick(saved: String?, candidates: List<VoiceChoice>): VoiceChoice? {
		if (saved.isNullOrEmpty()) {
			return null
		}
		return candidates.firstOrNull { it.name == saved }
	}

	/**
	 * Picks the highest-quality voice from an already-ranked [candidates] list (from [forLanguage]),
	 * preferring local high/very-high quality neural voices over low-quality defaults.
	 */
	fun best(candidates: List<VoiceChoice>): VoiceChoice? = candidates.firstOrNull()
}
