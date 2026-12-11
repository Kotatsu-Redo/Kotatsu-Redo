package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor
import java.net.URLDecoder

/**
 * Telling a link to a footnote from any other link, and getting the note's text. Pure, so that it can be tested on the
 * JVM. What it returns is plain text only: the pop-up that shows it has no way to run or load anything.
 */
object Footnotes {

	/** A note shorter than this, in characters of text, may be taken for one by its name alone. */
	const val MAX_GUESSED_LENGTH = 1500

	/** What the pop-up shows of a note at most. */
	const val MAX_TEXT_LENGTH = 3000

	/** The most of a note's markup the page hands over; more than this is no footnote. */
	const val MAX_HTML_LENGTH = 40_000

	private val NOTE_TYPES = setOf("footnote", "endnote", "rearnote", "note")
	private val NOTE_ROLES = setOf("doc-footnote", "doc-endnote")
	private val NOTEREF_TYPES = setOf("noteref")
	private val NOTEREF_ROLES = setOf("doc-noteref")
	private val BACKLINK_TYPES = setOf("backlink")
	private val BACKLINK_ROLES = setOf("doc-backlink")
	private val INLINE_TAGS = setOf("a", "span", "sup", "sub", "i", "b", "em", "strong", "small", "abbr")
	private val BLOCK_TAGS = setOf(
		"p", "div", "li", "dd", "dt", "blockquote", "aside", "section", "article", "h1", "h2", "h3", "h4", "h5", "h6",
		"tr", "pre", "figure", "ol", "ul", "dl",
	)

	// "fn" only as a word of its own or with a number (fn1, fn-3, _fn_2), "note" anywhere (footnote, note12, endnotes)
	private val NAME_PATTERN = Regex("(^|[^a-z])fn([^a-z]|$)|note", RegexOption.IGNORE_CASE)

	/** What the page knows of the place a link leads to. */
	class Target(
		val epubType: String?,
		val role: String?,
		val id: String?,
		val className: String?,
		/** The characters of text the note holds. */
		val textLength: Int,
	)

	private fun tokens(value: String?): Set<String> =
		value?.lowercase()?.split(' ', '\t', '\n', '\r')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

	/** A link that says it is a reference to a note. */
	fun isNoteref(epubType: String?, role: String?): Boolean =
		tokens(epubType).any { it in NOTEREF_TYPES } || tokens(role).any { it in NOTEREF_ROLES }

	/** A place that says it is a note. */
	fun isNoteTarget(epubType: String?, role: String?): Boolean =
		tokens(epubType).any { it in NOTE_TYPES } || tokens(role).any { it in NOTE_ROLES }

	/** The name guess for novels, which have no markup for notes: a short place whose id or class speaks of notes. */
	fun looksLikeNote(target: Target): Boolean {
		if (target.textLength <= 0 || target.textLength >= MAX_GUESSED_LENGTH) {
			return false
		}
		return listOf(target.id, target.className).any { !it.isNullOrBlank() && NAME_PATTERN.containsMatchIn(it) }
	}

	/**
	 * Whether following the link should show the note in a pop-up instead of going there.
	 * @param linkType the link's `epub:type`
	 * @param linkRole the link's `role`
	 */
	fun isFootnoteLink(linkType: String?, linkRole: String?, target: Target?): Boolean {
		if (isNoteref(linkType, linkRole)) {
			// Whatever the target is called, the book says this link is a note's
			return target != null && target.textLength > 0
		}
		if (target == null) {
			return false
		}
		return (isNoteTarget(target.epubType, target.role) && target.textLength > 0) || looksLikeNote(target)
	}

	/** The identity of a note in a document: the element with that id, else the anchor of that name. */
	private fun find(doc: org.jsoup.nodes.Document, fragment: String): Element? =
		doc.getElementById(fragment) ?: doc.select("a[name]").firstOrNull { it.attr("name") == fragment }

	/**
	 * What holds a note's text: the place the link leads to, unless that is only a tiny anchor (`<a id="fn1">1</a>`),
	 * in which case the paragraph or list item around it, or the element right after an empty anchor.
	 */
	fun container(element: Element): Element {
		// An empty anchor stands in front of the note it names, not around it
		if (element.text().isBlank()) {
			element.nextElementSiblings().firstOrNull()
				?.takeIf { it.normalName() in BLOCK_TAGS && it.text().isNotBlank() }
				?.let { return it }
		}
		var current: Element? = element
		while (current != null && current.normalName() != "body" && current.normalName() != "html") {
			val tiny = current.text().trim().length < 3
			if (!tiny && current.normalName() !in INLINE_TAGS) {
				return current
			}
			current = current.parent()
		}
		return element
	}

	/** The facts about one place of a document that [isFootnoteLink] and the pop-up need. */
	class Found(val target: Target, val text: String)

	/**
	 * Looks [fragment] up in a document of the book (given as its raw HTML), as for a link from another document.
	 * @return null when the document has no such place or it holds no text
	 */
	fun find(documentHtml: String, fragment: String): Found? {
		if (fragment.isEmpty()) {
			return null
		}
		val doc = Jsoup.parse(documentHtml)
		val element = find(doc, fragment) ?: return null
		val holder = container(element)
		val text = noteText(holder)
		if (text.isEmpty()) {
			return null
		}
		val epubType = element.attr("epub:type").ifEmpty { holder.attr("epub:type") }
		val role = element.attr("role").ifEmpty { holder.attr("role") }
		val id = element.id().ifEmpty { holder.id() }
		val cls = (element.className() + " " + holder.className()).trim()
		return Found(Target(epubType, role, id, cls, holder.text().length), text)
	}

	/** The text of a note the page cut out of itself as markup. */
	fun textOfHtml(html: String): String {
		val doc = Jsoup.parseBodyFragment(html.take(MAX_HTML_LENGTH))
		return noteText(doc.body())
	}

	/**
	 * The words of a note: its paragraphs one under the other, without scripts and styles, and without the arrow that
	 * leads back to where the note was called from.
	 */
	fun noteText(element: Element): String {
		val copy = element.clone()
		copy.select("script, style, noscript").remove()
		for (link in copy.select("a")) {
			val backlink = tokens(link.attr("epub:type")).any { it in BACKLINK_TYPES } ||
				tokens(link.attr("role")).any { it in BACKLINK_ROLES }
			if (backlink) {
				link.remove()
			}
		}
		val sb = StringBuilder()
		copy.traverse(object : NodeVisitor {
			override fun head(node: Node, depth: Int) {
				when {
					node is TextNode -> sb.append(node.getWholeText())
					node is Element && node.normalName() == "br" -> sb.append('\n')
				}
			}

			override fun tail(node: Node, depth: Int) {
				if (node is Element && node.normalName() in BLOCK_TAGS) {
					sb.append('\n')
				}
			}
		})
		return tidy(sb.toString())
	}

	/** White space inside a line made one space, empty lines dropped, and the whole kept to a size the pop-up can show. */
	fun tidy(raw: String): String {
		val lines = raw.split('\n')
			.map { line -> line.map { if (it.isWhitespace() || Character.isSpaceChar(it)) ' ' else it }.joinToString("") }
			.map { it.replace(Regex(" {2,}"), " ").trim() }
			.filter { it.isNotEmpty() }
		val joined = lines.joinToString("\n")
		return if (joined.length > MAX_TEXT_LENGTH) joined.take(MAX_TEXT_LENGTH).trimEnd() + "…" else joined
	}

	/** The id of a place as a link names it: percent signs undone, a plus sign left as it is. */
	fun decodeFragment(raw: String): String = try {
		URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
	} catch (e: IllegalArgumentException) {
		raw
	}
}
