package org.koitharu.kotatsu.reader.text.highlight

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import org.koitharu.kotatsu.core.db.entity.MangaEntity

/**
 * A stretch of a book's text the reader marked, with the note they may have written. It runs from a character of one
 * block to a character of another (the same numbering the reading position and the bookmarks use), and keeps the quoted
 * words so that the list stays readable even if the book changes.
 */
@Entity(
	tableName = "text_highlights",
	indices = [Index(value = ["manga_id", "chapter_id"])],
	foreignKeys = [
		ForeignKey(
			entity = MangaEntity::class,
			parentColumns = ["manga_id"],
			childColumns = ["manga_id"],
			onDelete = ForeignKey.CASCADE,
		),
	],
)
data class TextHighlightEntity(
	@PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0L,
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "chapter_id") val chapterId: Long,
	@ColumnInfo(name = "start_block") val startBlock: Int,
	@ColumnInfo(name = "start_offset") val startOffset: Int,
	@ColumnInfo(name = "end_block") val endBlock: Int,
	@ColumnInfo(name = "end_offset") val endOffset: Int,
	/** The place of the colour in [HighlightPalette], not a colour value, so that the look follows the reader's theme. */
	@ColumnInfo(name = "color") val color: Int,
	@ColumnInfo(name = "note") val note: String?,
	@ColumnInfo(name = "quote") val quote: String,
	@ColumnInfo(name = "created_at") val createdAt: Long,
)
