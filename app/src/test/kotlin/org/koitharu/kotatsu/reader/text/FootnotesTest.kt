package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telling a link to a footnote from other links, and reading the note's words. */
class FootnotesTest {

	private fun target(
		type: String? = null,
		role: String? = null,
		id: String? = null,
		cls: String? = null,
		length: Int = 100,
	) = Footnotes.Target(type, role, id, cls, length)

	@Test
	fun `a link marked as a note reference is a footnote link`() {
		assertTrue(Footnotes.isNoteref("noteref", null))
		assertTrue(Footnotes.isNoteref("x noteref", null))
		assertTrue(Footnotes.isNoteref(null, "doc-noteref"))
		assertFalse(Footnotes.isNoteref("backlink", "doc-backlink"))
		assertTrue(Footnotes.isFootnoteLink("noteref", null, target(id = "x7")))
		// Whatever it is called, but there must be a note to show
		assertFalse(Footnotes.isFootnoteLink("noteref", null, target(length = 0)))
		assertFalse(Footnotes.isFootnoteLink("noteref", null, null))
	}

	@Test
	fun `a target marked as a note makes any link to it a footnote link`() {
		for (type in listOf("footnote", "endnote", "rearnote", "note")) {
			assertTrue(type, Footnotes.isFootnoteLink(null, null, target(type = type, id = "a")))
		}
		assertTrue(Footnotes.isFootnoteLink(null, null, target(role = "doc-footnote", id = "a")))
		assertTrue(Footnotes.isFootnoteLink(null, null, target(role = "doc-endnote", id = "a")))
		assertFalse(Footnotes.isFootnoteLink(null, null, target(type = "chapter", role = "doc-chapter", id = "a")))
		// Even a long one: the book says what it is
		assertTrue(Footnotes.isFootnoteLink(null, null, target(type = "footnote", length = 5000)))
	}

	@Test
	fun `a short place named like a note is a footnote for a novel`() {
		assertTrue(Footnotes.isFootnoteLink(null, null, target(id = "fn1")))
		assertTrue(Footnotes.isFootnoteLink(null, null, target(id = "fn_12")))
		assertTrue(Footnotes.isFootnoteLink(null, null, target(id = "footnote-3")))
		assertTrue(Footnotes.isFootnoteLink(null, null, target(id = "n", cls = "tl-note")))
		assertTrue(Footnotes.isFootnoteLink(null, null, target(cls = "Endnotes")))
	}

	@Test
	fun `the name guess needs a short text and a name`() {
		assertFalse(Footnotes.isFootnoteLink(null, null, target(id = "fn1", length = 1500)))
		assertTrue(Footnotes.isFootnoteLink(null, null, target(id = "fn1", length = 1499)))
		assertFalse(Footnotes.isFootnoteLink(null, null, target(id = "fn1", length = 0)))
		assertFalse(Footnotes.isFootnoteLink(null, null, target(id = "chapter2", cls = "title")))
		assertFalse(Footnotes.isFootnoteLink(null, null, target(id = "fnord")))
		assertFalse(Footnotes.isFootnoteLink(null, null, target(id = null, cls = null)))
	}

	@Test
	fun `a note is read from the document by its id`() {
		val html = "<html><body><p>Chapter</p><aside epub:type=\"footnote\" id=\"n1\"><p>First line.</p>" +
			"<p>Second   line <a epub:type=\"backlink\" href=\"c.xhtml#r1\">↩</a></p></aside></body></html>"
		val found = Footnotes.find(html, "n1")
		assertNotNull(found)
		assertEquals("First line.\nSecond line", found!!.text)
		assertEquals("footnote", found.target.epubType)
		assertTrue(Footnotes.isFootnoteLink(null, null, found.target))
	}

	@Test
	fun `a tiny anchor is replaced by the paragraph around it`() {
		val html = "<html><body><p id=\"p\"><a id=\"fn2\">2</a> The note itself, longer than the anchor.</p></body></html>"
		val found = Footnotes.find(html, "fn2")!!
		assertEquals("2 The note itself, longer than the anchor.", found.text)
		assertTrue(Footnotes.isFootnoteLink(null, null, found.target))
	}

	@Test
	fun `an empty anchor before a paragraph points at that paragraph`() {
		val html = "<html><body><div><a id=\"fn3\"></a><p>Text of the third note.</p><p>Other.</p></div></body></html>"
		val found = Footnotes.find(html, "fn3")!!
		assertEquals("Text of the third note.", found.text)
	}

	@Test
	fun `the name attribute of an anchor is found too`() {
		val html = "<html><body><p><a name=\"note5\">5</a> Old style note text.</p></body></html>"
		assertEquals("5 Old style note text.", Footnotes.find(html, "note5")!!.text)
	}

	@Test
	fun `a missing place is no note`() {
		assertNull(Footnotes.find("<html><body><p>x</p></body></html>", "nope"))
		assertNull(Footnotes.find("<html><body><p>x</p></body></html>", ""))
	}

	@Test
	fun `scripts and styles never reach the text`() {
		val html = "<html><body><aside id=\"a\" role=\"doc-footnote\">Real<script>alert(1)</script><style>p{}</style>" +
			"<img src=\"http://evil.example/x.png\"/> text</aside></body></html>"
		assertEquals("Real text", Footnotes.find(html, "a")!!.text)
		assertEquals("Real text", Footnotes.textOfHtml("<aside>Real<script>alert(1)</script> text</aside>"))
	}

	@Test
	fun `markup from the page is reduced to its lines`() {
		val text = Footnotes.textOfHtml("<li id=\"fn1\"><p>One<br>two</p><p>three  <i>four</i></p></li>")
		assertEquals("One\ntwo\nthree four", text)
	}

	@Test
	fun `a long note is cut`() {
		val text = Footnotes.tidy("word ".repeat(2000))
		assertTrue(text.length <= Footnotes.MAX_TEXT_LENGTH + 1)
		assertTrue(text.endsWith("…"))
	}

	@Test
	fun `fragments are decoded the way a link names them`() {
		assertEquals("note 1", Footnotes.decodeFragment("note%201"))
		assertEquals("a+b", Footnotes.decodeFragment("a+b"))
		assertEquals("é", Footnotes.decodeFragment("%C3%A9"))
		assertEquals("100%", Footnotes.decodeFragment("100%"))
	}
}
