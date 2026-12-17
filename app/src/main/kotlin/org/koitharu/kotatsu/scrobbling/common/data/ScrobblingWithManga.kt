package org.koitharu.kotatsu.scrobbling.common.data

import androidx.room.ColumnInfo

data class ScrobblingWithManga(
	@ColumnInfo(name = "scrobbler") val scrobbler: Int,
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "target_id") val targetId: Long,
	@ColumnInfo(name = "status") val status: String?,
	@ColumnInfo(name = "chapter") val chapter: Int,
	@ColumnInfo(name = "rating") val rating: Float,
	@ColumnInfo(name = "title") val title: String,
	@ColumnInfo(name = "cover_url") val coverUrl: String,
	@ColumnInfo(name = "source") val source: String,
)
