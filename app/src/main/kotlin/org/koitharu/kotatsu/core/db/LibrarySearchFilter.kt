package org.koitharu.kotatsu.core.db

import android.content.Context
import android.database.DatabaseUtils.sqlEscapeString
import org.koitharu.kotatsu.core.model.LibraryFilterFlag
import org.koitharu.kotatsu.core.model.LibraryQueryMatcher
import org.koitharu.kotatsu.core.parser.bundle.ActiveParsers
import org.koitharu.kotatsu.list.domain.ReadingProgress.Companion.PROGRESS_COMPLETED
import org.koitharu.kotatsu.search.domain.ScreenFilterLog
import java.util.Locale

/**
 * Builds the SQL predicate for library free-text filtering on History and Favourites.
 *
 * Supports multi-token AND queries (`ongoing action`, `book finished`), exclusions (`-nsfw`,
 * `-action`), multi-word phrases (`en cours`, `new chapters`, `this week`), and matches title,
 * alt title, author, genre/tag, status, content type, reading progress, storage/bookmark/highlight
 * flags, content rating, source display title, source language, recency, and favourite list name.
 */
internal fun librarySearchCondition(
	table: String,
	query: String,
	context: Context? = null,
): String {
	val parsed = LibraryQueryMatcher.parseQuery(query, context)
	if (parsed.isEmpty) {
		return "1"
	}
	val clauses = ArrayList<String>(parsed.includeTerms.size + parsed.excludeTerms.size)
	if (parsed.includeTerms.size == 1) {
		clauses.add(singleTermCondition(table, parsed.includeTerms.single(), context))
	} else if (parsed.includeTerms.size > 1) {
		val allTokensAnd = parsed.includeTerms.joinToString(separator = " AND ") { term ->
			singleTermCondition(table, term, context)
		}
		// Also match a full multi-word source name (e.g. "Library Genesis") when all terms are positive
		val fullPhrase = parsed.includeTerms.joinToString(" ")
		val fullSourceClause = sourceCondition(fullPhrase)
		val combined = if (fullSourceClause.isNotEmpty()) {
			"((${fullSourceClause.removePrefix("OR ").trim()}) OR ($allTokensAnd))"
		} else {
			"($allTokensAnd)"
		}
		clauses.add(combined)
	}
	for (excluded in parsed.excludeTerms) {
		clauses.add("NOT ${singleTermCondition(table, excluded, context)}")
	}
	val sql = clauses.joinToString(separator = " AND ")
	ScreenFilterLog.condition(table, sql)
	return sql
}

private fun singleTermCondition(
	table: String,
	term: String,
	context: Context?,
): String {
	val pattern = sqlEscapeString("%$term%")
	val sourceClause = sourceCondition(term)

	val states = LibraryQueryMatcher.matchStates(term, context)
	val stateClause = if (states.isEmpty()) {
		""
	} else {
		"OR manga.state IN (${states.joinToString(", ") { sqlEscapeString(it.name) }}) "
	}

	val types = LibraryQueryMatcher.matchContentTypes(term, context)
	val typeClause = if (types.isEmpty()) {
		""
	} else {
		types.joinToString(separator = " ") { "OR (${contentTypeCondition(it)})" } + " "
	}

	val flags = LibraryQueryMatcher.matchFlags(term, context)
	val flagClause = if (flags.isEmpty()) {
		""
	} else {
		flags.mapNotNull { flagCondition(table, it) }
			.joinToString(separator = " ") { "OR ($it)" }
			.let { if (it.isEmpty()) "" else "$it " }
	}

	val localeClause = localeSourceCondition(term)

	val categoryClause = if (table == TABLE_FAVOURITES) {
		"OR EXISTS(SELECT 1 FROM favourite_categories c WHERE c.category_id = favourites.category_id " +
			"AND c.deleted_at = 0 AND c.title LIKE $pattern)"
	} else {
		"OR EXISTS(SELECT 1 FROM favourites f LEFT JOIN favourite_categories c ON c.category_id = f.category_id " +
			"WHERE f.manga_id = history.manga_id AND f.deleted_at = 0 AND c.title LIKE $pattern)"
	}
	val tagClause = "OR EXISTS(SELECT 1 FROM manga_tags mt JOIN tags t ON t.tag_id = mt.tag_id " +
		"WHERE mt.manga_id = manga.manga_id AND t.title LIKE $pattern) "

	return "(manga.title LIKE $pattern OR manga.alt_title LIKE $pattern OR manga.author LIKE $pattern " +
		"OR manga.source LIKE $pattern $sourceClause$localeClause$stateClause$typeClause$flagClause$tagClause$categoryClause)"
}

private fun flagCondition(table: String, flag: LibraryFilterFlag): String? {
	val isFavourites = table == TABLE_FAVOURITES
	return when (flag) {
		LibraryFilterFlag.UNREAD -> if (isFavourites) {
			"NOT EXISTS(SELECT 1 FROM history h WHERE h.manga_id = favourites.manga_id AND h.deleted_at = 0 AND h.percent > 0)"
		} else {
			"history.percent <= 0"
		}

		LibraryFilterFlag.READING -> if (isFavourites) {
			"EXISTS(SELECT 1 FROM history h WHERE h.manga_id = favourites.manga_id AND h.deleted_at = 0 AND h.percent > 0 AND h.percent < $PROGRESS_COMPLETED)"
		} else {
			"history.percent > 0 AND history.percent < $PROGRESS_COMPLETED"
		}

		LibraryFilterFlag.READ_COMPLETED -> if (isFavourites) {
			"EXISTS(SELECT 1 FROM history h WHERE h.manga_id = favourites.manga_id AND h.deleted_at = 0 AND h.percent >= $PROGRESS_COMPLETED)"
		} else {
			"history.percent >= $PROGRESS_COMPLETED"
		}

		LibraryFilterFlag.NEW_CHAPTERS -> "IFNULL((SELECT chapters_new FROM tracks WHERE tracks.manga_id = manga.manga_id), 0) > 0"
		LibraryFilterFlag.DOWNLOADED -> "manga.source = 'LOCAL' OR EXISTS(SELECT 1 FROM local_index WHERE local_index.manga_id = manga.manga_id)"
		LibraryFilterFlag.PINNED -> if (isFavourites) {
			"favourites.pinned = 1"
		} else {
			"EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0 AND f.pinned = 1)"
		}

		LibraryFilterFlag.BOOKMARKED -> "EXISTS(SELECT 1 FROM bookmarks WHERE bookmarks.manga_id = manga.manga_id)"
		LibraryFilterFlag.HIGHLIGHTED -> "EXISTS(SELECT 1 FROM text_highlights WHERE text_highlights.manga_id = manga.manga_id)"
		LibraryFilterFlag.FAVOURITE -> if (isFavourites) {
			"1"
		} else {
			"EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0)"
		}

		LibraryFilterFlag.NOT_FAVOURITE -> if (isFavourites) {
			"0"
		} else {
			"NOT EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0)"
		}

		LibraryFilterFlag.NSFW -> "manga.nsfw = 1 OR manga.content_rating = 'ADULT'"
		LibraryFilterFlag.SAFE -> "manga.nsfw = 0 AND (manga.content_rating IS NULL OR manga.content_rating = 'SAFE')"
		LibraryFilterFlag.SUGGESTIVE -> "manga.content_rating = 'SUGGESTIVE'"
		LibraryFilterFlag.TODAY -> recencyCondition(isFavourites, LibraryQueryMatcher.startOfTodayMillis())
		LibraryFilterFlag.THIS_WEEK -> recencyCondition(isFavourites, LibraryQueryMatcher.weekAgoMillis())
		LibraryFilterFlag.THIS_MONTH -> recencyCondition(isFavourites, LibraryQueryMatcher.monthAgoMillis())
	}
}

private fun recencyCondition(isFavourites: Boolean, sinceMillis: Long): String = if (isFavourites) {
	"EXISTS(SELECT 1 FROM history h WHERE h.manga_id = favourites.manga_id AND h.deleted_at = 0 AND h.updated_at >= $sinceMillis)"
} else {
	"history.updated_at >= $sinceMillis"
}

private fun localeSourceCondition(term: String): String {
	val allLocales = ActiveParsers.sources
		.asSequence()
		.map { it.locale.lowercase(Locale.ROOT) }
		.filter { it.isNotEmpty() }
		.toSet()
	val matched = LibraryQueryMatcher.matchLocales(term, allLocales)
	if (matched.isEmpty()) {
		return ""
	}
	val sourceNames = ActiveParsers.sources
		.asSequence()
		.filter { it.locale.lowercase(Locale.ROOT) in matched }
		.map { sqlEscapeString(it.name) }
		.toList()
	if (sourceNames.isEmpty()) {
		return ""
	}
	return "OR manga.source IN (${sourceNames.joinToString(", ")}) "
}
