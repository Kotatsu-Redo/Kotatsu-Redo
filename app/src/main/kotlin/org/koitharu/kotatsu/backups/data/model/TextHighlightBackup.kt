package org.koitharu.kotatsu.backups.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.reader.text.highlight.TextHighlightEntity

/** The highlights of one title, with the title itself so that a fresh install can recreate the row they hang on. */
@Serializable
class TextHighlightBackup(
	@SerialName("manga") val manga: MangaBackup,
	@SerialName("tags") val tags: Set<TagBackup> = emptySet(),
	@SerialName("highlights") val highlights: List<Highlight>,
) {

	/** No id: it only means something in the database it came from. */
	@Serializable
	class Highlight(
		@SerialName("chapter_id") val chapterId: Long,
		@SerialName("start_block") val startBlock: Int,
		@SerialName("start_offset") val startOffset: Int,
		@SerialName("end_block") val endBlock: Int,
		@SerialName("end_offset") val endOffset: Int,
		@SerialName("color") val color: Int,
		@SerialName("note") val note: String? = null,
		@SerialName("quote") val quote: String,
		@SerialName("created_at") val createdAt: Long,
	) {

		fun toEntity(mangaId: Long) = TextHighlightEntity(
			mangaId = mangaId,
			chapterId = chapterId,
			startBlock = startBlock,
			startOffset = startOffset,
			endBlock = endBlock,
			endOffset = endOffset,
			color = color,
			note = note,
			quote = quote,
			createdAt = createdAt,
		)
	}

	constructor(manga: MangaWithTags, entities: List<TextHighlightEntity>) : this(
		manga = MangaBackup(manga.copy(tags = emptyList())),
		tags = manga.tags.mapToSet { TagBackup(it) },
		highlights = entities.map {
			Highlight(
				chapterId = it.chapterId,
				startBlock = it.startBlock,
				startOffset = it.startOffset,
				endBlock = it.endBlock,
				endOffset = it.endOffset,
				color = it.color,
				note = it.note,
				quote = it.quote,
				createdAt = it.createdAt,
			)
		},
	)

	companion object {

		/**
		 * What of [incoming] is to be added to a title that already has [existing] in the chapters concerned. A
		 * highlight is the same as another when the title, the chapter and the whole range are: the one already here
		 * stays as it is, since it may have been recoloured or annotated since the backup. Restoring twice therefore
		 * adds nothing, and neither does a backup that lists the same range twice.
		 */
		fun newOnes(
			mangaId: Long,
			existing: Collection<TextHighlightEntity>,
			incoming: Collection<Highlight>,
		): List<TextHighlightEntity> {
			val seen = existing.mapTo(HashSet()) { key(it.mangaId, it.chapterId, it.startBlock, it.startOffset, it.endBlock, it.endOffset) }
			return incoming.mapNotNull {
				val key = key(mangaId, it.chapterId, it.startBlock, it.startOffset, it.endBlock, it.endOffset)
				if (seen.add(key)) it.toEntity(mangaId) else null
			}
		}

		private fun key(mangaId: Long, chapterId: Long, sb: Int, so: Int, eb: Int, eo: Int) =
			listOf(mangaId, chapterId, sb.toLong(), so.toLong(), eb.toLong(), eo.toLong())
	}
}
