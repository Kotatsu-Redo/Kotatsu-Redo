package org.koitharu.kotatsu.opds.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * Reads OPDS 1.x (Atom) feeds and OpenSearch description documents.
 *
 * Plain Kotlin on purpose so it can be tested on the JVM. jsoup's XML mode is used because it never fetches external
 * entities or DTDs, and because it does not throw on bad markup.
 */
object OpdsFeedParser {

	private const val REL_ACQUISITION = "http://opds-spec.org/acquisition"
	private const val REL_IMAGE = "http://opds-spec.org/image"
	private const val REL_THUMBNAIL = "http://opds-spec.org/image/thumbnail"

	// Links that point somewhere in the catalogue but are not a folder the user would open from a row.
	private val NON_NAVIGATION_RELS = setOf(
		"self", "start", "up", "next", "previous", "prev", "first", "last", "search", "alternate", "related",
		"http://opds-spec.org/crawlable",
	)

	fun parseFeed(xml: String, feedUrl: String): OpdsParseResult = try {
		val root = Jsoup.parse(xml, "", Parser.xmlParser()).children().firstOrNull { it.localName() == "feed" }
		if (root == null) {
			OpdsParseResult.Failure(OpdsParseResult.Reason.NOT_A_FEED)
		} else {
			OpdsParseResult.Success(readFeed(root, feedUrl))
		}
	} catch (e: Exception) {
		OpdsParseResult.Failure(OpdsParseResult.Reason.MALFORMED, e.message)
	}

	/**
	 * Takes an OpenSearch description document and returns the URL template of its Atom search, or null.
	 */
	fun parseOpenSearchTemplate(xml: String, descriptionUrl: String): String? = try {
		val root = Jsoup.parse(xml, "", Parser.xmlParser()).children().firstOrNull()
		val urls = root?.children()?.filter { it.localName() == "Url" }.orEmpty()
		val candidates = urls.filter { it.attr("template").contains("{searchTerms") }
		val best = candidates.firstOrNull { it.attr("type").lowercase().contains("atom+xml") }
			?: candidates.firstOrNull { it.attr("type").isBlank() }
		best?.attr("template")?.let { resolveUrl(descriptionUrl, it) }
	} catch (e: Exception) {
		null
	}

	/** Fills a template from [parseOpenSearchTemplate]: the terms are encoded, other parameters are dropped. */
	fun buildSearchUrl(template: String, terms: String): String {
		val encoded = java.net.URLEncoder.encode(terms, "UTF-8").replace("+", "%20")
		return PLACEHOLDER.replace(template) { match ->
			val name = match.groupValues[1].removeSuffix("?").substringBefore(':')
			if (name == "searchTerms") encoded else ""
		}
	}

	private fun readFeed(root: Element, feedUrl: String): OpdsFeed {
		val children = root.children()
		val title = children.firstOrNull { it.localName() == "title" }?.text()?.trim().orEmpty()
		var next: String? = null
		var search: String? = null
		var isTemplate = false
		for (link in children.filter { it.localName() == "link" }) {
			val rel = link.attr("rel")
			val href = resolveUrl(feedUrl, link.attr("href")) ?: continue
			when (rel) {
				"next" -> if (next == null) next = href
				"search" -> if (search == null) {
					val type = link.attr("type").lowercase()
					// Some servers put the template straight in the link instead of pointing to a description
					isTemplate = !type.contains("opensearchdescription") && href.contains("{searchTerms")
					search = href
				}
			}
		}
		val entries = children.filter { it.localName() == "entry" }.mapNotNull { readEntry(it, feedUrl) }
		return OpdsFeed(title, entries, next, search, isTemplate)
	}

	private fun readEntry(entry: Element, feedUrl: String): OpdsEntry? {
		val children = entry.children()
		val title = children.firstOrNull { it.localName() == "title" }?.text()?.trim().orEmpty()
		val id = children.firstOrNull { it.localName() == "id" }?.text()?.trim().orEmpty()
		val authors = children.filter { it.localName() == "author" }
			.mapNotNull { author ->
				author.children().firstOrNull { it.localName() == "name" }?.text()?.trim()?.takeUnless { it.isEmpty() }
			}
		val summary = (children.firstOrNull { it.localName() == "summary" }
			?: children.firstOrNull { it.localName() == "content" })
			?.let(::plainText)
			?.takeUnless { it.isEmpty() }

		var cover: String? = null
		var thumb: String? = null
		var navigation: String? = null
		val acquisitions = ArrayList<OpdsAcquisition>()
		for (link in children.filter { it.localName() == "link" }) {
			val rel = link.attr("rel")
			val type = link.attr("type")
			val href = resolveUrl(feedUrl, link.attr("href")) ?: continue
			when {
				rel == REL_THUMBNAIL || rel == "x-stanza-cover-image-thumbnail" -> if (thumb == null) thumb = href
				rel == REL_IMAGE || rel == "x-stanza-cover-image" -> if (cover == null) cover = href
				rel.startsWith(REL_ACQUISITION) -> {
					// Paid and borrowed copies cannot be fetched anonymously
					if (!rel.endsWith("/buy") && !rel.endsWith("/borrow") && !rel.endsWith("/subscribe")) {
						acquisitions += OpdsAcquisition(
							url = href,
							mimeType = type.substringBefore(';').trim().lowercase(),
							length = link.attr("length").toLongOrNull()?.takeIf { it > 0 },
						)
					}
				}

				navigation == null && isNavigationLink(rel, type) -> navigation = href
			}
		}
		// Entries that lead nowhere (a single book's own document, a mailto link) are of no use in a list
		if (acquisitions.isEmpty() && navigation == null) {
			return null
		}
		return OpdsEntry(
			id = id.ifEmpty { title },
			title = title.ifEmpty { id },
			authors = authors,
			summary = summary,
			coverUrl = cover ?: thumb,
			thumbnailUrl = thumb ?: cover,
			navigationUrl = navigation,
			acquisitions = acquisitions,
		)
	}

	private fun isNavigationLink(rel: String, type: String): Boolean {
		if (rel in NON_NAVIGATION_RELS) return false
		val t = type.lowercase()
		// "type=entry" marks a link to one book's own document, not to a list
		if (t.contains("type=entry")) return false
		return rel == "subsection" || rel.startsWith("http://opds-spec.org/sort") ||
			rel.startsWith("http://opds-spec.org/facet") || rel.startsWith("http://opds-spec.org/group") ||
			t.contains("profile=opds-catalog") || t.contains("kind=navigation") || t.contains("kind=acquisition") ||
			t.startsWith("application/atom+xml")
	}

	private fun plainText(element: Element): String {
		val type = element.attr("type").lowercase()
		val raw = if (type == "xhtml") element.html() else element.text()
		val text = if (type == "html" || type == "xhtml" || raw.contains('<')) {
			Jsoup.parse(raw).text()
		} else {
			raw
		}
		return text.trim()
	}

	/** Without a namespace prefix: `atom:link` and `link` are the same thing here. */
	private fun Element.localName(): String = tagName().substringAfter(':')

	private val PLACEHOLDER = Regex("\\{([^}]*)\\}")
}

/**
 * Resolves [href] against [base]. Only `http` and `https` results are returned. URL templates such as
 * `/search?q={searchTerms}` keep their placeholders.
 */
fun resolveUrl(base: String, href: String): String? {
	val value = href.trim()
	if (value.isEmpty()) return null
	// Braces would be percent-encoded and a "?" inside a placeholder would start the query, so hide them meanwhile
	val placeholders = ArrayList<String>()
	val hidden = Regex("\\{[^}]*\\}").replace(value) { match ->
		placeholders += match.value
		"PLACEHOLDER${placeholders.size - 1}X"
	}
	val baseUrl: HttpUrl = base.toHttpUrlOrNull() ?: return null
	val resolved = baseUrl.resolve(hidden) ?: return null
	if (resolved.scheme != "http" && resolved.scheme != "https") return null
	var result = resolved.toString()
	for ((i, p) in placeholders.withIndex()) {
		result = result.replace("PLACEHOLDER${i}X", p)
	}
	return result
}
