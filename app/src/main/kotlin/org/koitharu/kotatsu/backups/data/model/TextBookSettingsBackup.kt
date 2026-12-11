package org.koitharu.kotatsu.backups.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.reader.text.TextBookSettingsEntity

/** The text reader settings of one title, with the title itself so that a fresh install can recreate the row they hang on. */
@Serializable
class TextBookSettingsBackup(
	@SerialName("manga") val manga: MangaBackup,
	@SerialName("tags") val tags: Set<TagBackup>,
	// Kept as the text it was stored as: the reader's codec already copes with fields it does not know or are missing
	@SerialName("settings") val settings: String,
	@SerialName("version") val version: Int,
	@SerialName("updated_at") val updatedAt: Long,
) {

	constructor(manga: MangaWithTags, entity: TextBookSettingsEntity) : this(
		manga = MangaBackup(manga.copy(tags = emptyList())),
		tags = manga.tags.mapToSet { TagBackup(it) },
		settings = entity.settings,
		version = entity.version,
		updatedAt = entity.updatedAt,
	)

	fun toEntity() = TextBookSettingsEntity(
		mangaId = manga.id,
		settings = settings,
		version = version,
		updatedAt = updatedAt,
	)

	companion object {

		/**
		 * Whether settings made at [incoming] should replace the ones on the device, saved at [existing] (null when
		 * there are none). Only strictly newer ones do: an equal time is the same save, so restoring twice changes nothing,
		 * and settings changed on the device since the backup are not lost.
		 */
		fun isNewer(existing: Long?, incoming: Long): Boolean = existing == null || incoming > existing
	}
}
