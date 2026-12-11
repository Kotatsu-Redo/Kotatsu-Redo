package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.koitharu.kotatsu.core.util.LazyImages
import kotlin.io.encoding.Base64

/**
 * Makes the text of a chapter of a novel or book source fit to be stored and read without the site: scripts and the like
 * are taken out, links are made absolute, and the pictures are put into the document itself as `data:` addresses. What
 * comes out is read back like a book's document, so it must not need anything that is not in it.
 *
 * Pure on purpose: the pictures come from [build]'s `fetch`, which the download worker backs with the network.
 */
object OfflineChapterHtml {

	/** A picture larger than this is left on the web; a chapter is not worth a whole gallery. */
	const val MAX_IMAGE_BYTES = 10L * 1024 * 1024

	/** All the pictures of one chapter together. */
	const val MAX_CHAPTER_IMAGE_BYTES = 24L * 1024 * 1024

	private const val REMOVED = "script, iframe, object, embed, form"

	/** What the site answered with for one picture. */
	class Image(val mimeType: String?, val bytes: ByteArray)

	/**
	 * @param publicUrl the address of the chapter on the site, which the links left relative are measured from
	 * @param fetch the picture at an absolute address, or null when there is none to be had (an error status, or a
	 * file that is not a picture); an IOException is not caught here, as the chapter is then to be tried again
	 */
	suspend fun build(rawHtml: String, publicUrl: String, fetch: suspend (String) -> Image?): String {
		val doc = Jsoup.parse(rawHtml)
		doc.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)
		doc.select(REMOVED).remove()
		// Before the sizes are dropped: the real picture of a lazy-loaded page is found among them
		LazyImages.normalize(doc)
		// The inlined picture is what is to show, not one of the sizes a site offers to a browser
		doc.select("picture source").remove()
		doc.select("[srcset]").forEach { it.removeAttr("srcset") }
		absolutize(doc, publicUrl)
		inlineImages(doc, fetch)
		return doc.html()
	}

	private fun absolutize(doc: Document, base: String) {
		for (element in doc.select("[src], [href], [poster]")) {
			for (name in arrayOf("src", "href", "poster")) {
				if (element.hasAttr(name)) {
					element.attr(name, RemoteText.absolutize(base, element.attr(name)))
				}
			}
		}
	}

	private suspend fun inlineImages(doc: Document, fetch: suspend (String) -> Image?) {
		val images = doc.select("img[src]").filter { isWebAddress(it.attr("src")) }
		// Each picture once, however often the chapter shows it
		val inlined = HashMap<String, String?>()
		// The whole document is held several times over while it is written and read back; past the budget, pictures stay
		// on the web rather than risk running out of memory
		var budget = MAX_CHAPTER_IMAGE_BYTES
		for (url in images.map { it.attr("src") }.distinct()) {
			if (budget <= 0) {
				break
			}
			val image = fetch(url)?.takeIf { it.bytes.size <= budget } ?: continue
			val dataUrl = toDataUrl(image) ?: continue
			inlined[url] = dataUrl
			budget -= image.bytes.size
		}
		for (image in images) {
			inlined[image.attr("src")]?.let { image.attr("src", it) }
		}
	}

	private fun toDataUrl(image: Image): String? {
		val type = image.mimeType?.substringBefore(';')?.trim()?.lowercase()
		if (!RemoteText.isImageContentType(type) || image.bytes.size > MAX_IMAGE_BYTES) {
			return null
		}
		return "data:$type;base64," + Base64.encode(image.bytes)
	}

	private fun isWebAddress(url: String): Boolean {
		val lower = url.trim().lowercase()
		return lower.startsWith("http://") || lower.startsWith("https://")
	}
}
