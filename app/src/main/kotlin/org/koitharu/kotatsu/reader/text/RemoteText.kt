package org.koitharu.kotatsu.reader.text

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.Charset
import java.security.MessageDigest
import kotlin.io.encoding.Base64

/**
 * Pure helpers for the chapters of remote novel and book sources: decoding the text a parser hands over as a `data:`
 * address, making the links in it absolute, deciding which of the page's requests may reach the network, and naming
 * and trimming the on-disk cache. Nothing here touches Android, so that it can be tested on the JVM.
 */
object RemoteText {

	/** The page address remote chapters are shown under; relative links in the prepared HTML are never left to it. */
	const val PAGE_URL = "https://book.invalid/remote/chapter"

	/**
	 * The text of a `data:text/...` address: base64 or percent-encoded, in the charset the address names (UTF-8 if it
	 * names none or an unknown one).
	 *
	 * @return null when [url] is not a text data address or cannot be decoded
	 */
	fun decodeDataUrl(url: String): String? {
		val trimmed = url.trim()
		if (!trimmed.regionMatches(0, "data:", 0, 5, ignoreCase = true)) {
			return null
		}
		val comma = trimmed.indexOf(',')
		if (comma < 0) {
			return null
		}
		val parameters = trimmed.substring(5, comma).split(';').map { it.trim() }
		val mime = parameters.first().lowercase()
		if (!mime.startsWith("text/")) {
			return null
		}
		val isBase64 = parameters.drop(1).any { it.equals("base64", ignoreCase = true) }
		val charset = parameters.drop(1)
			.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
			?.substringAfter('=')?.trim()?.trim('"')
			?.let { name -> runCatching { Charset.forName(name) }.getOrNull() }
			?: Charsets.UTF_8
		val payload = trimmed.substring(comma + 1)
		val bytes = try {
			if (isBase64) {
				// Parsers may wrap lines or escape the padding; both are harmless to ignore
				val clean = percentDecode(payload).toString(Charsets.ISO_8859_1).filterNot { it.isWhitespace() }
				Base64.Mime.decode(clean)
			} else {
				percentDecode(payload)
			}
		} catch (e: IllegalArgumentException) {
			return null
		}
		return String(bytes, charset).removePrefix("﻿")
	}

	private fun percentDecode(text: String): ByteArray {
		val out = ByteArrayOutputStream(text.length)
		val source = text.toByteArray(Charsets.UTF_8)
		var i = 0
		while (i < source.size) {
			val b = source[i].toInt()
			if (b == '%'.code && i + 2 < source.size && hex(source[i + 1]) >= 0 && hex(source[i + 2]) >= 0) {
				out.write(hex(source[i + 1]) * 16 + hex(source[i + 2]))
				i += 3
			} else {
				out.write(b)
				i++
			}
		}
		return out.toByteArray()
	}

	private fun hex(b: Byte): Int = when (val c = b.toInt().toChar()) {
		in '0'..'9' -> c - '0'
		in 'a'..'f' -> c - 'a' + 10
		in 'A'..'F' -> c - 'A' + 10
		else -> -1
	}

	private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

	/**
	 * [reference] made absolute against [base], for the addresses left relative in a chapter. Fragments, other schemes
	 * (data:, mailto:) and anything that cannot be resolved come back as they were.
	 */
	fun absolutize(base: String, reference: String): String {
		val ref = reference.trim()
		if (ref.isEmpty() || ref.startsWith("#") || SCHEME.containsMatchIn(ref)) {
			return reference
		}
		return try {
			val baseUri = URI(base.trim())
			if (baseUri.scheme == null) {
				reference
			} else {
				// Characters a site leaves unescaped (spaces, non-ASCII) would make URI refuse the reference
				baseUri.resolve(URI(escape(ref))).toString()
			}
		} catch (e: Exception) {
			reference
		}
	}

	/** A `srcset`: each candidate's address made absolute, descriptors (`2x`, `480w`) kept. */
	fun absolutizeSrcSet(base: String, srcSet: String): String = srcSet.split(',').joinToString(", ") { candidate ->
		val parts = candidate.trim().split(Regex("\\s+"), limit = 2)
		if (parts[0].isEmpty()) {
			""
		} else {
			(listOf(absolutize(base, parts[0])) + parts.drop(1)).joinToString(" ")
		}
	}.trim(',', ' ')

	private fun escape(text: String): String {
		val out = StringBuilder()
		for (byte in text.toByteArray(Charsets.UTF_8)) {
			val c = byte.toInt() and 0xFF
			if (c <= 32 || c >= 127 || c.toChar() in "\"<>\\^`{|}") {
				out.append('%').append("%02X".format(c))
			} else {
				out.append(c.toChar())
			}
		}
		return out.toString()
	}

	/** Whether the page may fetch [url] with [method] from the site: a plain GET of an absolute web address. */
	fun isRemoteFetchAllowed(url: String, method: String): Boolean {
		if (!method.equals("GET", ignoreCase = true)) {
			return false
		}
		val uri = try {
			URI(url)
		} catch (e: Exception) {
			return false
		}
		val scheme = uri.scheme?.lowercase()
		val host = uri.host?.lowercase()
		if ((scheme != "http" && scheme != "https") || host.isNullOrEmpty()) {
			return false
		}
		// The book's own address space is never the site's
		return host != "book.invalid"
	}

	/** Only pictures are handed to the page; style sheets, scripts, fonts and pages of the site are refused. */
	fun isImageContentType(contentType: String?): Boolean {
		val type = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
		return type.startsWith("image/") && type.length > "image/".length
	}

	/** The cache name of a chapter: stable, and safe as a file name whatever the address holds. */
	fun cacheKey(sourceName: String, chapterUrl: String): String {
		val digest = MessageDigest.getInstance("SHA-256").digest("$sourceName\n$chapterUrl".toByteArray(Charsets.UTF_8))
		return digest.joinToString("") { "%02x".format(it) }
	}

	class CacheEntry(val name: String, val size: Long, val lastModified: Long)

	const val DEFAULT_CACHE_PERCENT = 5
	const val MIN_CACHE_PERCENT = 1
	const val MAX_CACHE_PERCENT = 25
	const val MIN_CACHE_BYTES = 10L * 1024 * 1024
	const val MIN_FREE_HEADROOM_BYTES = 100L * 1024 * 1024

	/**
	 * Target byte budget for the book/novel cache as [percent] of available storage, measured over
	 * `freeBytes + currentCacheBytes` so the limit does not shrink as the cache grows. Always leaves
	 * [minFreeHeadroomBytes] free when storage is tight.
	 */
	fun storagePercentBudget(
		freeBytes: Long,
		currentCacheBytes: Long,
		percent: Int,
		minBytes: Long = MIN_CACHE_BYTES,
		minFreeHeadroomBytes: Long = MIN_FREE_HEADROOM_BYTES,
	): Long {
		val clampedPercent = percent.coerceIn(MIN_CACHE_PERCENT, MAX_CACHE_PERCENT)
		val safeFree = freeBytes.coerceAtLeast(0L)
		val safeCurrent = currentCacheBytes.coerceAtLeast(0L)
		val totalPool = safeFree + safeCurrent
		val pctBudget = (totalPool.toDouble() * clampedPercent / 100.0).toLong()
		val headroomCap = (totalPool - minFreeHeadroomBytes).coerceAtLeast(0L)
		return minOf(pctBudget, headroomCap).coerceAtLeast(minBytes)
	}

	/**
	 * Which entries to delete so that what is left fits in [maxBytes]: the oldest go first. The newest entry always
	 * stays, so that one chapter larger than the cap can still be read again from the cache.
	 */
	fun entriesToEvict(entries: List<CacheEntry>, maxBytes: Long): List<String> {
		var total = entries.sumOf { it.size }
		if (total <= maxBytes) {
			return emptyList()
		}
		val oldestFirst = entries.sortedWith(compareBy<CacheEntry> { it.lastModified }.thenBy { it.name })
		val result = ArrayList<String>()
		for (entry in oldestFirst.dropLast(1)) {
			if (total <= maxBytes) {
				break
			}
			result += entry.name
			total -= entry.size
		}
		return result
	}
}
