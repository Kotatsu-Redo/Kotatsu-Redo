package org.koitharu.kotatsu.core.util

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Many sites keep the real picture of a page in `data-src` (and its relatives) and show a placeholder in `src` until a
 * script swaps them, or wrap the real `<img>` in a `<noscript>`. Scripts never run in the reader or in a download, so
 * left alone the page would show nothing but the placeholder. [normalize] puts the real address where a plain `<img>`
 * looks for it.
 *
 * Works on a parsed document and needs nothing from Android, so that it can be tested.
 */
object LazyImages {

	/** Where sites put the single address of the real picture, most common first. */
	private val LAZY_SRC = arrayOf("data-src", "data-original", "data-lazy-src", "data-lazy", "data-url")

	private val LAZY_SRCSET = arrayOf("data-srcset", "data-lazy-srcset")

	private val PLACEHOLDER_NAMES = arrayOf("blank", "placeholder", "lazy", "loading", "spacer")

	/** A `data:` address this short cannot be a picture worth showing; it is the 1x1 pixel of a lazy loader. */
	private const val TINY_DATA_URL = 400

	/** One entry of a `srcset`: [weight] is comparable between entries (a `480w` and a `2x` are both just numbers). */
	class SrcSetCandidate(val url: String, val weight: Double)

	/** Whether [src] is what a site shows until the real picture is loaded, or nothing at all. */
	fun isPlaceholder(src: String?): Boolean {
		val value = src?.trim().orEmpty()
		if (value.isEmpty()) {
			return true
		}
		val lower = value.lowercase()
		if (lower.startsWith("data:")) {
			// A real picture can be inline too, but not a GIF or an SVG: those are what lazy loaders use for the
			// blank, and a page that really inlined one would not have a lazy address next to it
			return lower.startsWith("data:image/gif") || lower.startsWith("data:image/svg") ||
				lower.length < TINY_DATA_URL
		}
		val name = lower.substringBefore('#').substringBefore('?').substringAfterLast('/')
		return PLACEHOLDER_NAMES.any { it in name }
	}

	/** The entries of a `srcset`, in the order written; entries without an address are skipped. */
	fun parseSrcSet(value: String): List<SrcSetCandidate> {
		val result = ArrayList<SrcSetCandidate>()
		val n = value.length
		var i = 0
		while (i < n) {
			while (i < n && (value[i].isWhitespace() || value[i] == ',')) i++
			val urlStart = i
			while (i < n && !value[i].isWhitespace()) i++
			var url = value.substring(urlStart, i)
			var descriptor = ""
			if (url.endsWith(",")) {
				// No descriptor: the comma closed the entry
				url = url.trimEnd(',')
			} else {
				while (i < n && value[i].isWhitespace()) i++
				val descStart = i
				while (i < n && value[i] != ',') i++
				descriptor = value.substring(descStart, i).trim()
			}
			if (url.isNotEmpty()) {
				result.add(SrcSetCandidate(url, weightOf(descriptor)))
			}
		}
		return result
	}

	/** The address of the biggest picture a `srcset` offers, or null if it offers none. */
	fun largestFromSrcSet(value: String): String? {
		var best: SrcSetCandidate? = null
		for (candidate in parseSrcSet(value)) {
			if (isPlaceholder(candidate.url)) continue
			if (best == null || candidate.weight > best.weight) {
				best = candidate
			}
		}
		return best?.url
	}

	private fun weightOf(descriptor: String): Double {
		val number = descriptor.dropLast(1).toDoubleOrNull() ?: return 1000.0 // no descriptor means 1x
		return when (descriptor.last().lowercaseChar()) {
			'w' -> number
			'x' -> number * 1000.0
			else -> 1000.0
		}
	}

	fun normalize(doc: Document) {
		for (noscript in doc.select("noscript").toList()) {
			resolveNoscript(noscript)
		}
		for (img in doc.select("img").toList()) {
			normalizeImage(img)
		}
		for (source in doc.select("picture > source").toList()) {
			val lazy = firstAttr(source, LAZY_SRCSET)
			if (lazy != null && source.attr("srcset").let { it.isBlank() || isPlaceholder(largestOrNull(it)) }) {
				source.attr("srcset", lazy)
			}
			LAZY_SRCSET.forEach { source.removeAttr(it) }
		}
	}

	private fun largestOrNull(srcSet: String): String? = parseSrcSet(srcSet).firstOrNull()?.url

	private fun firstAttr(element: Element, names: Array<String>): String? =
		names.firstNotNullOfOrNull { name -> element.attr(name).trim().takeIf { it.isNotEmpty() } }

	private fun normalizeImage(img: Element) {
		if (isPlaceholder(img.attr("src"))) {
			val single = LAZY_SRC.firstNotNullOfOrNull { name ->
				img.attr(name).trim().takeIf { it.isNotEmpty() && !isPlaceholder(it) }
			}
			val lazySet = firstAttr(img, LAZY_SRCSET)
			val pictureSet = img.parent()?.takeIf { it.normalName() == "picture" }
				?.select("source")?.firstNotNullOfOrNull { source ->
					listOf(source.attr("data-srcset"), source.attr("data-lazy-srcset"), source.attr("srcset"))
						.firstOrNull { it.isNotBlank() && largestFromSrcSet(it) != null }
				}
			val chosen = single
				?: lazySet?.let { largestFromSrcSet(it) }
				?: img.attr("srcset").takeIf { it.isNotBlank() }?.let { largestFromSrcSet(it) }
				?: pictureSet?.let { largestFromSrcSet(it) }
			if (chosen != null) {
				img.attr("src", chosen)
			}
		}
		if (lazySrcSetNeeded(img)) {
			firstAttr(img, LAZY_SRCSET)?.let { img.attr("srcset", it) }
		}
		LAZY_SRC.forEach { img.removeAttr(it) }
		LAZY_SRCSET.forEach { img.removeAttr(it) }
	}

	private fun lazySrcSetNeeded(img: Element): Boolean {
		val current = img.attr("srcset")
		return current.isBlank() || largestFromSrcSet(current) == null
	}

	/**
	 * A `<noscript>` holds the plain `<img>` for browsers without scripts. When the lazy one is right before it, the
	 * lazy one is used (it may hold the better address) and the other is dropped; when it stands alone, its picture is
	 * what the page is meant to show, so it takes the noscript's place. Anything else in a noscript is left as it is.
	 */
	private fun resolveNoscript(noscript: Element) {
		val markup = if (noscript.children().isEmpty()) {
			noscript.textNodes().joinToString("") { it.wholeText }.ifBlank { noscript.data() }
		} else {
			noscript.html()
		}
		if (!markup.contains("<img", ignoreCase = true)) {
			return
		}
		val fragment = Jsoup.parseBodyFragment(markup).body()
		val images = fragment.select("img").filter { !isPlaceholder(it.attr("src")) || it.hasAttr("srcset") }
		if (images.isEmpty()) {
			return
		}
		val before = noscript.previousElementSibling()?.takeIf { it.normalName() == "img" }
		if (before != null) {
			if (isPlaceholder(before.attr("src")) && firstAttr(before, LAZY_SRC) == null &&
				firstAttr(before, LAZY_SRCSET) == null
			) {
				// The lazy one gave no address of its own; the noscript has it
				val first = images.first()
				before.attr("src", first.attr("src").ifBlank { largestFromSrcSet(first.attr("srcset")).orEmpty() })
			}
			noscript.remove()
			return
		}
		for (image in images) {
			noscript.before(image.clone())
		}
		noscript.remove()
	}
}
