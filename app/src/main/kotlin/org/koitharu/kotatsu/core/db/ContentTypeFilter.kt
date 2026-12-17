package org.koitharu.kotatsu.core.db

import android.database.DatabaseUtils.sqlEscapeString
import org.koitharu.kotatsu.core.model.BOOK_TYPE_NAME
import org.koitharu.kotatsu.core.parser.bundle.ActiveParsers
import org.koitharu.kotatsu.parsers.model.ContentType

internal const val LOCAL_BOOK_URL_CONDITION =
	"manga.source = 'LOCAL' AND (" +
		"lower(manga.url) LIKE '%.epub' OR lower(manga.url) LIKE '%.epub#%' OR lower(manga.url) LIKE '%.epub?%' OR " +
		"lower(manga.url) LIKE '%.pdf' OR lower(manga.url) LIKE '%.pdf#%' OR lower(manga.url) LIKE '%.pdf?%' OR " +
		"lower(manga.url) LIKE '%.fb2' OR lower(manga.url) LIKE '%.fb2#%' OR lower(manga.url) LIKE '%.fb2?%')"

internal fun contentTypeCondition(contentType: ContentType): String {
	val sources = ActiveParsers.sources
		.asSequence()
		.filter { it.contentType == contentType }
		.joinToString(
			prefix = "manga.source IN (",
			postfix = ")",
			transform = { sqlEscapeString(it.name) },
		)
	val bySource = sources.takeUnless { it == "manga.source IN ()" } ?: "0"
	if (contentType.name != BOOK_TYPE_NAME) {
		return bySource
	}
	// Local EPUB/PDF/FB2 files have the local source, which declares no type; they are books all the same
	return "($bySource OR ($LOCAL_BOOK_URL_CONDITION))"
}
