package org.koitharu.kotatsu.local.data.importer.txt

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Turns the bytes of a text file into text. Text files carry no label for their encoding, so it is worked out in order
 * of how sure each way is: a byte order mark, then UTF-8 (which almost never decodes by accident), then whatever the
 * platform's detector guesses, then windows-1252, which accepts every byte.
 */
object TextDecoding {

	private val WINDOWS_1252 = Charset.forName("windows-1252")

	/** How much of the file the detector looks at: more costs time and rarely changes the guess. */
	private const val DETECTION_SAMPLE_SIZE = 256 * 1024

	/**
	 * @param detect a best guess for files that are neither marked nor UTF-8, null if it has none. It is a parameter
	 * because the detector only exists on Android and tests run without it.
	 */
	fun decode(bytes: ByteArray, detect: (ByteArray) -> Charset? = { null }): String {
		val text = decodeImpl(bytes, detect)
		return text.removePrefix("﻿")
	}

	private fun decodeImpl(bytes: ByteArray, detect: (ByteArray) -> Charset?): String {
		bomCharset(bytes)?.let { (charset, bomSize) ->
			return String(bytes, bomSize, bytes.size - bomSize, charset)
		}
		decodeStrict(bytes, Charsets.UTF_8)?.let { return it }
		val sample = if (bytes.size > DETECTION_SAMPLE_SIZE) bytes.copyOf(DETECTION_SAMPLE_SIZE) else bytes
		val guessed = runCatching { detect(sample) }.getOrNull()
		if (guessed != null) {
			// A guess may not be able to decode the whole file; it is then no better than the fallback
			decodeStrict(bytes, guessed)?.let { return it }
		}
		return String(bytes, WINDOWS_1252)
	}

	private fun bomCharset(bytes: ByteArray): Pair<Charset, Int>? = when {
		bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
			Charsets.UTF_8 to 3

		bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
		bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
		else -> null
	}

	private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
		charset.newDecoder()
			.onMalformedInput(CodingErrorAction.REPORT)
			.onUnmappableCharacter(CodingErrorAction.REPORT)
			.decode(ByteBuffer.wrap(bytes))
			.toString()
	} catch (e: CharacterCodingException) {
		null
	}
}
