package org.koitharu.kotatsu.sourcescore.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

const val COMMUNITY_DATABASE_VERSION = 4

/**
 * A **separate** Room database, deliberately not part of [org.koitharu.kotatsu.core.db.MangaDatabase].
 *
 * Kotatsu-Redo tracks upstream Kotatsu. `MangaDatabase` is at version 28, and if upstream ships its
 * own `Migration28To29` while this fork also adds one, every rebase becomes a conflict and users'
 * databases diverge in ways that are painful to unpick. Keeping community data in its own file with
 * its own version line sidesteps that permanently and keeps the diff against upstream small - which
 * matters for a fork whose stated goal is maintainability.
 *
 * It also means a user who turns community features off can have this database deleted outright,
 * with nothing else riding along in it.
 */
@Database(
	entities = [
		SourceStatsEntity::class,
		SourceScoreEntity::class,
		WorkRefEntity::class,
		UserRatingEntity::class,
		CommentHistoryEntity::class,
		CommentWorkMetaEntity::class,
	],
	version = COMMUNITY_DATABASE_VERSION,
)
abstract class CommunityDatabase : RoomDatabase() {

	abstract fun getSourceStatsDao(): SourceStatsDao

	abstract fun getSourceScoreDao(): SourceScoreDao

	abstract fun getWorkRefDao(): WorkRefDao

	abstract fun getUserRatingDao(): UserRatingDao

	abstract fun getCommentHistoryDao(): CommentHistoryDao
}

internal val COMMUNITY_MIGRATION_3_4 = object : Migration(3, 4) {
	override fun migrate(db: SupportSQLiteDatabase) {
		db.execSQL(
			"""
			CREATE TABLE IF NOT EXISTS `comment_history` (
				`account_scope` TEXT NOT NULL,
				`comment_id` TEXT NOT NULL,
				`work_id` TEXT NOT NULL,
				`chapter_id` INTEGER,
				`parent_id` TEXT,
				`kind` TEXT NOT NULL,
				`author` TEXT NOT NULL,
				`avatar` TEXT,
				`body` TEXT,
				`preview` TEXT,
				`is_spoiler` INTEGER,
				`created_at` TEXT NOT NULL,
				`created_at_ms` INTEGER NOT NULL,
				`up` INTEGER,
				`down` INTEGER,
				`deleted` INTEGER NOT NULL,
				`read_at` INTEGER,
				`last_synced_at` INTEGER NOT NULL,
				`chapter_label` TEXT,
				PRIMARY KEY(`account_scope`, `comment_id`)
			)
			""".trimIndent(),
		)
		db.execSQL(
			"CREATE INDEX IF NOT EXISTS `index_comment_history_account_scope_created_at_ms` ON `comment_history` (`account_scope`, `created_at_ms`)",
		)
		db.execSQL(
			"CREATE INDEX IF NOT EXISTS `index_comment_history_account_scope_kind_read_at` ON `comment_history` (`account_scope`, `kind`, `read_at`)",
		)
		db.execSQL(
			"CREATE INDEX IF NOT EXISTS `index_comment_history_account_scope_work_id` ON `comment_history` (`account_scope`, `work_id`)",
		)
		db.execSQL(
			"""
			CREATE TABLE IF NOT EXISTS `comment_work_meta` (
				`work_id` TEXT NOT NULL,
				`manga_id` INTEGER,
				`source` TEXT,
				`title` TEXT,
				`cover_url` TEXT,
				`updated_at` INTEGER NOT NULL,
				PRIMARY KEY(`work_id`)
			)
			""".trimIndent(),
		)
	}
}

fun CommunityDatabase(context: Context): CommunityDatabase = Room
	.databaseBuilder(context, CommunityDatabase::class.java, "kotatsu-community-db")
	// Explicit migration from v3 preserves personal comment history; only ancient v1/v2 schemas
	// (which held only rebuildable scores/counters) fall back to destructive recreation.
	.addMigrations(COMMUNITY_MIGRATION_3_4)
	.fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2)
	.build()
