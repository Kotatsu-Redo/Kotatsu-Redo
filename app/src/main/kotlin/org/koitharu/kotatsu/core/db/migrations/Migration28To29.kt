package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** The highlights and notes of the text reader. */
class Migration28To29 : Migration(28, 29) {

	override fun migrate(db: SupportSQLiteDatabase) {
		db.execSQL(
			"""CREATE TABLE IF NOT EXISTS `text_highlights` (
				`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
				`manga_id` INTEGER NOT NULL,
				`chapter_id` INTEGER NOT NULL,
				`start_block` INTEGER NOT NULL,
				`start_offset` INTEGER NOT NULL,
				`end_block` INTEGER NOT NULL,
				`end_offset` INTEGER NOT NULL,
				`color` INTEGER NOT NULL,
				`note` TEXT,
				`quote` TEXT NOT NULL,
				`created_at` INTEGER NOT NULL,
				FOREIGN KEY(`manga_id`) REFERENCES `manga`(`manga_id`) ON UPDATE NO ACTION ON DELETE CASCADE
			)""",
		)
		db.execSQL(
			"CREATE INDEX IF NOT EXISTS `index_text_highlights_manga_id_chapter_id` ON `text_highlights` (`manga_id`, `chapter_id`)",
		)
	}
}
