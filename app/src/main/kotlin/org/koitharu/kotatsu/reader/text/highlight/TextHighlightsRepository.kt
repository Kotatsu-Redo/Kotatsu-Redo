package org.koitharu.kotatsu.reader.text.highlight

import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

/** The highlights and notes of books. They are the reader's own act, so they are kept in incognito mode too. */
@Reusable
class TextHighlightsRepository @Inject constructor(
	private val db: MangaDatabase,
) {

	private val dao get() = db.getTextHighlightDao()

	fun observe(mangaId: Long): Flow<List<TextHighlight>> =
		dao.observe(mangaId).map { list -> list.map { it.toHighlight() } }

	/** Stores a new highlight; the title is saved first when it is not yet, as the database wants it for the link. */
	suspend fun add(manga: Manga, draft: TextHighlightDraft, createdAt: Long): Long = db.withTransaction {
		val tags = manga.tags.toEntities()
		db.getTagsDao().upsert(tags)
		db.getMangaDao().upsert(manga.toEntity(), tags)
		dao.insert(
			TextHighlightEntity(
				mangaId = manga.id,
				chapterId = draft.chapterId,
				startBlock = draft.startBlock,
				startOffset = draft.startOffset,
				endBlock = draft.endBlock,
				endOffset = draft.endOffset,
				color = HighlightPalette.normalize(draft.color),
				note = draft.note?.trim()?.takeIf { it.isNotEmpty() },
				quote = draft.quote,
				createdAt = createdAt,
			),
		)
	}

	suspend fun setColor(id: Long, color: Int) = dao.setColor(id, HighlightPalette.normalize(color))

	suspend fun setNote(id: Long, note: String?) = dao.setNote(id, note?.trim()?.takeIf { it.isNotEmpty() })

	suspend fun delete(id: Long) = dao.delete(id)
}

/** What the page reports of a selection, with the colour and the note the reader chose for it. */
data class TextHighlightDraft(
	val chapterId: Long,
	val startBlock: Int,
	val startOffset: Int,
	val endBlock: Int,
	val endOffset: Int,
	val quote: String,
	val color: Int = HighlightPalette.DEFAULT,
	val note: String? = null,
)
