package org.koitharu.kotatsu.local.data.importer.txt

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import java.util.UUID

/**
 * Takes the chapters of a downloaded novel out of the app as an EPUB: each chapter's HTML becomes well-formed XHTML,
 * and the pictures that were stored inside it as `data:` addresses become files of the package, which is what every
 * reader of books expects. Pure, so that it can be tested; reading the chapters and the cover is the caller's job.
 */
object EpubExport {

	class Chapter(val title: String, val html: String)

	class Cover(val bytes: ByteArray, val mimeType: String)

	/**
	 * Collects the pictures of the whole book. A picture used twice is one file. The bytes may be kept anywhere through
	 * [keep]: a book with many pictures does not fit in memory, so the app spills them to disk.
	 */
	class ImageStore(private val keep: (ByteArray) -> (() -> ByteArray) = { bytes -> { bytes } }) {

		private val byHash = HashMap<String, EpubResource>()
		private val all = ArrayList<EpubResource>()

		val resources: List<EpubResource> get() = all

		/** @return the path of the file in the package, relative to the documents (they sit in the same folder) */
		fun add(bytes: ByteArray, mimeType: String): String {
			val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
			byHash[hash]?.let { return it.path }
			val path = "images/img${all.size + 1}.${EpubWriter.extensionOf(mimeType)}"
			val resource = EpubResource(path, mimeType, keep(bytes))
			byHash[hash] = resource
			all.add(resource)
			return path
		}
	}

	/**
	 * Writes the whole book at once, from memory. The app itself goes chapter by chapter through [convertChapter] to
	 * keep only one in memory.
	 */
	fun write(
		output: OutputStream,
		title: String,
		authors: List<String>,
		description: String?,
		cover: Cover?,
		chapters: List<Chapter>,
		identifier: String = "urn:uuid:" + UUID.randomUUID(),
		modified: Date = Date(),
	) {
		val images = ImageStore()
		val documents = chapters.map { convertChapter(it.title, it.html, images) }
		EpubWriter.write(
			output,
			EpubMetadata(title, authors, description, identifier, modified),
			documents,
			images.resources,
			cover?.let { coverResource(it) },
		)
	}

	fun coverResource(cover: Cover): EpubResource {
		val type = EpubWriter.sniffImageType(cover.bytes) ?: cover.mimeType
		return EpubResource("images/cover.${EpubWriter.extensionOf(type)}", type, cover.bytes)
	}

	/**
	 * @param keepText where the finished document is kept until the book is written; in memory by default
	 */
	fun convertChapter(
		title: String,
		html: String,
		images: ImageStore,
		keepText: (String) -> (() -> String) = { text -> { text } },
	): EpubDocument {
		val doc = Jsoup.parse(html)
		doc.outputSettings()
			.syntax(Document.OutputSettings.Syntax.xml)
			.escapeMode(Entities.EscapeMode.xhtml)
			.charset(Charsets.UTF_8)
			.prettyPrint(false)
		val body = doc.body()
		body.select(REMOVED).remove()
		// The pictures of a page are in the document itself, so its other sizes are of no use
		body.select("source").remove()
		var hasRemote = false
		for (element in body.allElements.toList()) {
			if (element === body) {
				continue
			}
			if (':' in element.tagName()) {
				// Markup of another namespace (Word's o:p, for one) has no declaration here, so it cannot stay a tag
				element.unwrap()
				continue
			}
			cleanAttributes(element)
			if (element.normalName() == "img") {
				extractImage(element, images)
			}
			val src = element.attr("src").trim().lowercase()
			if (src.startsWith("http://") || src.startsWith("https://")) {
				hasRemote = true
			}
		}
		val xml = EpubWriter.stripInvalidXmlChars(body.html())
		val text = EpubWriter.xhtml(title, xml)
		return EpubDocument(title, hasRemote, keepText(text))
	}

	private const val REMOVED = "script, style, iframe, object, embed, form, input, button, select, textarea, base, " +
		"link, meta, noscript, title"

	private val XML_NAME = Regex("^[A-Za-z_][A-Za-z0-9_.\\-]*$")

	/** What survives as an attribute: plain XML names only, no scripts, and no markup of the page's own namespaces. */
	private fun cleanAttributes(element: Element) {
		for (attribute in element.attributes().asList().toList()) {
			val key = attribute.key
			val lower = key.lowercase()
			val keep = when {
				lower == "xml:lang" -> true
				!XML_NAME.matches(key) -> false
				lower.startsWith("on") || lower.startsWith("data-") || lower.startsWith("xmlns") -> false
				lower == "srcset" || lower == "autoplay" -> false
				else -> true
			}
			if (!keep) {
				element.removeAttr(key)
			} else if (lower in ADDRESSES) {
				val compact = attribute.value.filter { it.code > 32 && it.code != 127 }.lowercase()
				if (compact.startsWith("javascript:") || compact.startsWith("vbscript:")) {
					element.removeAttr(key)
				}
			}
		}
	}

	private val ADDRESSES = setOf("href", "src", "action", "poster", "data", "background")

	/** Moves the picture of a `data:` address into the package and points the tag at the file. */
	private fun extractImage(img: Element, images: ImageStore) {
		val src = img.attr("src").trim()
		if (!src.startsWith("data:", ignoreCase = true)) {
			return
		}
		val comma = src.indexOf(',')
		if (comma < 0) {
			return
		}
		val header = src.substring(5, comma).lowercase()
		if (!header.endsWith(";base64")) {
			return
		}
		val bytes = try {
			Base64.getMimeDecoder().decode(src.substring(comma + 1))
		} catch (e: IllegalArgumentException) {
			return
		}
		if (bytes.isEmpty()) {
			return
		}
		val declared = header.substringBefore(';').trim()
		val type = EpubWriter.sniffImageType(bytes) ?: declared.takeIf { it.startsWith("image/") } ?: return
		img.attr("src", images.add(bytes, type))
	}
}
