package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.koitharu.kotatsu.core.util.LazyImages
import java.security.SecureRandom
import java.util.IdentityHashMap

/**
 * A chapter ready for the WebView: [blockCount] is how many reading blocks ("pages") it was numbered into, at least 1,
 * and [blockLengths] the characters of each, which is what the time left is worked out from.
 */
data class PreparedChapter(val html: String, val blockCount: Int, val blockLengths: IntArray = IntArray(0)) {

	/** The characters of the whole chapter. */
	val length: Int get() = blockLengths.sum()
}

/**
 * A sanitized, absolutized, block-numbered chapter ready to be wrapped with the current CSP,
 * theme CSS, and reader script without re-running Jsoup.
 */
data class SanitizedChapter(
	val html: String,
	val blockLengths: IntArray,
	val publicUrl: String,
)

/**
 * Turns the XHTML of a book's chapter into a page that is safe to show and that the reader can find its way in.
 *
 * Books are untrusted input, so everything that could run code or reach the network is taken out, and a strict
 * content security policy backs that up. The reading blocks are what the saved position refers to: block `n` is the
 * `n`th numbered element in document order, which stays the same as long as the book does not change.
 */
object ChapterHtml {

	const val PREP_VERSION = 1
	const val BLOCK_ATTR = "data-kr-b"
	const val USER_STYLE_ID = "kr-user"
	const val BOOK_ORIGIN = "https://book.invalid"

	private val BLOCK_TAGS = setOf(
		"p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "pre", "figure", "table", "dt", "dd", "hr",
	)
	private val CONTAINER_TAGS = setOf("div", "section")

	// noscript goes too: Jsoup reads its content as elements, a WebView with scripts on reads it as raw text up to the
	// first closing tag, so what follows could hide a live meta refresh and the blocks would be counted differently
	private const val REMOVED = "script, noscript, iframe, object, embed, form, input, button, select, textarea, base, " +
		"meta[http-equiv], meta[name=viewport]"

	// Attributes that hold a web address and so can carry a script
	private val URL_ATTRIBUTES = setOf("href", "src", "xlink:href", "action", "formaction", "poster", "data", "background")

	/**
	 * @param remotePageUrl set for a chapter fetched from a site rather than read from a book file: its public
	 * address, against which the links left relative are made absolute, and which switches the policy to the one that
	 * lets the site's pictures in.
	 */
	fun prepare(
		rawHtml: String,
		nonce: String = newNonce(),
		remotePageUrl: String? = null,
		initialCss: String = "",
		inlineInitConfigJson: String? = null,
	): PreparedChapter {
		val sanitized = sanitizeAndNumber(rawHtml, remotePageUrl)
		return assemble(
			sanitized = sanitized,
			nonce = nonce,
			isRemote = remotePageUrl != null,
			initialCss = initialCss,
			inlineInitConfigJson = inlineInitConfigJson,
		)
	}

	/**
	 * Runs the expensive DOM work (HTML parse, lazy-image normalization, sanitization, link
	 * absolutization, and block numbering/measuring) once, returning a clean document without
	 * per-open CSP, user stylesheet, or reader script.
	 */
	fun sanitizeAndNumber(rawHtml: String, remotePageUrl: String? = null): SanitizedChapter {
		val doc = Jsoup.parse(normalizeNewlines(rawHtml))
		doc.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)
		if (remotePageUrl != null) {
			// Before the sanitizing, so that an address moved into place is checked like any other. Scripts are
			// taken out below, so the site's own lazy loader never runs and would leave its placeholders
			LazyImages.normalize(doc)
		}
		sanitize(doc)
		if (remotePageUrl != null) {
			absolutizeLinks(doc, remotePageUrl)
		}
		val lengths = numberBlocks(doc, measureLengths = true)
		return SanitizedChapter(
			html = doc.html(),
			blockLengths = lengths,
			publicUrl = remotePageUrl.orEmpty(),
		)
	}

	/**
	 * Wraps an already-[SanitizedChapter] with the current CSP (using a fresh [nonce]), viewport,
	 * base/user styles, and reader script via fast string assembly (no Jsoup parse).
	 */
	fun assemble(
		sanitized: SanitizedChapter,
		nonce: String = newNonce(),
		isRemote: Boolean = false,
		initialCss: String = "",
		inlineInitConfigJson: String? = null,
	): PreparedChapter {
		val baseHtml = sanitized.html
		val cspMeta = "<meta http-equiv=\"Content-Security-Policy\" content=\"${escapeAttr(contentSecurityPolicy(nonce, isRemote))}\">"
		val safeCss = initialCss.replace("</style", "<\\/style", ignoreCase = true)
		val headTail = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no\">" +
			"<style id=\"kr-base\">html{visibility:hidden}img,svg,video{max-width:100%;height:auto}</style>" +
			"<style id=\"$USER_STYLE_ID\">$safeCss</style>"
		val initCall = if (inlineInitConfigJson != null) {
			val safeJson = inlineInitConfigJson
				.replace("</", "<\\/")
				.replace("<!--", "<\\!--")
			"\nwindow.KR&&window.KR.init($safeJson);"
		} else {
			""
		}
		val scriptTag = "<script nonce=\"$nonce\">${TextReaderScript.SOURCE}$initCall</script>"

		val headOpenEnd = findTagOpenEnd(baseHtml, "<head")
		val headClose = baseHtml.indexOf("</head>", ignoreCase = true)
		val bodyClose = baseHtml.lastIndexOf("</body>", ignoreCase = true)

		val assembled = if (headOpenEnd >= 0 && headClose >= headOpenEnd && bodyClose >= headClose) {
			val sb = StringBuilder(baseHtml.length + cspMeta.length + headTail.length + scriptTag.length + 16)
			sb.append(baseHtml, 0, headOpenEnd)
			sb.append(cspMeta)
			sb.append(baseHtml, headOpenEnd, headClose)
			sb.append(headTail)
			sb.append(baseHtml, headClose, bodyClose)
			sb.append(scriptTag)
			sb.append(baseHtml, bodyClose, baseHtml.length)
			sb.toString()
		} else {
			// Fallback for any malformed fragment missing head/body tags
			val doc = Jsoup.parse(baseHtml)
			doc.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)
			addHeadParts(doc, nonce, isRemote, safeCss)
			addScript(doc, nonce, initCall)
			doc.html()
		}
		return PreparedChapter(assembled, sanitized.blockLengths.size.coerceAtLeast(1), sanitized.blockLengths)
	}

	/**
	 * Injects initial user CSS and an inline `KR.init(config)` call into an already-prepared HTML
	 * string so the WebView styles and positions the page on its very first render pass.
	 */
	fun injectInitialState(
		preparedHtml: String,
		initialCss: String,
		inlineInitConfigJson: String,
	): String {
		val safeCss = initialCss.replace("</style", "<\\/style", ignoreCase = true)
		val safeJson = inlineInitConfigJson
			.replace("</", "<\\/")
			.replace("<!--", "<\\!--")
		val emptyStyle = "<style id=\"$USER_STYLE_ID\"></style>"
		var out = preparedHtml
		val styleIdx = out.indexOf(emptyStyle)
		if (styleIdx >= 0) {
			out = buildString(out.length + safeCss.length) {
				append(out, 0, styleIdx + "<style id=\"$USER_STYLE_ID\">".length)
				append(safeCss)
				append(out, styleIdx + "<style id=\"$USER_STYLE_ID\">".length, out.length)
			}
		}
		val scriptEnd = out.lastIndexOf("</script>")
		if (scriptEnd >= 0) {
			val initCall = "\nwindow.KR&&window.KR.init($safeJson);"
			out = buildString(out.length + initCall.length) {
				append(out, 0, scriptEnd)
				append(initCall)
				append(out, scriptEnd, out.length)
			}
		}
		return out
	}

	private fun findTagOpenEnd(html: String, tagPrefix: String): Int {
		var idx = html.indexOf(tagPrefix, ignoreCase = true)
		while (idx >= 0) {
			val nextIdx = idx + tagPrefix.length
			if (nextIdx < html.length) {
				val ch = html[nextIdx]
				if (ch == '>' || ch.isWhitespace()) {
					val close = html.indexOf('>', nextIdx)
					if (close >= 0) return close + 1
				}
			}
			idx = html.indexOf(tagPrefix, nextIdx, ignoreCase = true)
		}
		return -1
	}

	private fun escapeAttr(value: String): String = value
		.replace("&", "&amp;")
		.replace("\"", "&quot;")

	/**
	 * The text of every reading block of a chapter, in block order: entry `n` is the text the page's block `n` has as
	 * its textContent, because the chapter goes through the same cleaning and numbering as in [prepare]. Search finds its
	 * places with this, so the offsets it reports are the ones the script uses.
	 */
	fun blockTexts(rawHtml: String): List<String> {
		val doc = Jsoup.parse(normalizeNewlines(rawHtml))
		// Only remove non-content elements; attribute sanitization is unnecessary for plain-text extraction.
		doc.select(REMOVED).remove()
		val blocks = collectNumberedBlocks(doc)
		val texts = ArrayList<String>(blocks.size)
		for (element in blocks) {
			texts.add(textContent(element))
		}
		return texts
	}

	/**
	 * A browser turns every line break of its input into a single `\n`; Jsoup keeps them as they are, which would put
	 * the offsets of a search result one character off for each line break before it.
	 */
	private fun normalizeNewlines(html: String): String =
		if (html.indexOf('\r') < 0) html else html.replace("\r\n", "\n").replace('\r', '\n')

	/** What the browser calls textContent: every text node below, as it is, and no line breaks for `br`. */
	private fun textContent(element: Element): String {
		val sb = StringBuilder()
		fun visit(node: org.jsoup.nodes.Node) {
			when (node) {
				is org.jsoup.nodes.TextNode -> sb.append(node.getWholeText())
				is DataNode -> sb.append(node.getWholeData())
				is Element -> node.childNodes().forEach { visit(it) }
				else -> Unit
			}
		}
		visit(element)
		return sb.toString()
	}

	/**
	 * A remote chapter may show pictures from the web, but nothing else from it: no style sheets, fonts or scripts. The
	 * WebView client still only serves the pictures, and only for GET; this is the second lock. The one font it may use
	 * is the reader's own, which is served from the book's reserved address and from nowhere else.
	 */
	fun contentSecurityPolicy(nonce: String, isRemote: Boolean = false): String = if (isRemote) {
		"default-src 'none'; script-src 'nonce-$nonce'; img-src https: http: data:; " +
			"style-src data: 'unsafe-inline'; font-src $BOOK_ORIGIN data:; base-uri 'none'; form-action 'none'"
	} else {
		"default-src 'none'; script-src 'nonce-$nonce'; " +
			"img-src $BOOK_ORIGIN data:; style-src $BOOK_ORIGIN data: 'unsafe-inline'; font-src $BOOK_ORIGIN data:; " +
			"base-uri 'none'; form-action 'none'"
	}

	private fun sanitize(doc: Document) {
		doc.select(REMOVED).remove()
		var toRemove: MutableList<String>? = null
		for (element in doc.getAllElements()) {
			val attrs = element.attributes()
			if (attrs.isEmpty) continue
			toRemove?.clear()
			for (attribute in attrs) {
				val key = attribute.key.lowercase()
				if (key.startsWith("on") || key == "autoplay" || (key in URL_ATTRIBUTES && isScriptUrl(attribute.value))) {
					if (toRemove == null) toRemove = ArrayList(2)
					toRemove.add(attribute.key)
				}
			}
			if (toRemove != null) {
				for (key in toRemove) {
					element.removeAttr(key)
				}
			}
		}
	}

	/** What a site leaves relative would resolve against the reader's own address; make it point at the site. */
	private fun absolutizeLinks(doc: Document, base: String) {
		for (element in doc.select("[src], [href], [poster], [srcset]")) {
			for (name in arrayOf("src", "href", "poster")) {
				if (element.hasAttr(name)) {
					element.attr(name, RemoteText.absolutize(base, element.attr(name)))
				}
			}
			if (element.hasAttr("srcset")) {
				element.attr("srcset", RemoteText.absolutizeSrcSet(base, element.attr("srcset")))
			}
		}
	}

	/** Browsers ignore whitespace and control characters inside the scheme, so an attacker can hide behind them. */
	private fun isScriptUrl(value: String): Boolean {
		val compact = value.filter { it.code > 32 && it.code != 127 }.lowercase()
		return compact.startsWith("javascript:") || compact.startsWith("vbscript:")
	}

	/**
	 * Numbers reading blocks in O(N) time and returns each block's textContent length (or an empty
	 * array when [measureLengths] is false). Never less than 1 block.
	 */
	private fun numberBlocks(doc: Document, measureLengths: Boolean): IntArray {
		val blocks = collectNumberedBlocks(doc)
		if (!measureLengths) {
			return IntArray(0)
		}
		return IntArray(blocks.size) { textContentLength(blocks[it]) }
	}

	private fun collectNumberedBlocks(doc: Document): List<Element> {
		val body = doc.body()
		val hasBlockDescendant = IdentityHashMap<Element, Boolean>()
		fun markHasBlock(element: Element): Boolean {
			var found = false
			for (child in element.children()) {
				val childHas = markHasBlock(child)
				if (child.normalName() in BLOCK_TAGS || childHas) {
					found = true
				}
			}
			if (found) {
				hasBlockDescendant[element] = true
			}
			return found
		}
		markHasBlock(body)

		val blocks = ArrayList<Element>()
		fun visit(element: Element) {
			for (child in element.children()) {
				val tag = child.normalName()
				val isBlock = tag in BLOCK_TAGS ||
					(tag in CONTAINER_TAGS && !hasBlockDescendant.containsKey(child) && hasText(child))
				if (isBlock) {
					child.attr(BLOCK_ATTR, blocks.size.toString())
					blocks.add(child)
				} else {
					visit(child)
				}
			}
		}
		visit(body)
		if (blocks.isEmpty()) {
			body.attr(BLOCK_ATTR, "0")
			blocks.add(body)
		}
		return blocks
	}

	private fun textContentLength(element: Element): Int {
		var total = 0
		fun visit(node: org.jsoup.nodes.Node) {
			when (node) {
				is org.jsoup.nodes.TextNode -> total += node.getWholeText().length
				is DataNode -> total += node.getWholeData().length
				is Element -> {
					val children = node.childNodes()
					for (i in 0 until children.size) {
						visit(children[i])
					}
				}
				else -> Unit
			}
		}
		visit(element)
		return total
	}

	// Direct text is what the brief asks for; text in a span of the div is the same thing to a reader
	private fun hasText(element: Element): Boolean {
		fun visit(node: org.jsoup.nodes.Node): Boolean = when (node) {
			is org.jsoup.nodes.TextNode -> !node.isBlank
			is Element -> {
				val children = node.childNodes()
				var found = false
				for (i in 0 until children.size) {
					if (visit(children[i])) {
						found = true
						break
					}
				}
				found
			}
			else -> false
		}
		return visit(element)
	}

	private fun addHeadParts(doc: Document, nonce: String, isRemote: Boolean, initialCss: String = "") {
		val head = doc.head()
		head.prependElement("meta")
			.attr("http-equiv", "Content-Security-Policy")
			.attr("content", contentSecurityPolicy(nonce, isRemote))
		head.appendElement("meta")
			.attr("name", "viewport")
			.attr("content", "width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no")
		// Hidden until the script has placed the reader, so that the page does not flash at the wrong place
		head.appendElement("style").attr("id", "kr-base").appendChild(
			DataNode("html{visibility:hidden}img,svg,video{max-width:100%;height:auto}"),
		)
		val userStyle = head.appendElement("style").attr("id", USER_STYLE_ID)
		if (initialCss.isNotEmpty()) {
			userStyle.appendChild(DataNode(initialCss))
		}
	}

	private fun addScript(doc: Document, nonce: String, initCall: String = "") {
		doc.body().appendElement("script").attr("nonce", nonce).appendChild(DataNode(TextReaderScript.SOURCE + initCall))
	}

	internal fun newNonce(): String {
		val bytes = ByteArray(16)
		SecureRandom().nextBytes(bytes)
		return bytes.joinToString("") { "%02x".format(it) }
	}
}
