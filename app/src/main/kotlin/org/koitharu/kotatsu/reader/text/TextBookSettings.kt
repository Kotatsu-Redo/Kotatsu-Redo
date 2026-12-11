package org.koitharu.kotatsu.reader.text

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.Transaction
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.json.JSONObject
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

/**
 * The look and flow settings one book has of its own, as the reader chose with "Only for this book". The settings are a
 * JSON text so that a later version can add fields without a new migration; [version] is the format of that text.
 */
@Entity(
	tableName = "text_book_settings",
	foreignKeys = [
		ForeignKey(
			entity = MangaEntity::class,
			parentColumns = ["manga_id"],
			childColumns = ["manga_id"],
			onDelete = ForeignKey.CASCADE,
		),
	],
)
data class TextBookSettingsEntity(
	@PrimaryKey @ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "settings") val settings: String,
	@ColumnInfo(name = "version") val version: Int,
	@ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Dao
abstract class TextBookSettingsDao {

	@Query("SELECT * FROM text_book_settings WHERE manga_id = :mangaId")
	abstract suspend fun find(mangaId: Long): TextBookSettingsEntity?

	@Upsert
	abstract suspend fun upsert(entity: TextBookSettingsEntity)

	@Query("DELETE FROM text_book_settings WHERE manga_id = :mangaId")
	abstract suspend fun delete(mangaId: Long)

	/** A page of rows with their titles, for the backup; the order is fixed so that pages never overlap. */
	@Transaction
	@Query(
		"SELECT * FROM manga JOIN text_book_settings ON text_book_settings.manga_id = manga.manga_id " +
			"ORDER BY text_book_settings.manga_id LIMIT :limit OFFSET :offset",
	)
	abstract suspend fun findAll(offset: Int, limit: Int): Map<MangaWithTags, TextBookSettingsEntity>

	fun dump(): Flow<Pair<MangaWithTags, TextBookSettingsEntity>> = flow {
		val window = 50
		var offset = 0
		while (currentCoroutineContext().isActive) {
			val list = findAll(offset, window)
			if (list.isEmpty()) {
				break
			}
			offset += window
			list.forEach { emit(it.key to it.value) }
		}
	}
}

/**
 * Writing and reading the stored settings. Reading never fails: a text that cannot be read, a field that is missing,
 * of a wrong type or of a kind this version does not know, is the global setting's value instead.
 */
object TextBookSettingsCodec {

	const val VERSION = 1

	fun encode(s: TextReaderSettings): String = JSONObject()
		.put("fontSize", s.fontSizePercent)
		.put("lineHeight", s.lineHeight.toDouble())
		.put("margin", s.marginDp)
		.put("paragraphSpacing", s.paragraphSpacingDp)
		.put("firstLineIndent", s.firstLineIndent)
		.put("justify", s.justify)
		.put("showFooter", s.showFooter)
		.put("showTtsButton", s.showTtsButton)
		.put("seamlessChapters", s.seamlessChapters)
		.put("pageAnimation", s.pageAnimation.name)
		.put("font", s.font.name)
		.put("theme", s.theme.name)
		.put("flow", s.flow.name)
		.put("direction", s.direction.name)
		.put("customFontName", s.customFontName ?: JSONObject.NULL)
		.toString()

	/** [global] with the look of the book taken from [json] wherever [json] has a usable value. */
	fun decode(json: String?, global: TextReaderSettings): TextReaderSettings {
		val o = try {
			JSONObject(json ?: return global)
		} catch (e: Exception) {
			return global
		}
		fun int(name: String, fallback: Int): Int = o.opt(name).let { if (it is Number) it.toInt() else fallback }
		fun float(name: String, fallback: Float): Float =
			o.opt(name).let { if (it is Number && !it.toDouble().isNaN()) it.toFloat() else fallback }
		fun bool(name: String, fallback: Boolean): Boolean = o.opt(name).let { if (it is Boolean) it else fallback }
		fun text(name: String): String? = o.opt(name).let { if (it is String) it else null }
		return global.copy(
			fontSizePercent = int("fontSize", global.fontSizePercent),
			lineHeight = float("lineHeight", global.lineHeight),
			marginDp = int("margin", global.marginDp),
			paragraphSpacingDp = int("paragraphSpacing", global.paragraphSpacingDp),
			firstLineIndent = bool("firstLineIndent", global.firstLineIndent),
			justify = bool("justify", global.justify),
			showFooter = bool("showFooter", global.showFooter),
			showTtsButton = bool("showTtsButton", global.showTtsButton),
			seamlessChapters = bool("seamlessChapters", global.seamlessChapters),
			pageAnimation = TextPageAnimation.entries.firstOrNull { it.name == text("pageAnimation") } ?: global.pageAnimation,
			font = TextFont.entries.firstOrNull { it.name == text("font") } ?: global.font,
			theme = TextTheme.entries.firstOrNull { it.name == text("theme") } ?: global.theme,
			flow = TextFlow.entries.firstOrNull { it.name == text("flow") } ?: global.flow,
			direction = TextDirection.entries.firstOrNull { it.name == text("direction") } ?: global.direction,
			customFontName = if (o.has("customFontName")) text("customFontName") else global.customFontName,
		).coerced()
	}
}

@Reusable
class TextBookSettingsRepository @Inject constructor(
	private val db: MangaDatabase,
) {

	private val dao get() = db.getTextBookSettingsDao()

	/** The book's own settings on top of [global], or null when it has none. */
	suspend fun get(mangaId: Long, global: TextReaderSettings): TextReaderSettings? =
		dao.find(mangaId)?.let { TextBookSettingsCodec.decode(it.settings, global) }

	/** Keeps the settings of a book; the title is saved first when it is not yet, as the database wants it for the link. */
	suspend fun save(manga: Manga, settings: TextReaderSettings, updatedAt: Long) = db.withTransaction {
		val tags = manga.tags.toEntities()
		db.getTagsDao().upsert(tags)
		db.getMangaDao().upsert(manga.toEntity(), tags)
		dao.upsert(
			TextBookSettingsEntity(
				mangaId = manga.id,
				settings = TextBookSettingsCodec.encode(settings),
				version = TextBookSettingsCodec.VERSION,
				updatedAt = updatedAt,
			),
		)
	}

	suspend fun delete(mangaId: Long) = dao.delete(mangaId)
}
