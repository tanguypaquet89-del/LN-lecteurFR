package com.nahrahviing.lecteurnovel.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SavedNovelEntity::class,
        ChapterEntity::class,
        BookmarkEntity::class,
        ReadingStatEntity::class,
        DailyReadingEntity::class,
        NovelGlossaryEntryEntity::class,
        ChapterTranslationJobEntity::class
    ],
    version = 7,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun novelDao(): NovelDao
    abstract fun translationDao(): TranslationDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Dédupliquer d'éventuels chapitres en double avant de créer l'index unique
                db.execSQL(
                    """
                    DELETE FROM chapters
                    WHERE id NOT IN (
                        SELECT MAX(id) FROM chapters GROUP BY novelUrl, chapterIndex
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_chapters_novelUrl_chapterIndex` ON `chapters` (`novelUrl`, `chapterIndex`)"
                )
                db.execSQL(
                    "ALTER TABLE `reading_stats` ADD COLUMN `maxChapterReached` INTEGER NOT NULL DEFAULT -1"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `daily_reading` (
                        `dateIso` TEXT NOT NULL,
                        `minutesRead` INTEGER NOT NULL,
                        `chaptersRead` INTEGER NOT NULL,
                        PRIMARY KEY(`dateIso`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `saved_novels` ADD COLUMN `isAiTranslated` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `saved_novels` ADD COLUMN `sourceNovelUrl` TEXT")
                db.execSQL("ALTER TABLE `saved_novels` ADD COLUMN `sourceLanguage` TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `novel_glossary` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `novelUrl` TEXT NOT NULL,
                        `sourceTerm` TEXT NOT NULL,
                        `targetTerm` TEXT NOT NULL,
                        `entryType` TEXT NOT NULL,
                        `note` TEXT NOT NULL,
                        `sourceLanguage` TEXT NOT NULL,
                        `isLockedByUser` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_novel_glossary_novelUrl` ON `novel_glossary` (`novelUrl`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_novel_glossary_novelUrl_sourceTerm` ON `novel_glossary` (`novelUrl`, `sourceTerm`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `translation_jobs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sourceNovelUrl` TEXT NOT NULL,
                        `translatedNovelUrl` TEXT NOT NULL,
                        `chapterIndex` INTEGER NOT NULL,
                        `sourceLanguage` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `currentPass` INTEGER NOT NULL,
                        `completedChunks` INTEGER NOT NULL,
                        `totalChunks` INTEGER NOT NULL,
                        `pass2DraftContent` TEXT NOT NULL,
                        `errorMessage` TEXT,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_translation_jobs_sourceNovelUrl` ON `translation_jobs` (`sourceNovelUrl`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_translation_jobs_sourceNovelUrl_chapterIndex` ON `translation_jobs` (`sourceNovelUrl`, `chapterIndex`)"
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `saved_novels` ADD COLUMN `isAiPolished` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `chapters` ADD COLUMN `qualityScore` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `chapters` ADD COLUMN `qualitySummary` TEXT DEFAULT NULL")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "chireads_library.db"
                )
                    .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                    .fallbackToDestructiveMigrationFrom(1, 2)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
