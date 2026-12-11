package org.koitharu.kotatsu.local.data.input.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.net.URLDecoder

/** A chapter of a book: one reading-order document, with the title the table of contents gives it. */
class EpubChapter(
	/** Entry path in the zip. */
	val path: String,
	val title: String,
)

/**
 * What the app needs to know about an EPUB, read from its package file (OPF). Everything is optional or empty when the
 * book does not say, since real books are often incomplete: [parse] never throws and returns what it could make out.
 */
class EpubPackage(
	val title: String?,
	val authors: List<String>,
	val description: String?,
	val language: String?,
	val tags: List<String>,
	/** Entry path of the cover image, if the book names one. */
	val coverPath: String?,
	/** Entry path of the first image of the manifest, for books that name no cover. */
	val firstImagePath: String?,
	/** The reading order, without the items the book marks as not part of it. */
	val chapters: List<EpubChapter>,
	/** The spine says `page-progression-direction="rtl"`: the book is turned from the right, as Japanese ones are. */
	val pageProgressionRtl: Boolean = false,
) {

	companion object {

		private const val CONTAINER_PATH = "META-INF/container.xml"

		/** Null only if there is no package file to read at all. */
		fun parse(entries: EpubEntries): EpubPackage? = try {
			parseImpl(entries)
		} catch (e: Exception) {
			null
		}

		private fun parseImpl(entries: EpubEntries): EpubPackage? {
			val allPaths = entries.paths().toHashSet()
			val opfPath = findOpfPath(entries, allPaths) ?: return null
			val opf = entries.readXml(opfPath) ?: return null
			val baseDir = opfPath.substringBeforeLast('/', "")

			val manifest = readManifest(opf, baseDir)
			val metaElements = opf.allElements.firstOrNull { it.localName() == "metadata" }
				?.allElements.orEmpty()

			fun texts(name: String) = metaElements.filter { it.localName() == name }
				.map { it.text().trim() }
				.filter { it.isNotEmpty() }

			val firstImage = manifest.values.firstOrNull {
				it.mediaType.startsWith("image/") && it.path in allPaths
			}?.path
			val spine = readSpine(opf, manifest, allPaths)
			val titles = readTitles(entries, opf, manifest)

			return EpubPackage(
				title = texts("title").firstOrNull(),
				authors = texts("creator").distinct(),
				description = metaElements.firstOrNull { it.localName() == "description" }
					?.let { stripHtml(it.text()) }?.takeIf { it.isNotEmpty() },
				language = texts("language").firstOrNull(),
				tags = texts("subject").distinct(),
				coverPath = findCover(metaElements, manifest, allPaths),
				firstImagePath = firstImage,
				chapters = spine.map { path -> EpubChapter(path, titles[path] ?: fileNameTitle(path)) },
				pageProgressionRtl = opf.allElements.firstOrNull { it.localName() == "spine" }
					?.attr("page-progression-direction")?.trim().equals("rtl", ignoreCase = true),
			)
		}

		/** From container.xml; a missing or broken one falls back to the shallowest `.opf` in the book. */
		private fun findOpfPath(entries: EpubEntries, allPaths: Set<String>): String? {
			val fromContainer = entries.readXml(CONTAINER_PATH)?.allElements
				?.filter { it.localName() == "rootfile" }
				?.sortedBy { if (it.attr("media-type").contains("oebps-package")) 0 else 1 }
				?.map { resolveEntryPath("", it.attr("full-path")) }
				?.firstOrNull { it != null && it in allPaths }
			return fromContainer ?: allPaths.filter { it.endsWith(".opf", ignoreCase = true) }
				.minWithOrNull(compareBy({ it.count { c -> c == '/' } }, { it }))
		}

		private class ManifestItem(
			val path: String,
			val mediaType: String,
			val properties: Set<String>,
		)

		/** In document order, by id. */
		private fun readManifest(opf: Document, baseDir: String): Map<String, ManifestItem> {
			val manifest = opf.allElements.firstOrNull { it.localName() == "manifest" } ?: return emptyMap()
			val result = LinkedHashMap<String, ManifestItem>()
			for (item in manifest.children()) {
				val id = item.attr("id")
				if (item.localName() != "item" || id.isEmpty()) continue
				val path = resolveEntryPath(baseDir, item.attr("href")) ?: continue
				result.putIfAbsent(
					id,
					ManifestItem(
						path = path,
						mediaType = item.attr("media-type").lowercase(),
						properties = item.attr("properties").lowercase().split(' ').filter { it.isNotEmpty() }.toSet(),
					),
				)
			}
			return result
		}

		private fun findCover(
			metaElements: List<Element>,
			manifest: Map<String, ManifestItem>,
			allPaths: Set<String>,
		): String? {
			val epub3 = manifest.values.firstOrNull { "cover-image" in it.properties }
			val epub2 = metaElements.firstOrNull { it.localName() == "meta" && it.attr("name") == "cover" }
				?.attr("content")?.let { manifest[it] }
			// Some EPUB 2 books point the cover meta at a page that shows the image; only an image is a cover
			return listOfNotNull(epub3, epub2)
				.firstOrNull { it.mediaType.startsWith("image/") && it.path in allPaths }
				?.path
		}

		private fun readSpine(opf: Document, manifest: Map<String, ManifestItem>, allPaths: Set<String>): List<String> {
			val spine = opf.allElements.firstOrNull { it.localName() == "spine" } ?: return emptyList()
			val result = LinkedHashSet<String>()
			for (ref in spine.children()) {
				if (ref.localName() != "itemref" || ref.attr("linear").equals("no", ignoreCase = true)) continue
				val item = manifest[ref.attr("idref")] ?: continue
				if (item.path in allPaths) {
					result.add(item.path)
				}
			}
			return result.toList()
		}

		/** Titles by entry path: the EPUB 3 navigation document first, then the EPUB 2 NCX for what it left out. */
		private fun readTitles(
			entries: EpubEntries,
			opf: Document,
			manifest: Map<String, ManifestItem>,
		): Map<String, String> {
			val titles = HashMap<String, String>()
			manifest.values.firstOrNull { "nav" in it.properties }?.let { nav ->
				runCatching { entries.readXml(nav.path)?.let { readNav(it, nav.path, titles) } }
			}
			val tocId = opf.allElements.firstOrNull { it.localName() == "spine" }?.attr("toc").orEmpty()
			val ncx = manifest[tocId]
				?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
			if (ncx != null) {
				runCatching { entries.readXml(ncx.path)?.let { readNcx(it, ncx.path, titles) } }
			}
			return titles
		}

		private fun readNav(doc: Document, navPath: String, into: MutableMap<String, String>) {
			val navs = doc.allElements.filter { it.localName() == "nav" }
			val toc = navs.firstOrNull { nav ->
				nav.attributes().any { it.key.substringAfter(':') == "type" && "toc" in it.value.split(' ') }
			} ?: navs.singleOrNull() ?: return
			val baseDir = navPath.substringBeforeLast('/', "")
			for (a in toc.allElements) {
				if (a.localName() != "a") continue
				val path = resolveEntryPath(baseDir, a.attr("href")) ?: continue
				val title = a.text().trim()
				if (title.isNotEmpty()) {
					into.putIfAbsent(path, title)
				}
			}
		}

		private fun readNcx(doc: Document, ncxPath: String, into: MutableMap<String, String>) {
			val baseDir = ncxPath.substringBeforeLast('/', "")
			for (point in doc.allElements) {
				if (point.localName() != "navpoint") continue
				val src = point.children().firstOrNull { it.localName() == "content" }?.attr("src").orEmpty()
				val path = resolveEntryPath(baseDir, src) ?: continue
				val title = point.children().firstOrNull { it.localName() == "navlabel" }?.text()?.trim().orEmpty()
				if (title.isNotEmpty()) {
					into.putIfAbsent(path, title)
				}
			}
		}

		private fun EpubEntries.readXml(path: String): Document? = try {
			read(path)?.let { Jsoup.parse(ByteArrayInputStream(it), null, "", Parser.xmlParser()) }
		} catch (e: Exception) {
			null
		}

		/** Name without any namespace prefix, lower case, since books are loose with both. */
		private fun Element.localName(): String = tagName().substringAfter(':').lowercase()

		/** Descriptions are often HTML, escaped or not. */
		private fun stripHtml(text: String): String = Jsoup.parse(text).text().trim()

		private fun fileNameTitle(path: String): String = path.substringAfterLast('/')
			.substringBeforeLast('.')
			.replace('_', ' ')

		/**
		 * An href from a document in [baseDir] as a zip entry path: without fragment or query, percent-decoded, dot
		 * segments folded away. Null for an address outside the book or an empty one.
		 */
		internal fun resolveEntryPath(baseDir: String, href: String): String? {
			val clean = href.trim().substringBefore('#').substringBefore('?')
			if (clean.isEmpty() || "://" in clean || clean.startsWith("data:") || clean.startsWith("mailto:")) {
				return null
			}
			val decoded = try {
				// A '+' in a path is a plus, not a space
				URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8")
			} catch (e: IllegalArgumentException) {
				clean
			}
			val joined = if (decoded.startsWith("/") || baseDir.isEmpty()) decoded else "$baseDir/$decoded"
			val parts = ArrayList<String>()
			for (part in joined.split('/')) {
				when (part) {
					"", "." -> Unit
					".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
					else -> parts.add(part)
				}
			}
			return parts.joinToString("/").takeIf { it.isNotEmpty() }
		}
	}
}
