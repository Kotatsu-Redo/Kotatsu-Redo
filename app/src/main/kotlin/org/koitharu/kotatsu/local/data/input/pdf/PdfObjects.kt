package org.koitharu.kotatsu.local.data.input.pdf

/** Something in the file that this reader does not handle, or that is broken. The outline is then left out. */
open class PdfFormatException(message: String) : Exception(message)

/** A limit was hit: more of the file would not help, so nothing that retries with a bigger window should retry. */
class PdfLimitException(message: String) : PdfFormatException(message)

/** An indirect reference: `12 0 R`. */
data class PdfRef(val num: Int, val gen: Int)

/** A name such as `/Type`, without the slash and with its `#xx` escapes resolved. */
data class PdfName(val value: String)

/** A string as the bytes the file holds; see [PdfText] for turning it into text. */
class PdfString(val bytes: ByteArray)

class PdfDict(val entries: Map<String, Any?>) {

	operator fun get(key: String): Any? = entries[key]

	fun name(key: String): String? = (entries[key] as? PdfName)?.value
}

/** A stream: its dictionary and its bytes as they are in the file, before any filter is undone. */
class PdfStream(val dict: PdfDict, val data: ByteArray)

/** What is left of the file after a token that is none of the above, such as `endobj`. */
private class PdfKeyword(val text: String)

/**
 * Reads PDF objects out of [buf], starting wherever [pos] is put. Written to be strict about the limits and lenient about
 * the rest: anything it does not understand throws [PdfFormatException], and a read past the end of the buffer throws
 * [PdfEndOfData], so that a caller who only gave it a window of a file can try again with a longer one.
 */
class PdfLexer(private val buf: ByteArray, var pos: Int = 0) {

	class PdfEndOfData : Exception("End of data")

	fun skipWhitespace() {
		while (pos < buf.size) {
			val c = buf[pos].toInt() and 0xFF
			if (isWhitespace(c)) {
				pos++
			} else if (c == '%'.code) {
				while (pos < buf.size && buf[pos] != '\n'.code.toByte() && buf[pos] != '\r'.code.toByte()) pos++
			} else {
				break
			}
		}
	}

	/** The next token as text when it is a plain word (`obj`, `stream`, `R`, a number), without moving if it is not. */
	fun peekKeyword(): String? {
		skipWhitespace()
		val start = pos
		var end = start
		while (end < buf.size && isRegular(buf[end].toInt() and 0xFF)) end++
		return if (end > start) String(buf, start, end - start, Charsets.ISO_8859_1) else null
	}

	fun readKeyword(): String? {
		val word = peekKeyword() ?: return null
		pos += word.length
		return word
	}

	/** An integer, or null (without moving) if what comes next is not one. */
	fun readInt(): Long? {
		val save = pos
		val word = readKeyword()
		val value = word?.let { parseInt(it) }
		if (value == null) pos = save
		return value
	}

	/** The next object. [depth] bounds how deep arrays and dictionaries may nest. */
	fun readObject(depth: Int = 0): Any? {
		if (depth > MAX_DEPTH) throw PdfFormatException("Nesting too deep")
		val value = readValue(depth)
		if (value is PdfKeyword) throw PdfFormatException("Unexpected ${value.text}")
		return value
	}

	private fun readValue(depth: Int): Any? {
		skipWhitespace()
		if (pos >= buf.size) throw PdfEndOfData()
		val c = buf[pos].toInt() and 0xFF
		return when {
			c == '<'.code && peekByte(1) == '<'.code -> {
				pos += 2
				readDictBody(depth)
			}

			c == '<'.code -> readHexString()
			c == '('.code -> readLiteralString()
			c == '['.code -> {
				pos++
				readArrayBody(depth)
			}

			c == '/'.code -> readName()
			c == ']'.code || c == '>'.code || c == ')'.code || c == '{'.code || c == '}'.code ->
				throw PdfFormatException("Unexpected delimiter")

			else -> readWord()
		}
	}

	private fun readDictBody(depth: Int): PdfDict {
		val map = LinkedHashMap<String, Any?>()
		while (true) {
			skipWhitespace()
			if (pos >= buf.size) throw PdfEndOfData()
			if (buf[pos] == '>'.code.toByte()) {
				if (peekByte(1) == -1) throw PdfEndOfData()
				if (peekByte(1) != '>'.code) throw PdfFormatException("Bad dictionary end")
				pos += 2
				return PdfDict(map)
			}
			if (buf[pos] != '/'.code.toByte()) throw PdfFormatException("Dictionary key is not a name")
			val key = readName().value
			val value = readObject(depth + 1)
			if (map.size >= MAX_ENTRIES) throw PdfFormatException("Dictionary too big")
			map[key] = value
		}
	}

	private fun readArrayBody(depth: Int): List<Any?> {
		val list = ArrayList<Any?>()
		while (true) {
			skipWhitespace()
			if (pos >= buf.size) throw PdfEndOfData()
			if (buf[pos] == ']'.code.toByte()) {
				pos++
				return list
			}
			if (list.size >= MAX_ENTRIES) throw PdfFormatException("Array too big")
			list.add(readObject(depth + 1))
		}
	}

	private fun readName(): PdfName {
		pos++ // the slash
		val out = StringBuilder()
		while (pos < buf.size) {
			val c = buf[pos].toInt() and 0xFF
			if (!isRegular(c)) break
			if (c == '#'.code && pos + 2 < buf.size && hexValue(buf[pos + 1]) >= 0 && hexValue(buf[pos + 2]) >= 0) {
				out.append(((hexValue(buf[pos + 1]) shl 4) or hexValue(buf[pos + 2])).toChar())
				pos += 3
			} else {
				out.append(c.toChar())
				pos++
			}
		}
		if (pos >= buf.size) throw PdfEndOfData()
		return PdfName(out.toString())
	}

	private fun readHexString(): PdfString {
		pos++ // the bracket
		val out = java.io.ByteArrayOutputStream()
		var high = -1
		while (true) {
			if (pos >= buf.size) throw PdfEndOfData()
			val c = buf[pos++]
			if (c == '>'.code.toByte()) break
			val v = hexValue(c)
			if (v < 0) {
				if (isWhitespace(c.toInt() and 0xFF)) continue
				throw PdfFormatException("Bad hex string")
			}
			if (high < 0) {
				high = v
			} else {
				out.write((high shl 4) or v)
				high = -1
			}
		}
		if (high >= 0) out.write(high shl 4)
		return PdfString(out.toByteArray())
	}

	private fun readLiteralString(): PdfString {
		pos++ // the parenthesis
		val out = java.io.ByteArrayOutputStream()
		var level = 1
		while (true) {
			if (pos >= buf.size) throw PdfEndOfData()
			val c = buf[pos++].toInt() and 0xFF
			when (c) {
				'('.code -> {
					level++
					out.write(c)
				}

				')'.code -> {
					level--
					if (level == 0) return PdfString(out.toByteArray())
					out.write(c)
				}

				'\\'.code -> {
					if (pos >= buf.size) throw PdfEndOfData()
					val e = buf[pos++].toInt() and 0xFF
					when (e) {
						'n'.code -> out.write('\n'.code)
						'r'.code -> out.write('\r'.code)
						't'.code -> out.write('\t'.code)
						'b'.code -> out.write(8)
						'f'.code -> out.write(12)
						'\r'.code -> {
							// A line break after the backslash is a continuation, whichever way it is written
							if (pos < buf.size && buf[pos] == '\n'.code.toByte()) pos++
						}

						'\n'.code -> Unit
						in '0'.code..'7'.code -> {
							var value = e - '0'.code
							var digits = 1
							while (digits < 3 && pos < buf.size && buf[pos] in '0'.code.toByte()..'7'.code.toByte()) {
								value = value * 8 + (buf[pos++] - '0'.code.toByte())
								digits++
							}
							out.write(value and 0xFF)
						}

						else -> out.write(e) // also `\(`, `\)` and `\\`
					}
				}

				'\r'.code -> {
					// A line break inside a string is one newline however it is written
					if (pos < buf.size && buf[pos] == '\n'.code.toByte()) pos++
					out.write('\n'.code)
				}

				else -> out.write(c)
			}
		}
	}

	/** A number, a reference (`12 0 R`), a keyword of the object syntax, or a word that belongs to the file structure. */
	private fun readWord(): Any? {
		val word = readKeyword() ?: throw PdfFormatException("Unexpected byte")
		when (word) {
			"true" -> return true
			"false" -> return false
			"null" -> return null
		}
		val int = parseInt(word)
		if (int != null) {
			if (int >= 0) {
				// `12 0 R`: only if both of the next two words complete it
				val save = pos
				val gen = readInt()
				if (gen != null && gen >= 0 && readKeyword() == "R") {
					if (int > Int.MAX_VALUE || gen > Int.MAX_VALUE) throw PdfFormatException("Reference out of range")
					return PdfRef(int.toInt(), gen.toInt())
				}
				pos = save
			}
			return int
		}
		parseReal(word)?.let { return it }
		return PdfKeyword(word)
	}

	/** After a dictionary: whether the object goes on with the `stream` keyword, leaving [pos] at the first byte of data. */
	fun skipToStreamData(): Boolean {
		val save = pos
		skipWhitespace()
		if (!startsWith("stream")) {
			pos = save
			return false
		}
		pos += "stream".length
		if (pos < buf.size && buf[pos] == '\r'.code.toByte()) pos++
		if (pos < buf.size && buf[pos] == '\n'.code.toByte()) pos++
		return true
	}

	private fun startsWith(word: String): Boolean {
		if (pos + word.length > buf.size) return false
		for (i in word.indices) if (buf[pos + i] != word[i].code.toByte()) return false
		return true
	}

	private fun peekByte(offset: Int): Int = if (pos + offset < buf.size) buf[pos + offset].toInt() and 0xFF else -1

	companion object {

		const val MAX_DEPTH = 48
		const val MAX_ENTRIES = 1_000_000

		fun isWhitespace(c: Int) = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32

		private fun isDelimiter(c: Int) = when (c.toChar()) {
			'(', ')', '<', '>', '[', ']', '{', '}', '/', '%' -> true
			else -> false
		}

		fun isRegular(c: Int) = !isWhitespace(c) && !isDelimiter(c)

		fun hexValue(b: Byte): Int = when (val c = b.toInt() and 0xFF) {
			in '0'.code..'9'.code -> c - '0'.code
			in 'a'.code..'f'.code -> c - 'a'.code + 10
			in 'A'.code..'F'.code -> c - 'A'.code + 10
			else -> -1
		}

		private fun parseInt(word: String): Long? {
			if (word.isEmpty() || word.length > 18) return null
			var i = 0
			if (word[0] == '+' || word[0] == '-') i++
			if (i == word.length) return null
			for (j in i until word.length) if (word[j] !in '0'..'9') return null
			return word.toLongOrNull()
		}

		private fun parseReal(word: String): Double? {
			var digits = 0
			for ((i, c) in word.withIndex()) {
				when {
					c in '0'..'9' -> digits++
					c == '.' -> Unit
					(c == '+' || c == '-') && i == 0 -> Unit
					else -> return null
				}
			}
			return if (digits > 0) word.toDoubleOrNull() else null
		}
	}
}
