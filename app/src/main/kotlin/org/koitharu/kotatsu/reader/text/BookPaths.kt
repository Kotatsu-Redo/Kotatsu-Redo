package org.koitharu.kotatsu.reader.text

import java.net.URI

/** The file and the entry a chapter's address (`file+zip:///books/Dune.epub#OEBPS/ch1.xhtml`) points at. */
data class ChapterSource(val filePath: String, val entryPath: String)

/**
 * Turning addresses into entries of the book and back. A book's own pages live at `https://book.invalid/<entry>`;
 * the WebView resolves `../images/a.png` against that, so what reaches us is already absolute.
 */
object BookPaths {

	private const val HOST = "book.invalid"

	/** Where the font the reader chose is served from; no book has an entry of this name that could be reached. */
	private const val FONT_PATH = ".kr/font"

	fun parseChapterUrl(url: String): ChapterSource? = try {
		val uri = URI(url)
		val file = uri.path
		val entry = uri.fragment
		if (file.isNullOrEmpty() || entry.isNullOrEmpty()) null else ChapterSource(file, entry)
	} catch (e: Exception) {
		null
	}

	/** Address a chapter is shown under: its folder is what relative links inside it are measured from. */
	fun baseUrl(entryPath: String): String {
		val folder = entryPath.substringBeforeLast('/', "")
		return if (folder.isEmpty()) "https://$HOST/" else "https://$HOST/${encodePath(folder)}/"
	}

	/** Address of one entry, for a link to another chapter. */
	fun entryUrl(entryPath: String): String = "https://$HOST/${encodePath(entryPath)}"

	/**
	 * The entry an address of the book stands for, or null when it is not the book's (another host, or a path that
	 * climbs out of the archive).
	 */
	fun entryOf(url: String): String? {
		val path = bookPathOf(url) ?: return null
		// The reserved address is the reader's own, never an entry of the book, whatever the book holds
		return path.takeUnless { it == FONT_PATH }
	}

	/** The address the reader's own font is served under; the version only makes the WebView fetch a changed file again. */
	fun fontUrl(version: Long): String = "https://$HOST/$FONT_PATH?v=$version"

	/** Whether [url] is the reader's own font: it is answered before anything else, so no entry of a book can stand in for it. */
	fun isFontUrl(url: String): Boolean = bookPathOf(url) == FONT_PATH

	private fun bookPathOf(url: String): String? {
		val uri = try {
			URI(url)
		} catch (e: Exception) {
			return null
		}
		if (!uri.scheme.equals("https", ignoreCase = true) || !uri.host.equals(HOST, ignoreCase = true)) {
			return null
		}
		return normalize(uri.path.orEmpty())
	}

	fun fragmentOf(url: String): String? = try {
		URI(url).rawFragment?.takeIf { it.isNotEmpty() }
	} catch (e: Exception) {
		null
	}

	/** Removes `.` and `..` segments; null if `..` would leave the archive. */
	fun normalize(path: String): String? {
		val result = ArrayList<String>()
		for (segment in path.split('/')) {
			when (segment) {
				"", "." -> Unit
				".." -> if (result.isEmpty()) return null else result.removeAt(result.lastIndex)
				else -> result.add(segment)
			}
		}
		return if (result.isEmpty()) null else result.joinToString("/")
	}

	fun mimeType(entryPath: String): String = when (entryPath.substringAfterLast('.', "").lowercase()) {
		"png" -> "image/png"
		"jpg", "jpeg" -> "image/jpeg"
		"gif" -> "image/gif"
		"webp" -> "image/webp"
		"svg" -> "image/svg+xml"
		"css" -> "text/css"
		"ttf" -> "font/ttf"
		"otf" -> "font/otf"
		"woff" -> "font/woff"
		"woff2" -> "font/woff2"
		"xhtml", "html", "htm" -> "text/html"
		else -> "application/octet-stream"
	}

	private fun encodePath(path: String): String {
		val out = StringBuilder()
		for (byte in path.toByteArray(Charsets.UTF_8)) {
			val c = byte.toInt() and 0xFF
			val plain = c < 128 && (c.toChar().isLetterOrDigit() || c.toChar() in "-._~/")
			if (plain) {
				out.append(c.toChar())
			} else {
				out.append('%').append("%02X".format(c))
			}
		}
		return out.toString()
	}
}
