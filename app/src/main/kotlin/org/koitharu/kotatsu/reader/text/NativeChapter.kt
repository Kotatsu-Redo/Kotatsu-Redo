package org.koitharu.kotatsu.reader.text

import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.koitharu.kotatsu.core.util.LazyImages
import java.util.IdentityHashMap

enum class BlockKind {
	PARAGRAPH,
	HEADING_1,
	HEADING_2,
	HEADING_3,
	LIST_ITEM,
	BLOCKQUOTE,
	PREFORMATTED,
	HR,
	IMAGE,
}

data class InlineStyleSpan(
	val start: Int,
	val end: Int,
	val kind: Kind,
	val href: String? = null,
	val linkType: String? = null,
	val linkRole: String? = null,
	val rubyText: String? = null,
) {
	enum class Kind {
		BOLD,
		ITALIC,
		UNDERLINE,
		STRIKE,
		CODE,
		SUPERSCRIPT,
		SUBSCRIPT,
		LINK,
		RUBY,
	}
}

data class NativeBlock(
	val index: Int,
	val kind: BlockKind,
	val text: String,
	val spans: List<InlineStyleSpan> = emptyList(),
	val images: List<String> = emptyList(),
	val anchorIds: Set<String> = emptySet(),
	val centered: Boolean = false,
)

data class NativeFootnoteTarget(
	val blockIndex: Int,
	val target: Footnotes.Target,
	val text: String,
)

data class NativeChapter(
	val blocks: List<NativeBlock>,
	val blockLengths: IntArray,
	val language: String?,
	val anchorToBlock: Map<String, Int>,
	val footnotesById: Map<String, NativeFootnoteTarget>,
) {
	val blockCount: Int get() = blocks.size.coerceAtLeast(1)
}

/**
 * Parses sanitized or raw chapter XHTML directly into native [NativeBlock]s in a single O(N) pass
 * without any WebView or HTML re-serialization.
 *
 * Block indices match [ChapterHtml] block numbering so saved History positions, Bookmarks,
 * Highlights, and [BookSearcher] hits stay 1:1 compatible.
 */
object NativeChapterParser {

	private val BLOCK_TAGS = setOf(
		"p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "pre", "figure", "table", "dt", "dd", "hr",
	)
	private val CONTAINER_TAGS = setOf("div", "section")
	private val REMOVED_TAGS = setOf(
		"script", "noscript", "iframe", "object", "embed", "form", "input", "button", "select", "textarea", "style",
	)
	private val LINE_BREAK_TAGS = setOf("br", "p", "div", "tr", "li", "h1", "h2", "h3", "h4", "h5", "h6", "dt", "dd")

	fun parse(
		rawHtml: String,
		remotePageUrl: String? = null,
		entryPath: String? = null,
	): NativeChapter {
		val normalized = if (rawHtml.indexOf('\r') < 0) {
			rawHtml
		} else {
			rawHtml.replace("\r\n", "\n").replace('\r', '\n')
		}
		val doc = Jsoup.parse(normalized)
		if (remotePageUrl != null) {
			LazyImages.normalize(doc)
		}
		val language = doc.selectFirst("html")?.let { html ->
			html.attr("lang").ifBlank { html.attr("xml:lang") }.takeIf { it.isNotBlank() }
		}

		val body = doc.body()
		val blockElements = collectBlocks(body)
		val blocks = ArrayList<NativeBlock>(blockElements.size)
		val blockLengths = IntArray(blockElements.size)
		val anchorToBlock = HashMap<String, Int>()
		val referencedFragments = HashSet<String>()

		for (i in blockElements.indices) {
			val el = blockElements[i]
			val block = buildBlock(
				index = i,
				element = el,
				remotePageUrl = remotePageUrl,
				entryPath = entryPath,
				referencedFragments = referencedFragments,
			)
			blocks.add(block)
			blockLengths[i] = block.text.length
			for (anchor in block.anchorIds) {
				anchorToBlock.putIfAbsent(anchor, i)
			}
		}

		val footnotesById = extractFootnotes(doc, referencedFragments, anchorToBlock)
		return NativeChapter(
			blocks = blocks,
			blockLengths = blockLengths,
			language = language,
			anchorToBlock = anchorToBlock,
			footnotesById = footnotesById,
		)
	}

	private fun collectBlocks(body: Element): List<Element> {
		val hasBlockDescendant = IdentityHashMap<Element, Boolean>()
		fun markHasBlock(element: Element): Boolean {
			var found = false
			for (child in element.children()) {
				val tag = child.normalName()
				if (tag in REMOVED_TAGS) continue
				val childHas = markHasBlock(child)
				if (tag in BLOCK_TAGS || childHas) {
					found = true
				}
			}
			if (found) {
				hasBlockDescendant[element] = true
			}
			return found
		}
		markHasBlock(body)

		val result = ArrayList<Element>()
		fun visit(element: Element) {
			for (child in element.children()) {
				val tag = child.normalName()
				if (tag in REMOVED_TAGS) continue
				val isBlock = tag in BLOCK_TAGS ||
					(tag in CONTAINER_TAGS && !hasBlockDescendant.containsKey(child) && (hasText(child) || hasMedia(child)))
				if (isBlock) {
					result.add(child)
				} else {
					visit(child)
				}
			}
		}
		visit(body)
		if (result.isEmpty()) {
			result.add(body)
		}
		return result
	}

	private fun buildBlock(
		index: Int,
		element: Element,
		remotePageUrl: String?,
		entryPath: String?,
		referencedFragments: MutableSet<String>,
	): NativeBlock {
		val tag = element.normalName()
		val preserveWhitespace = tag == "pre"
		val sb = StringBuilder()
		val spans = ArrayList<InlineStyleSpan>()
		val images = ArrayList<String>()
		val anchors = HashSet<String>()

		fun recordAnchors(el: Element) {
			val id = el.id().trim()
			if (id.isNotEmpty()) anchors.add(id)
			val name = el.attr("name").trim()
			if (name.isNotEmpty()) anchors.add(name)
		}

		fun appendText(raw: String) {
			if (raw.isEmpty()) return
			if (preserveWhitespace) {
				sb.append(raw)
				return
			}
			var lastWasSpace = sb.isEmpty() || sb[sb.length - 1] == ' ' || sb[sb.length - 1] == '\n'
			for (c in raw) {
				if (c == '\n' || c == '\r' || c == '\t' || c == ' ') {
					if (!lastWasSpace) {
						sb.append(' ')
						lastWasSpace = true
					}
				} else {
					sb.append(c)
					lastWasSpace = false
				}
			}
		}

		fun appendNewline() {
			// Trim trailing space before a line break
			while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
				sb.setLength(sb.length - 1)
			}
			if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
				sb.append('\n')
			}
		}

		fun visit(node: Node, isRoot: Boolean) {
			when (node) {
				is TextNode -> appendText(node.getWholeText())
				is DataNode -> if (preserveWhitespace) sb.append(node.getWholeData())
				is Element -> {
					val nodeTag = node.normalName()
					if (nodeTag in REMOVED_TAGS) return
					recordAnchors(node)
					if (nodeTag == "img") {
						resolveImageSrc(node.attr("src"), remotePageUrl, entryPath)?.let { images.add(it) }
						return
					}
					if (nodeTag == "image") {
						val href = node.attr("xlink:href").ifBlank { node.attr("href") }
						resolveImageSrc(href, remotePageUrl, entryPath)?.let { images.add(it) }
						return
					}
					if (nodeTag == "br") {
						appendNewline()
						return
					}
					if (nodeTag == "rp") {
						return
					}
					if (nodeTag == "ruby") {
						// Parse <ruby> base segments paired with their <rt> annotations (ignoring <rp> fallbacks)
						var segStart = sb.length
						val children = node.childNodes()
						for (i in 0 until children.size) {
							val child = children[i]
							if (child is Element) {
								val childTag = child.normalName()
								if (childTag == "rp") continue
								if (childTag == "rt") {
									val rt = child.text().trim()
									val segEnd = sb.length
									if (rt.isNotEmpty() && segEnd > segStart) {
										spans.add(
											InlineStyleSpan(
												start = segStart,
												end = segEnd,
												kind = InlineStyleSpan.Kind.RUBY,
												rubyText = rt,
											),
										)
									}
									segStart = sb.length
									continue
								}
							}
							visit(child, isRoot = false)
						}
						return
					}
					if (!isRoot && nodeTag in LINE_BREAK_TAGS && sb.isNotEmpty()) {
						appendNewline()
					}
					val start = sb.length
					val children = node.childNodes()
					for (i in 0 until children.size) {
						visit(children[i], isRoot = false)
					}
					val end = sb.length
					if (end > start) {
						when (nodeTag) {
							"b", "strong" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.BOLD))
							"i", "em", "cite", "dfn" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.ITALIC))
							"u", "ins" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.UNDERLINE))
							"s", "del", "strike" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.STRIKE))
							"code", "kbd", "samp", "tt" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.CODE))
							"sup" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.SUPERSCRIPT))
							"sub" -> spans.add(InlineStyleSpan(start, end, InlineStyleSpan.Kind.SUBSCRIPT))
							"a" -> {
								val rawHref = node.attr("href").trim()
								if (rawHref.isNotEmpty() && !isScriptUrl(rawHref)) {
									if (rawHref.startsWith('#') && rawHref.length > 1) {
										referencedFragments.add(Footnotes.decodeFragment(rawHref.substring(1)))
									}
									val resolved = resolveLinkHref(rawHref, remotePageUrl, entryPath)
									spans.add(
										InlineStyleSpan(
											start = start,
											end = end,
											kind = InlineStyleSpan.Kind.LINK,
											href = resolved,
											linkType = node.attr("epub:type").takeIf { it.isNotBlank() },
											linkRole = node.attr("role").takeIf { it.isNotBlank() },
										),
									)
								}
							}
						}
					}
					if (!isRoot && nodeTag == "td" && sb.isNotEmpty() && sb[sb.length - 1] != '\n') {
						sb.append("  ")
					}
				}
			}
		}

		visit(element, isRoot = true)
		// Trim trailing spaces/newlines cleanly while keeping span bounds valid
		if (!preserveWhitespace) {
			while (sb.isNotEmpty() && (sb[sb.length - 1] == ' ' || sb[sb.length - 1] == '\n')) {
				sb.setLength(sb.length - 1)
			}
		}
		val text = sb.toString()
		val clampedSpans = if (spans.isEmpty()) {
			emptyList()
		} else {
			spans.mapNotNull { s ->
				val st = s.start.coerceIn(0, text.length)
				val en = s.end.coerceIn(st, text.length)
				if (en > st) s.copy(start = st, end = en) else null
			}
		}

		val kind = when {
			tag == "hr" -> BlockKind.HR
			tag == "h1" -> BlockKind.HEADING_1
			tag == "h2" -> BlockKind.HEADING_2
			tag == "h3" || tag == "h4" || tag == "h5" || tag == "h6" -> BlockKind.HEADING_3
			tag == "li" -> BlockKind.LIST_ITEM
			tag == "blockquote" -> BlockKind.BLOCKQUOTE
			tag == "pre" -> BlockKind.PREFORMATTED
			text.isEmpty() && images.isNotEmpty() -> BlockKind.IMAGE
			else -> BlockKind.PARAGRAPH
		}

		val centered = isCentered(element, kind)

		return NativeBlock(
			index = index,
			kind = kind,
			text = text,
			spans = clampedSpans,
			images = images,
			anchorIds = anchors,
			centered = centered,
		)
	}

	private fun isCentered(element: Element, kind: BlockKind): Boolean {
		if (kind == BlockKind.HEADING_1 || kind == BlockKind.HEADING_2 || kind == BlockKind.IMAGE) {
			return true
		}
		val align = element.attr("align").lowercase()
		if (align == "center") return true
		val style = element.attr("style").lowercase()
		if (style.contains("text-align") && style.contains("center")) return true
		val cls = element.className().lowercase()
		if (cls.contains("center")) return true
		return false
	}

	private fun extractFootnotes(
		doc: Document,
		referencedFragments: Set<String>,
		anchorToBlock: Map<String, Int>,
	): Map<String, NativeFootnoteTarget> {
		if (referencedFragments.isEmpty()) return emptyMap()
		val result = HashMap<String, NativeFootnoteTarget>(referencedFragments.size)
		for (fragment in referencedFragments) {
			val el = doc.getElementById(fragment)
				?: doc.select("a[name]").firstOrNull { it.attr("name") == fragment }
				?: continue
			val holder = Footnotes.container(el)
			val html = holder.outerHtml()
			if (html.length > Footnotes.MAX_HTML_LENGTH) continue
			val text = Footnotes.textOfHtml(html)
			if (text.isEmpty()) continue
			val target = Footnotes.Target(
				epubType = el.attr("epub:type").ifBlank { holder.attr("epub:type") },
				role = el.attr("role").ifBlank { holder.attr("role") },
				id = el.id().ifBlank { holder.id() },
				className = "${el.className()} ${holder.className()}".trim(),
				textLength = holder.text().trim().length,
			)
			val blockIndex = anchorToBlock[fragment] ?: 0
			result[fragment] = NativeFootnoteTarget(blockIndex = blockIndex, target = target, text = text)
		}
		return result
	}

	private fun resolveImageSrc(raw: String, remotePageUrl: String?, entryPath: String?): String? {
		val trimmed = raw.trim()
		if (trimmed.isEmpty() || isScriptUrl(trimmed)) return null
		if (trimmed.startsWith("data:", ignoreCase = true)) return trimmed
		if (remotePageUrl != null) {
			return RemoteText.absolutize(remotePageUrl, trimmed)
		}
		if (entryPath != null) {
			return resolveRelativeZipPath(entryPath, trimmed.substringBefore('#').substringBefore('?'))
		}
		return trimmed
	}

	private fun resolveLinkHref(raw: String, remotePageUrl: String?, entryPath: String?): String {
		if (raw.startsWith('#')) {
			return when {
				remotePageUrl != null -> RemoteText.PAGE_URL + raw
				entryPath != null -> BookPaths.entryUrl(entryPath) + raw
				else -> raw
			}
		}
		if (remotePageUrl != null) {
			return RemoteText.absolutize(remotePageUrl, raw)
		}
		if (entryPath != null) {
			val lower = raw.lowercase()
			if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) {
				return raw
			}
			val fragIdx = raw.indexOf('#')
			val pathPart = if (fragIdx >= 0) raw.substring(0, fragIdx) else raw
			val fragPart = if (fragIdx >= 0) raw.substring(fragIdx) else ""
			val resolvedEntry = resolveRelativeZipPath(entryPath, pathPart.substringBefore('?'))
			return BookPaths.entryUrl(resolvedEntry) + fragPart
		}
		return raw
	}

	private fun resolveRelativeZipPath(baseEntry: String, relative: String): String {
		val cleanRel = relative.replace('\\', '/')
		if (cleanRel.startsWith('/')) {
			return normalizeZipSegments(cleanRel.trimStart('/'))
		}
		val dir = baseEntry.replace('\\', '/').substringBeforeLast('/', "")
		val combined = if (dir.isEmpty()) cleanRel else "$dir/$cleanRel"
		return normalizeZipSegments(combined)
	}

	private fun normalizeZipSegments(path: String): String {
		val stack = ArrayDeque<String>()
		for (part in path.split('/')) {
			when {
				part.isEmpty() || part == "." -> Unit
				part == ".." -> if (stack.isNotEmpty()) stack.removeLast()
				else -> stack.addLast(part)
			}
		}
		return stack.joinToString("/")
	}

	private fun isScriptUrl(value: String): Boolean {
		val compact = value.filter { it.code > 32 && it.code != 127 }.lowercase()
		return compact.startsWith("javascript:") || compact.startsWith("vbscript:")
	}

	private fun hasText(element: Element): Boolean {
		fun visit(node: Node): Boolean = when (node) {
			is TextNode -> !node.isBlank
			is Element -> {
				if (node.normalName() in REMOVED_TAGS) false
				else {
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
			}
			else -> false
		}
		return visit(element)
	}

	private fun hasMedia(element: Element): Boolean {
		fun visit(node: Node): Boolean = when (node) {
			is Element -> {
				val t = node.normalName()
				if (t in REMOVED_TAGS) false
				else if (t == "img" || t == "image") true
				else {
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
			}
			else -> false
		}
		return visit(element)
	}
}
