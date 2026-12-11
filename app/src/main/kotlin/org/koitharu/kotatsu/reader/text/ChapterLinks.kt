package org.koitharu.kotatsu.reader.text

import java.net.URLDecoder
import java.util.Locale

/**
 * Tells a link in a chapter of a novel that leads to another chapter of the same title from any other link. Chapters
 * are known by their public addresses (see [ChapterAddress]); addresses are compared after being brought to one form, so
 * that `http` and `https`, a trailing slash and the letters of the host's name do not matter, and a fragment is not part
 * of the address but the place to go to in the chapter.
 *
 * @param chapters each chapter's id and its public address; the first of two with the same address is the one found
 */
class ChapterLinkMatcher(chapters: List<Pair<Long, String>>) {

	/** The chapter a link leads to and, if the link names one, the place in it (still percent-encoded as written). */
	data class Match(val chapterId: Long, val fragment: String?)

	private val byAddress: Map<String, Long> = buildMap {
		for ((id, address) in chapters) {
			val key = normalize(address) ?: continue
			putIfAbsent(key, id)
		}
	}

	val isEmpty: Boolean get() = byAddress.isEmpty()

	fun find(link: String): Match? {
		val key = normalize(link) ?: return null
		val id = byAddress[key] ?: return null
		return Match(id, fragmentOf(link))
	}

	companion object {

		private val ADDRESS = Regex("^(https?)://([^/?#]*)([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$", RegexOption.IGNORE_CASE)

		/**
		 * The comparable form of a web address: host in lower case without a default port, the path with its dots folded
		 * away, its escapes undone and no trailing slash, and the query as it is. Null for anything that is not an
		 * http or https address.
		 */
		fun normalize(address: String): String? {
			val m = ADDRESS.matchEntire(address.trim()) ?: return null
			val authority = m.groupValues[2]
			if (authority.isEmpty()) {
				return null
			}
			val host = authority.substringAfterLast('@').lowercase(Locale.ROOT)
				.removeSuffix(":80").removeSuffix(":443")
			if (host.isEmpty()) {
				return null
			}
			val segments = ArrayList<String>()
			for (raw in m.groupValues[3].split('/')) {
				when (val segment = decode(raw)) {
					"", "." -> Unit
					".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
					else -> segments.add(segment)
				}
			}
			val query = m.groupValues[4]
			return host + "/" + segments.joinToString("/") + if (query.isEmpty()) "" else "?" + decode(query)
		}

		/** The fragment of an address, as written, or null when it has none or an empty one. */
		fun fragmentOf(address: String): String? {
			val i = address.indexOf('#')
			return if (i < 0) null else address.substring(i + 1).takeIf { it.isNotEmpty() }
		}

		// A plus in an address is a plus, not a space
		private fun decode(text: String): String = try {
			URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
		} catch (e: IllegalArgumentException) {
			text
		}
	}
}
