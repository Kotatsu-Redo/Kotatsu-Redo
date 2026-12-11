package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding words in a chapter's blocks, ignoring case and accents, with offsets in the original text. */
class BookSearchTest {

	private fun starts(text: String, query: String) = BookSearch.findAll(text, query).map { it.first }

	@Test
	fun `case is ignored`() {
		assertEquals(listOf(4), starts("The Dragon sleeps", "dRAGON"))
	}

	@Test
	fun `accents are ignored in the text and in the query`() {
		assertEquals(listOf(0), starts("Élève à l'école", "eleve"))
		assertEquals(listOf(0), starts("Eleve", "élève"))
		// A letter and its mark written apart is the same as one written together
		assertEquals(listOf(0), starts("élève", "eleve"))
	}

	@Test
	fun `offsets are those of the original text and cover whole letters`() {
		val text = "café crème"
		val range = BookSearch.findAll(text, "cafe").single()
		assertEquals(0, range.first)
		assertEquals(4, range.last + 1)
		assertEquals("crème", text.substring(BookSearch.findAll(text, "creme").single()))
	}

	@Test
	fun `a letter that folds to more characters keeps the offsets right`() {
		// Turkish dotted capital I lower cases to two characters; what follows must still be found where it is
		val text = "İstanbul city"
		val range = BookSearch.findAll(text, "city").single()
		assertEquals("city", text.substring(range))
	}

	@Test
	fun `white space of any kind matches a space`() {
		assertEquals(listOf(0), starts("one two", "one two"))
		assertEquals(listOf(0), starts("one\n  two", "one two"))
		assertEquals(listOf(0), starts("one two", "one   two"))
	}

	@Test
	fun `matches do not overlap and come in order`() {
		assertEquals(listOf(0, 2, 4), starts("aaaaaa", "aa"))
		assertEquals(listOf(0, 8), starts("Tea cup, tea pot".substring(0, 3) + "     tea", "tea"))
	}

	@Test
	fun `a query that is too short finds nothing`() {
		assertTrue(BookSearch.findAll("abc", "a").isEmpty())
		assertTrue(BookSearch.findAll("abc", "   ").isEmpty())
		assertFalse(BookSearch.isSearchable("a "))
		assertTrue(BookSearch.isSearchable("ab"))
	}

	@Test
	fun `blocks are searched in order and carry their number`() {
		val blocks = listOf("Nothing here", "The Wolf and the wolf", "", "wolves")
		val found = BookSearch.searchBlocks(blocks, "wolf")
		assertEquals(listOf(1 to 4, 1 to 17), found.map { it.block to it.start })
		assertEquals(listOf(8, 21), found.map { it.end })
	}

	@Test
	fun `the number of results is limited`() {
		val blocks = List(10) { "ab ab ab ab ab" }
		assertEquals(7, BookSearch.searchBlocks(blocks, "ab", limit = 7).size)
	}

	@Test
	fun `the snippet is the match with what is around it`() {
		val text = "x".repeat(100) + " the needle is here " + "y".repeat(100)
		val match = BookSearch.searchBlocks(listOf(text), "needle").single()
		assertEquals("needle", match.snippet.match)
		assertTrue(match.snippet.before.startsWith("…"))
		assertTrue(match.snippet.after.endsWith("…"))
		assertTrue(match.snippet.before.endsWith("the "))
		assertTrue(match.snippet.after.startsWith(" is here"))
	}

	@Test
	fun `a short text has no ellipsis`() {
		val match = BookSearch.searchBlocks(listOf("a needle\nin  a hay"), "needle").single()
		assertEquals("a ", match.snippet.before)
		assertEquals(" in a hay", match.snippet.after)
	}
}
