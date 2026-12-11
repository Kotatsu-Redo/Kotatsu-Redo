package org.koitharu.kotatsu.scrobbling.comick.data

/**
 * Pure Kotlin base64url codec mapping ComicK's 8-character HID strings deterministically
 * to/from 48-bit [Long] IDs stored in Room's `scrobblings.target_id`.
 */
internal object ComickHid {

	private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
	private val DECODE_TABLE = IntArray(128) { -1 }.apply {
		for (i in ALPHABET.indices) {
			this[ALPHABET[i].code] = i
		}
		// Accept standard base64 '+'/'/' too just in case
		this['+'.code] = 62
		this['/'.code] = 63
	}

	fun decodeToLong(hid: String): Long {
		require(hid.length == 8) { "ComicK HID must be 8 characters, got ${hid.length}: $hid" }
		var result = 0L
		for (ch in hid) {
			val code = ch.code
			val v = if (code in DECODE_TABLE.indices) DECODE_TABLE[code] else -1
			require(v >= 0) { "Invalid base64url character '$ch' in ComicK HID: $hid" }
			result = (result shl 6) or v.toLong()
		}
		return result
	}

	fun encodeFromLong(id: Long): String {
		require(id in 0L until (1L shl 48)) { "ComicK ID out of 48-bit range: $id" }
		val chars = CharArray(8)
		var value = id
		for (i in 7 downTo 0) {
			chars[i] = ALPHABET[(value and 0x3FL).toInt()]
			value = value ushr 6
		}
		return String(chars)
	}
}
