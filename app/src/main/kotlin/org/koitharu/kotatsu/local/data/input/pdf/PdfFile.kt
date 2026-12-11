package org.koitharu.kotatsu.local.data.input.pdf

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Where the bytes of a PDF come from: a file that is not read whole, or an array in a test. */
interface PdfBytes : Closeable {

	val length: Long

	/** Up to [count] bytes from [offset]; fewer at the end of the data, none past it. */
	fun read(offset: Long, count: Int): ByteArray

	override fun close() = Unit

	class OfArray(private val array: ByteArray) : PdfBytes {

		override val length: Long get() = array.size.toLong()

		override fun read(offset: Long, count: Int): ByteArray {
			if (offset < 0 || offset >= array.size) return ByteArray(0)
			val end = minOf(array.size.toLong(), offset + count).toInt()
			return array.copyOfRange(offset.toInt(), end)
		}
	}

	class OfFile(file: File) : PdfBytes {

		private val raf = RandomAccessFile(file, "r")

		override val length: Long = raf.length()

		override fun read(offset: Long, count: Int): ByteArray {
			if (offset < 0 || offset >= length || count <= 0) return ByteArray(0)
			val size = minOf(length - offset, count.toLong()).toInt()
			val out = ByteArray(size)
			raf.seek(offset)
			raf.readFully(out)
			return out
		}

		override fun close() = raf.close()
	}
}

/**
 * The structure of a PDF as far as reading its outline needs: the cross-reference data (classic tables and streams, with
 * their `/Prev` chains) and the objects it points to, including those packed in object streams.
 *
 * Nothing here is allowed to take long or to take much: [deadline] is checked on every object, the number of objects read
 * is capped, and so is the size of anything that is decompressed. Anything else the format allows and this does not
 * (encryption, other filters, a damaged table) throws [PdfFormatException], and the caller goes without an outline.
 */
class PdfFile(private val bytes: PdfBytes, private val deadline: Long) {

	private sealed interface Entry {
		class InFile(val offset: Long) : Entry
		class InStream(val stream: Int, val index: Int) : Entry
	}

	private class Packed(val objects: Map<Int, Any?>)

	private val entries = HashMap<Int, Entry>()
	private val cache = HashMap<Int, Any?>()
	private val packedCache = object : LinkedHashMap<Int, Packed>(8, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Packed>?) = size > MAX_PACKED_CACHED
	}
	private var cachedBytes = 0L
	private val loading = HashSet<Int>()
	private var loaded = 0

	/** The trailer entries that count: from the newest update, then whatever only older ones say. */
	lateinit var trailer: PdfDict
		private set

	init {
		readCrossReferences()
		if (trailer["Encrypt"] != null) throw PdfFormatException("Encrypted")
	}

	/** Follows a reference to what it names; anything else is returned as it is. */
	fun resolve(value: Any?): Any? {
		var current = value
		var hops = 0
		while (current is PdfRef) {
			if (++hops > MAX_HOPS) throw PdfFormatException("Reference loop")
			current = load(current.num)
		}
		return current
	}

	fun dict(value: Any?): PdfDict? = when (val r = resolve(value)) {
		is PdfDict -> r
		is PdfStream -> r.dict
		else -> null
	}

	@Suppress("UNCHECKED_CAST")
	fun array(value: Any?): List<Any?>? = resolve(value) as? List<Any?>

	fun checkTime() {
		if (System.nanoTime() > deadline) throw PdfFormatException("Out of time")
	}

	private fun load(num: Int): Any? {
		checkTime()
		if (cache.containsKey(num)) return cache[num]
		// Not remembered: the table may still be being read, and a later section can add it
		val entry = entries[num] ?: return null
		if (++loaded > MAX_OBJECTS) throw PdfFormatException("Too many objects")
		// An object that needs itself to be read, such as a stream whose length is the stream
		if (!loading.add(num)) throw PdfFormatException("Object refers to itself")
		val value = try {
			when (entry) {
				is Entry.InFile -> if (entry.offset < 0) null else readIndirect(entry.offset, num)
				is Entry.InStream -> readPacked(entry, num)
			}
		} finally {
			loading.remove(num)
		}
		// Streams are what is big: past the budget they are read again when asked for, instead of being kept
		val size = (value as? PdfStream)?.data?.size?.toLong() ?: 0L
		if (cachedBytes + size <= MAX_CACHED_BYTES) {
			cachedBytes += size
			cache[num] = value
		}
		return value
	}

	// --- the objects in the file ---------------------------------------------------------------------------------

	/** `num gen obj ... endobj` at [offset], as the object, or a [PdfStream] when it has one. */
	private fun readIndirect(offset: Long, expected: Int?): Any? {
		var window = FIRST_WINDOW
		while (true) {
			val data = bytes.read(offset, window)
			if (data.isEmpty()) throw PdfFormatException("Object past the end")
			try {
				val lexer = PdfLexer(data)
				val num = lexer.readInt() ?: throw PdfFormatException("No object header")
				lexer.readInt() ?: throw PdfFormatException("No object header")
				if (lexer.readKeyword() != "obj") throw PdfFormatException("No object header")
				if (expected != null && num != expected.toLong()) throw PdfFormatException("Wrong object")
				val value = lexer.readObject()
				if (value is PdfDict && lexer.skipToStreamData()) {
					return PdfStream(value, readStreamData(value, offset + lexer.pos, data, lexer.pos))
				}
				return value
			} catch (e: PdfLexer.PdfEndOfData) {
				// Only the window was short: ask for more of the file, up to a limit
				if (data.size < window || window >= MAX_WINDOW) throw PdfFormatException("Truncated object")
				window = minOf(window * 4, MAX_WINDOW)
			}
		}
	}

	private fun readStreamData(dict: PdfDict, start: Long, window: ByteArray, startInWindow: Int): ByteArray {
		val declared = (resolve(dict["Length"]) as? Long) ?: -1L
		if (declared in 0..MAX_STREAM_BYTES && start + declared <= bytes.length) {
			val data = if (startInWindow + declared <= window.size) {
				window.copyOfRange(startInWindow, startInWindow + declared.toInt())
			} else {
				bytes.read(start, declared.toInt())
			}
			// A length that is right is followed by `endstream`
			val after = if (startInWindow + declared + ENDSTREAM.size + 4 <= window.size) {
				window.copyOfRange(startInWindow + declared.toInt(), startInWindow + declared.toInt() + ENDSTREAM.size + 4)
			} else {
				bytes.read(start + declared, ENDSTREAM.size + 4)
			}
			if (indexOf(after, ENDSTREAM, 0) in 0..4) return data
		}
		// A length that is missing or wrong: look for where the data ends
		val rest = bytes.read(start, minOf(bytes.length - start, MAX_STREAM_BYTES + ENDSTREAM.size).toInt())
		val end = indexOf(rest, ENDSTREAM, 0)
		if (end < 0) throw PdfFormatException("Stream without an end")
		var cut = end
		if (cut > 0 && rest[cut - 1] == '\n'.code.toByte()) cut--
		if (cut > 0 && rest[cut - 1] == '\r'.code.toByte()) cut--
		return rest.copyOfRange(0, cut)
	}

	// --- object streams ------------------------------------------------------------------------------------------

	private fun readPacked(entry: Entry.InStream, num: Int): Any? {
		val packed = packedCache[entry.stream] ?: parsePacked(entry.stream).also { packedCache[entry.stream] = it }
		return packed.objects[num]
	}

	private fun parsePacked(streamNum: Int): Packed {
		if (entries[streamNum] !is Entry.InFile) throw PdfFormatException("Object stream inside an object stream")
		val stream = load(streamNum) as? PdfStream ?: throw PdfFormatException("Not an object stream")
		if (stream.dict.name("Type") != "ObjStm") throw PdfFormatException("Not an object stream")
		val count = (resolve(stream.dict["N"]) as? Long)?.toInt() ?: throw PdfFormatException("No /N")
		val first = (resolve(stream.dict["First"]) as? Long)?.toInt() ?: throw PdfFormatException("No /First")
		if (count < 0 || count > MAX_PACKED_OBJECTS || first < 0) throw PdfFormatException("Bad object stream")
		val data = decode(stream)
		val header = PdfLexer(data)
		val numbers = IntArray(count)
		val offsets = IntArray(count)
		for (i in 0 until count) {
			numbers[i] = header.readInt()?.toInt() ?: throw PdfFormatException("Bad object stream header")
			offsets[i] = header.readInt()?.toInt() ?: throw PdfFormatException("Bad object stream header")
		}
		val objects = HashMap<Int, Any?>(count * 2)
		for (i in 0 until count) {
			checkTime()
			val start = first + offsets[i]
			if (start < 0 || start >= data.size) continue
			// An object that cannot be read is left out, so that one bad object does not take the rest with it
			val value = try {
				PdfLexer(data, start).readObject()
			} catch (e: PdfFormatException) {
				continue
			} catch (e: PdfLexer.PdfEndOfData) {
				continue
			}
			// Only what the table says is in this stream counts: an older update may have moved the object since
			val entry = entries[numbers[i]]
			if (entry is Entry.InStream && entry.stream == streamNum) if (!objects.containsKey(numbers[i])) objects[numbers[i]] = value
		}
		return Packed(objects)
	}

	// --- cross-reference data ------------------------------------------------------------------------------------

	private fun readCrossReferences() {
		val tail = bytes.read(maxOf(0L, bytes.length - TAIL), TAIL.toInt())
		val at = lastIndexOf(tail, STARTXREF)
		if (at < 0) throw PdfFormatException("No startxref")
		val lexer = PdfLexer(tail, at + STARTXREF.size)
		var offset = lexer.readInt() ?: throw PdfFormatException("No xref offset")
		val seen = HashSet<Long>()
		var merged: MutableMap<String, Any?>? = null
		var chain = 0
		while (true) {
			if (!seen.add(offset) || ++chain > MAX_CHAIN) throw PdfFormatException("Cross-reference loop")
			checkTime()
			if (offset < 0 || offset >= bytes.length) throw PdfFormatException("Bad xref offset")
			val section = readSection(offset)
			if (merged == null) merged = LinkedHashMap()
			for ((k, v) in section.entries) if (!merged.containsKey(k)) merged[k] = v
			val prev = section["Prev"] as? Long ?: break
			offset = prev
		}
		trailer = PdfDict(merged ?: throw PdfFormatException("No trailer"))
		if (trailer["Root"] == null) throw PdfFormatException("No /Root")
	}

	/** One section of the table, from a classic table or a stream; returns its trailer dictionary. */
	private fun readSection(offset: Long): PdfDict {
		val head = bytes.read(offset, 32)
		val probe = PdfLexer(head)
		return if (probe.peekKeyword() == "xref") {
			readTable(offset)
		} else {
			readXrefStream(offset)
		}
	}

	private fun readTable(offset: Long): PdfDict {
		var window = FIRST_WINDOW * 4
		while (true) {
			val data = bytes.read(offset, window)
			try {
				val lexer = PdfLexer(data)
				if (lexer.readKeyword() != "xref") throw PdfFormatException("No xref")
				while (true) {
					lexer.skipWhitespace()
					if (lexer.peekKeyword() == "trailer") break
					val start = lexer.readInt() ?: throw PdfFormatException("Bad xref subsection")
					val count = lexer.readInt() ?: throw PdfFormatException("Bad xref subsection")
					if (count < 0 || count > MAX_OBJECT_NUMBER || start < 0) throw PdfFormatException("Bad xref subsection")
					// A declared count that cannot fit is refused before any entry is read
					if (count.toLong() + entries.size > MAX_ENTRIES) throw PdfLimitException("Too many xref entries")
					for (i in 0 until count) {
						if ((i and TIME_CHECK_MASK.toLong()) == 0L) checkTime()
						val off = lexer.readInt() ?: throw PdfFormatException("Bad xref entry")
						lexer.readInt() ?: throw PdfFormatException("Bad xref entry")
						val kind = lexer.readKeyword() ?: throw PdfFormatException("Bad xref entry")
						if (kind == "n" && off > 0) {
							putFirst((start + i).toInt(), Entry.InFile(off))
						} else if (kind == "f") {
							// Deleted by this update: an older entry must not bring it back
							putFirst((start + i).toInt(), Entry.InFile(-1))
						} else if (kind != "n") {
							throw PdfFormatException("Bad xref entry")
						}
					}
				}
				lexer.readKeyword() // trailer
				val trailer = lexer.readObject() as? PdfDict ?: throw PdfFormatException("Bad trailer")
				(trailer["XRefStm"] as? Long)?.let { stmOffset ->
					// A hybrid file: the objects only a newer reader finds are in a stream, after the table's own
					runCatchingFormat { readXrefStream(stmOffset) }
				}
				return trailer
			} catch (e: Exception) {
				// A window that ends in the middle of the table looks like a broken one: ask for more of the file
				if (e !is PdfLexer.PdfEndOfData && e !is PdfFormatException) throw e
				if (e is PdfLimitException) throw e
				if (data.size < window || window >= MAX_TABLE_WINDOW) throw PdfFormatException("Truncated xref table")
				window = minOf(window * 4, MAX_TABLE_WINDOW)
			}
		}
	}

	private inline fun runCatchingFormat(block: () -> Unit) {
		try {
			block()
		} catch (e: PdfFormatException) {
			// A damaged extra stream is not worth losing the table over
		}
	}

	private fun readXrefStream(offset: Long): PdfDict {
		val stream = readIndirect(offset, null) as? PdfStream ?: throw PdfFormatException("No xref stream")
		val dict = stream.dict
		if (dict.name("Type") != "XRef") throw PdfFormatException("Not an xref stream")
		val widths = (dict["W"] as? List<*>)?.map { (it as? Long)?.toInt() ?: throw PdfFormatException("Bad /W") }
			?: throw PdfFormatException("No /W")
		if (widths.size != 3 || widths.any { it < 0 || it > 8 } || widths[1] == 0) throw PdfFormatException("Bad /W")
		val size = (dict["Size"] as? Long)?.toInt() ?: throw PdfFormatException("No /Size")
		val index = (dict["Index"] as? List<*>)?.map { (it as? Long)?.toInt() ?: throw PdfFormatException("Bad /Index") }
			?: listOf(0, size)
		if (index.size % 2 != 0) throw PdfFormatException("Bad /Index")
		val data = decode(stream)
		val rowSize = widths.sum()
		var pos = 0
		var declared = 0L
		for (pair in 0 until index.size / 2) {
			val start = index[pair * 2]
			val count = index[pair * 2 + 1]
			if (start < 0 || count < 0 || count > MAX_OBJECT_NUMBER) throw PdfFormatException("Bad /Index")
			declared += count
			if (declared + entries.size > MAX_ENTRIES) throw PdfLimitException("Too many xref entries")
			for (i in 0 until count) {
				if ((i and TIME_CHECK_MASK) == 0) checkTime()
				if (pos + rowSize > data.size) throw PdfFormatException("Short xref stream")
				val type = if (widths[0] == 0) 1L else number(data, pos, widths[0])
				val f2 = number(data, pos + widths[0], widths[1])
				val f3 = number(data, pos + widths[0] + widths[1], widths[2])
				pos += rowSize
				val num = start + i
				when (type) {
					1L -> putFirst(num, Entry.InFile(f2))
					2L -> putFirst(num, Entry.InStream(f2.toInt(), f3.toInt()))
					0L -> putFirst(num, Entry.InFile(-1))
					else -> Unit // types a later version of the format may add are not objects to this reader
				}
			}
		}
		return dict
	}

	/** The newest section says first, and what it says is final. */
	private fun putFirst(num: Int, entry: Entry) {
		if (!entries.containsKey(num)) {
			if (entries.size >= MAX_ENTRIES) throw PdfLimitException("Too many xref entries")
			entries[num] = entry
		}
	}

	private fun number(data: ByteArray, from: Int, width: Int): Long {
		var value = 0L
		for (i in 0 until width) value = (value shl 8) or (data[from + i].toLong() and 0xFF)
		return value
	}

	// --- filters -------------------------------------------------------------------------------------------------

	/** The bytes of a stream with its filter undone. Only Flate, with or without a predictor, is understood. */
	fun decode(stream: PdfStream): ByteArray {
		val filter = resolve(stream.dict["Filter"])
		val names = when (filter) {
			null -> emptyList()
			is PdfName -> listOf(filter.value)
			is List<*> -> filter.map { (resolve(it) as? PdfName)?.value ?: throw PdfFormatException("Bad /Filter") }
			else -> throw PdfFormatException("Bad /Filter")
		}
		if (names.isEmpty()) return stream.data
		if (names.size != 1 || (names[0] != "FlateDecode" && names[0] != "Fl")) {
			throw PdfFormatException("Unsupported filter ${names.joinToString()}")
		}
		val parms = when (val p = resolve(stream.dict["DecodeParms"])) {
			null -> null
			is PdfDict -> p
			is List<*> -> dict(p.firstOrNull())
			else -> throw PdfFormatException("Bad /DecodeParms")
		}
		val inflated = inflate(stream.data)
		val predictor = (resolve(parms?.get("Predictor")) as? Long)?.toInt() ?: 1
		if (predictor == 1) return inflated
		val columns = (resolve(parms?.get("Columns")) as? Long)?.toInt() ?: 1
		val colors = (resolve(parms?.get("Colors")) as? Long)?.toInt() ?: 1
		val bits = (resolve(parms?.get("BitsPerComponent")) as? Long)?.toInt() ?: 8
		if (predictor < 10) throw PdfFormatException("Unsupported predictor")
		return unpredictPng(inflated, columns, colors, bits)
	}

	private fun inflate(input: ByteArray): ByteArray {
		val inflater = Inflater()
		try {
			inflater.setInput(input)
			// Pieces kept as they come, so that no buffer is doubled; they are joined once, below
			val pieces = ArrayList<ByteArray>()
			var total = 0
			var chunk = ByteArray(INFLATE_PIECE)
			var filled = 0
			while (!inflater.finished()) {
				val n = try {
					inflater.inflate(chunk, filled, chunk.size - filled)
				} catch (e: DataFormatException) {
					throw PdfFormatException("Bad compressed data")
				}
				if (n > 0) {
					filled += n
					total += n
					if (total > MAX_DECODED_BYTES) throw PdfLimitException("Stream too big")
					if (filled == chunk.size) {
						pieces.add(chunk)
						chunk = ByteArray(INFLATE_PIECE)
						filled = 0
					}
				} else if (inflater.needsInput() || inflater.needsDictionary()) {
					break // cut short: what came out is what there is
				}
				checkTime()
			}
			// One exact array; each piece is let go as soon as it is copied, so the two never both stand in full
			val result = ByteArray(total)
			var at = 0
			for (i in pieces.indices) {
				val piece = pieces[i]
				System.arraycopy(piece, 0, result, at, piece.size)
				at += piece.size
				pieces[i] = EMPTY
			}
			System.arraycopy(chunk, 0, result, at, filled)
			return result
		} finally {
			inflater.end()
		}
	}

	private fun unpredictPng(data: ByteArray, columns: Int, colors: Int, bits: Int): ByteArray {
		if (columns <= 0 || colors <= 0 || bits <= 0 || columns > 1 shl 20 || colors > 32 || bits > 16) {
			throw PdfFormatException("Bad predictor parameters")
		}
		val bytesPerPixel = maxOf(1, colors * bits / 8)
		val rowBytes = (columns.toLong() * colors * bits + 7) / 8
		if (rowBytes > Int.MAX_VALUE / 2) throw PdfFormatException("Bad predictor parameters")
		val row = rowBytes.toInt()
		val rows = data.size / (row + 1)
		val out = ByteArray(rows * row)
		for (r in 0 until rows) {
			val kind = data[r * (row + 1)].toInt()
			val src = r * (row + 1) + 1
			val dst = r * row
			for (i in 0 until row) {
				val x = data[src + i].toInt() and 0xFF
				val left = if (i >= bytesPerPixel) out[dst + i - bytesPerPixel].toInt() and 0xFF else 0
				val up = if (r > 0) out[dst - row + i].toInt() and 0xFF else 0
				val upLeft = if (r > 0 && i >= bytesPerPixel) out[dst - row + i - bytesPerPixel].toInt() and 0xFF else 0
				val value = when (kind) {
					0 -> x
					1 -> x + left
					2 -> x + up
					3 -> x + (left + up) / 2
					4 -> x + paeth(left, up, upLeft)
					else -> throw PdfFormatException("Bad predictor row")
				}
				out[dst + i] = value.toByte()
			}
		}
		return out
	}

	private fun paeth(a: Int, b: Int, c: Int): Int {
		val p = a + b - c
		val pa = kotlin.math.abs(p - a)
		val pb = kotlin.math.abs(p - b)
		val pc = kotlin.math.abs(p - c)
		return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
	}

	// --- small helpers -------------------------------------------------------------------------------------------

	private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
		var i = from
		while (i <= data.size - pattern.size) {
			var j = 0
			while (j < pattern.size && data[i + j] == pattern[j]) j++
			if (j == pattern.size) return i
			i++
		}
		return -1
	}

	private fun lastIndexOf(data: ByteArray, pattern: ByteArray): Int {
		var i = data.size - pattern.size
		while (i >= 0) {
			var j = 0
			while (j < pattern.size && data[i + j] == pattern[j]) j++
			if (j == pattern.size) return i
			i--
		}
		return -1
	}

	private companion object {

		val STARTXREF = "startxref".toByteArray(Charsets.ISO_8859_1)
		val ENDSTREAM = "endstream".toByteArray(Charsets.ISO_8859_1)

		const val TAIL = 2048L
		const val FIRST_WINDOW = 16 * 1024
		const val MAX_WINDOW = 16 * 1024 * 1024
		const val MAX_TABLE_WINDOW = 64 * 1024 * 1024
		const val MAX_STREAM_BYTES = 16L * 1024 * 1024
		const val MAX_DECODED_BYTES = 16 * 1024 * 1024
		const val MAX_CACHED_BYTES = 16L * 1024 * 1024
		const val MAX_ENTRIES = 2_000_000
		const val TIME_CHECK_MASK = 0x3FFF
		const val INFLATE_PIECE = 64 * 1024
		val EMPTY = ByteArray(0)
		const val MAX_OBJECTS = 400_000
		const val MAX_HOPS = 32
		const val MAX_CHAIN = 256
		const val MAX_PACKED_CACHED = 6
		const val MAX_PACKED_OBJECTS = 200_000
		const val MAX_OBJECT_NUMBER = 20_000_000
	}
}
