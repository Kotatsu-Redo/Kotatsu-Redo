package org.koitharu.kotatsu.bookmarks.domain

import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.reader.text.isTextBook
import java.time.Instant

data class Bookmark(
	val manga: Manga,
	val pageId: Long,
	val chapterId: Long,
	val page: Int,
	val scroll: Int,
	val imageUrl: String,
	val createdAt: Instant,
	val percent: Float,
) : ListModel {

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is Bookmark &&
			manga.id == other.manga.id &&
			chapterId == other.chapterId &&
			page == other.page
	}

	/**
	 * A bookmark of a book or novel: its place is a block and a character of a text, and its picture is the title's
	 * cover, which is not a page to be cut at that place like the picture of a manga bookmark.
	 */
	val isText: Boolean
		get() = manga.isTextBook()

	fun toMangaPage() = MangaPage(
		id = pageId,
		url = imageUrl,
		// A text bookmark's cover may have no extension to tell it by; it is a picture all the same
		preview = imageUrl.takeIf {
			it.isNotEmpty() && (isText || MimeTypes.getMimeTypeFromUrl(it)?.isImage == true)
		},
		source = manga.source,
	)
}
