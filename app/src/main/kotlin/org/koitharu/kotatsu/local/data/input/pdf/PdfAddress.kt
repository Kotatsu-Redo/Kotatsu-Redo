package org.koitharu.kotatsu.local.data.input.pdf

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where a page of a PDF is: `pdf:///storage/emulated/0/Books/a.pdf#3`, the file and the 0-based index of the page.
 * It has a scheme of its own so that nothing mistakes it for an image file or an entry of a zip.
 *
 * Kept free of Android's Uri so that it can be tested, and is read back with [parse] instead.
 */
object PdfAddress {

	const val SCHEME = "pdf"

	private const val PREFIX = "$SCHEME://"

	/** A page of [file], or the document itself (its cover is the first page) when [page] is null. */
	fun build(file: File, page: Int?): String {
		val path = file.absolutePath.replace('\\', '/')
		return PREFIX + encodePath(if (path.startsWith("/")) path else "/$path") + "#" + (page ?: 0)
	}

	fun isPdfAddress(address: String): Boolean = address.startsWith(PREFIX)

	/** The file and the page index, or null if this is not an address made by [build]. */
	fun parse(address: String): Pair<File, Int>? {
		if (!isPdfAddress(address)) return null
		val rest = address.substring(PREFIX.length)
		val hash = rest.lastIndexOf('#')
		if (hash < 0) return null
		val page = rest.substring(hash + 1).toIntOrNull()?.takeIf { it >= 0 } ?: return null
		val path = decodePath(rest.substring(0, hash)) ?: return null
		return File(path) to page
	}

	private fun encodePath(path: String): String {
		val sb = StringBuilder(path.length + 16)
		for (b in path.toByteArray(Charsets.UTF_8)) {
			val c = b.toInt() and 0xFF
			if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "-._~/")) {
				sb.append(c.toChar())
			} else {
				sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xF])
			}
		}
		return sb.toString()
	}

	private fun decodePath(encoded: String): String? {
		val out = ByteArrayOutputStream(encoded.length)
		var i = 0
		while (i < encoded.length) {
			val c = encoded[i]
			if (c == '%') {
				val value = encoded.substring(i + 1, minOf(i + 3, encoded.length)).takeIf { it.length == 2 }
					?.toIntOrNull(16) ?: return null
				out.write(value)
				i += 3
			} else {
				out.write(c.toString().toByteArray(Charsets.UTF_8))
				i++
			}
		}
		return out.toString(Charsets.UTF_8.name())
	}
}

/** How big a page of a PDF is drawn. */
object PdfRenderSize {

	/** Widest page drawn for reading: more only costs memory on a phone screen. */
	const val MAX_WIDTH = 2000

	/** Most pixels of a page, so that a very tall page does not take the memory of the app. */
	const val MAX_PIXELS = 8_000_000

	/** What a page is drawn at, relative to its size in points (1/72 inch): about twice the density of the web. */
	const val SCALE = 2f

	/**
	 * @param widthPoints size of the page in the file
	 * @param targetWidth the width wanted, such as a thumbnail's; null for the width to read at
	 * @return width and height in pixels, at least 1 each
	 */
	fun compute(widthPoints: Int, heightPoints: Int, targetWidth: Int? = null): Pair<Int, Int> {
		val w = widthPoints.coerceAtLeast(1)
		val h = heightPoints.coerceAtLeast(1)
		val width = (targetWidth?.toFloat() ?: (w * SCALE)).coerceAtMost(MAX_WIDTH.toFloat())
		val height = width * h / w
		if (width * height > MAX_PIXELS) {
			// Rounded down, so that the rounding cannot take it back over the limit
			val k = sqrt(MAX_PIXELS / (width * height))
			return (width * k).toInt().coerceAtLeast(1) to (height * k).toInt().coerceAtLeast(1)
		}
		return width.roundToInt().coerceAtLeast(1) to height.roundToInt().coerceAtLeast(1)
	}
}
