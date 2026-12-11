package org.koitharu.kotatsu.local.data.input.pdf

import java.io.File
import java.util.concurrent.TimeUnit

/** One top-level entry of a document's outline: its title and the 0-based index of the page it leads to. */
data class PdfOutlineEntry(val title: String, val page: Int)

/** What the document says about itself: its [title] if it has one, and the top level of its outline, in file order. */
class PdfOutline(val title: String?, val entries: List<PdfOutlineEntry>)

/** A run of pages, [first] to [last] both included, that a chapter is made of. */
data class PdfChapterRange(val title: String?, val first: Int, val last: Int)

/**
 * Reads the outline (the bookmarks) of a PDF, and nothing else of it. It never renders anything and never reads the file
 * whole. Everything that goes wrong, from an encrypted file to a damaged table, ends the same way: no outline, and the
 * document is read as one chapter, as it was before outlines were read at all.
 */
object PdfOutlineReader {

	/** Long enough for a book of thousands of pages on slow storage, short enough that nobody waits on it. */
	private const val TIME_LIMIT_MS = 6_000L
	private const val MAX_ENTRIES = 5_000
	private const val MAX_PAGE_NODES = 300_000
	private const val MAX_NAME_TREE_NODES = 20_000
	private const val MAX_NAME_TREE_DEPTH = 24

	/** The outline of [file]; null when there is none or it cannot be read. */
	fun read(file: File): PdfOutline? = try {
		PdfBytes.OfFile(file).use { read(it) }
	} catch (e: Exception) {
		null
	}

	fun read(data: ByteArray): PdfOutline? = read(PdfBytes.OfArray(data))

	private fun read(bytes: PdfBytes): PdfOutline? = try {
		Reader(PdfFile(bytes, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIME_LIMIT_MS))).read()
	} catch (e: PdfFormatException) {
		null
	} catch (e: PdfLexer.PdfEndOfData) {
		null
	} catch (e: RuntimeException) {
		// A document is untrusted input: whatever it does to this reader, it must not do it to the list
		null
	} catch (e: StackOverflowError) {
		null
	} catch (e: OutOfMemoryError) {
		// Only a document that is built to do it gets this far, since sizes are capped; the list goes on without it
		null
	}

	private class Reader(private val file: PdfFile) {

		private val catalog = file.dict(file.trailer["Root"]) ?: throw PdfFormatException("No catalog")

		fun read(): PdfOutline? {
			val items = topLevel()
			if (items.isEmpty()) return null
			val targets = items.map { it.second }
			val pages = PageIndex(targets.mapNotNull { target(it) }.toSet())
			val entries = ArrayList<PdfOutlineEntry>(items.size)
			for ((title, destination) in items) {
				val ref = target(destination) ?: continue
				val index = pages.indexOf(ref) ?: continue
				entries.add(PdfOutlineEntry(title, index))
			}
			if (entries.isEmpty()) return null
			return PdfOutline(documentTitle(), entries)
		}

		private fun documentTitle(): String? = try {
			val info = file.dict(file.trailer["Info"])
			(file.resolve(info?.get("Title")) as? PdfString)?.let { PdfText.decode(it.bytes) }?.trim()?.takeIf { it.isNotEmpty() }
		} catch (e: PdfFormatException) {
			null
		}

		/** The title and the destination of each entry of the first level, as the file says them. */
		private fun topLevel(): List<Pair<String, Any?>> {
			val root = file.dict(catalog["Outlines"]) ?: return emptyList()
			val result = ArrayList<Pair<String, Any?>>()
			val seen = HashSet<Any?>()
			var current: Any? = root["First"]
			while (current != null && result.size < MAX_ENTRIES) {
				file.checkTime()
				// A loop in the list of siblings would never end
				if (current is PdfRef && !seen.add(current.num)) break
				val item = file.dict(current) ?: break
				val title = (file.resolve(item["Title"]) as? PdfString)?.let { PdfText.decode(it.bytes) }.orEmpty().trim()
				val destination = destinationOf(item)
				if (destination != null) {
					result.add(title to destination)
				}
				current = item["Next"]
			}
			return result
		}

		/** What an entry leads to: `/Dest`, or the target of a go-to action. Any other action is not a place in the file. */
		private fun destinationOf(item: PdfDict): Any? {
			item["Dest"]?.let { return it }
			val action = file.dict(item["A"]) ?: return null
			return if (action.name("S") == "GoTo") action["D"] else null
		}

		/** The page object a destination points at: explicit (`[page /XYZ ...]`) or by name, in either way of keeping names. */
		private fun target(destination: Any?): PdfRef? {
			var current = file.resolve(destination)
			var hops = 0
			while (hops++ < 4) {
				when (current) {
					is List<*> -> return current.firstOrNull() as? PdfRef
					is PdfDict -> current = file.resolve(current["D"]) // a name that leads to a dictionary with the destination
					is PdfName -> current = lookupName(current.value) ?: return null
					is PdfString -> current = lookupName(PdfText.latin1(current.bytes)) ?: return null
					else -> return null
				}
			}
			return null
		}

		private fun lookupName(name: String): Any? {
			// The older way: a dictionary of names in the catalog
			file.dict(catalog["Dests"])?.get(name)?.let { return file.resolve(it) }
			// The newer way: a tree of them under /Names
			val tree = file.dict(file.dict(catalog["Names"])?.get("Dests")) ?: return null
			return searchNameTree(tree, name, 0, intArrayOf(0))?.let { file.resolve(it) }
		}

		private fun searchNameTree(node: PdfDict, name: String, depth: Int, visited: IntArray): Any? {
			file.checkTime()
			if (depth > MAX_NAME_TREE_DEPTH || ++visited[0] > MAX_NAME_TREE_NODES) return null
			file.array(node["Names"])?.let { names ->
				var i = 0
				while (i + 1 < names.size) {
					val key = file.resolve(names[i]) as? PdfString
					if (key != null && PdfText.latin1(key.bytes) == name) return names[i + 1]
					i += 2
				}
			}
			file.array(node["Kids"])?.let { kids ->
				for (kid in kids) {
					val child = file.dict(kid) ?: continue
					// Limits say which names are below, so that most of the tree is never opened
					val limits = file.array(child["Limits"])
					if (limits != null && limits.size >= 2) {
						val low = (file.resolve(limits[0]) as? PdfString)?.let { PdfText.latin1(it.bytes) }
						val high = (file.resolve(limits[1]) as? PdfString)?.let { PdfText.latin1(it.bytes) }
						if (low != null && high != null && (name < low || name > high)) continue
					}
					searchNameTree(child, name, depth + 1, visited)?.let { return it }
				}
			}
			return null
		}

		/**
		 * Page objects to page numbers, by walking the page tree in order. It stops as soon as every page that is wanted
		 * has been found, so that an outline that points near the start of a long book costs little.
		 */
		private inner class PageIndex(private val wanted: Set<PdfRef>) {

			private val found = HashMap<Int, Int>()
			private var walked = false

			fun indexOf(ref: PdfRef): Int? {
				if (!walked) walk()
				return found[ref.num]
			}

			private fun walk() {
				walked = true
				val missing = wanted.mapTo(HashSet()) { it.num }
				val root = catalog["Pages"] ?: return
				val stack = ArrayList<Any?>()
				stack.add(root)
				val seen = HashSet<Int>()
				var count = 0
				var nodes = 0
				while (stack.isNotEmpty() && missing.isNotEmpty()) {
					file.checkTime()
					if (++nodes > MAX_PAGE_NODES) throw PdfFormatException("Too many page nodes")
					val node = stack.removeAt(stack.size - 1)
					val num = (node as? PdfRef)?.num
					if (num != null && !seen.add(num)) continue
					val dict = file.dict(node) ?: continue
					val kids = file.array(dict["Kids"])
					if (kids != null && dict.name("Type") != "Page") {
						// Reversed, so that the first kid is the next one taken off
						for (i in kids.indices.reversed()) stack.add(kids[i])
					} else {
						if (num != null && num in missing) {
							found[num] = count
							missing.remove(num)
						}
						count++
					}
				}
			}
		}
	}

	/** Which pages the chapters of an outline cover; see [chaptersOf]. */
	fun chaptersOf(outline: PdfOutline, pageCount: Int, startTitle: String): List<PdfChapterRange>? =
		PdfChapters.of(outline.entries, pageCount, outline.title ?: startTitle)
}

/** Turning an outline into chapters. Pure, so that it can be tested without a document. */
object PdfChapters {

	/**
	 * Entries are put in page order and several that lead to the same page become one, the first of them naming it.
	 * Each chapter runs from its page to the page before the next one's, the last to the end of the document; pages
	 * before the first entry are a chapter of their own, called [startTitle].
	 *
	 * @return null when this does not make more than one chapter: such a document is read as it always was, as one
	 * chapter with its old id, so that where someone stopped reading is not lost
	 */
	fun of(entries: List<PdfOutlineEntry>, pageCount: Int, startTitle: String): List<PdfChapterRange>? {
		if (pageCount <= 0) return null
		val sorted = entries.filter { it.page in 0 until pageCount }.sortedBy { it.page } // stable: file order within a page
		val distinct = ArrayList<PdfOutlineEntry>(sorted.size)
		for (entry in sorted) {
			if (distinct.isEmpty() || distinct.last().page != entry.page) distinct.add(entry)
		}
		if (distinct.isEmpty()) return null
		val result = ArrayList<PdfChapterRange>(distinct.size + 1)
		if (distinct.first().page > 0) {
			result.add(PdfChapterRange(startTitle, 0, distinct.first().page - 1))
		}
		for ((i, entry) in distinct.withIndex()) {
			val last = if (i + 1 < distinct.size) distinct[i + 1].page - 1 else pageCount - 1
			result.add(PdfChapterRange(entry.title.ifEmpty { null }, entry.page, last))
		}
		return result.takeIf { it.size > 1 }
	}

	/** The pages of a chapter as the address of the chapter says them, `first-last`; null if it is not that. */
	fun parseRange(fragment: String?, pageCount: Int): IntRange? {
		if (fragment.isNullOrEmpty()) return null
		val first = fragment.substringBefore('-').toIntOrNull() ?: return null
		val last = fragment.substringAfter('-', "").toIntOrNull() ?: return null
		if (first < 0 || last < first || first >= pageCount) return null
		return first..minOf(last, pageCount - 1)
	}

	fun formatRange(first: Int, last: Int): String = "$first-$last"
}

/** Text as a PDF keeps it: PDFDocEncoding, or UTF-16 or UTF-8 after a byte order mark. */
object PdfText {

	fun decode(bytes: ByteArray): String {
		if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
			return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).clean()
		}
		if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
			return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE).clean()
		}
		if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
			return String(bytes, 3, bytes.size - 3, Charsets.UTF_8).clean()
		}
		val sb = StringBuilder(bytes.size)
		for (b in bytes) sb.append(docEncoding(b.toInt() and 0xFF))
		return sb.toString().clean()
	}

	/** A name given as a string, in the keys of a name tree: compared byte for byte, so every byte is one character. */
	fun latin1(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1)

	private fun String.clean(): String = filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' }
		.replace(Regex("\\s+"), " ")
		.trim()

	private fun docEncoding(c: Int): Char = when (c) {
		in 0x18..0x1F -> DOC_LOW[c - 0x18]
		in 0x80..0xA0 -> DOC_HIGH[c - 0x80]
		0xAD -> '�' // not assigned in PDFDocEncoding
		else -> c.toChar() // the rest is Latin-1
	}

	private const val DOC_LOW = "˘ˇˆ˙˝˛˚˜"

	private const val DOC_HIGH =
		"•†‡…—–ƒ⁄‹›−‰„“”‘" +
			"’‚™ﬁﬂŁŒŠŸŽıłœšž�€"
}

/**
 * Outlines found, kept for as long as the file is the same one: where it is, when it was changed and how long it is.
 * A document is read at most once for its outline, however often its details are asked for, and a library of PDFs is
 * not read again every time it is listed.
 */
object PdfOutlineCache {

	private const val MAX_FILES = 64

	private class Key(val path: String, val modified: Long, val length: Long) {

		override fun equals(other: Any?) = other is Key && other.path == path && other.modified == modified && other.length == length

		override fun hashCode() = (path.hashCode() * 31 + modified.hashCode()) * 31 + length.hashCode()
	}

	/** [outline] is null for a document found to have none, which is as worth remembering as one that has. */
	private class Result(val outline: PdfOutline?)

	private val results = object : LinkedHashMap<Key, Result>(16, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Result>?) = size > MAX_FILES
	}

	/** Runs [parse] only if this version of [file] has not been asked about yet. */
	fun get(file: File, parse: (File) -> PdfOutline? = PdfOutlineReader::read): PdfOutline? {
		val key = Key(file.absolutePath, file.lastModified(), file.length())
		synchronized(results) { results[key] }?.let { return it.outline }
		// Not under the lock: reading is slow, and another file's outline should not wait for it
		val outline = parse(file)
		synchronized(results) { results[key] = Result(outline) }
		return outline
	}
}
