package com.linger.wear.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SongEntity::class, LocalAudioEntity::class, PaletteEntity::class, QueueEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class LingerDatabase : RoomDatabase() {
    abstract fun dao(): LingerDao

    companion object {
        private val migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_audio ADD COLUMN songJson TEXT")
                db.execSQL("""
                    UPDATE local_audio SET songJson = (SELECT json FROM songs WHERE id = local_audio.songId)
                    WHERE kind = 'DOWNLOAD' AND completedAt > 0
                """.trimIndent())
            }
        }

        fun build(context: Context): LingerDatabase =
            Room.databaseBuilder(context, LingerDatabase::class.java, "linger.db")
                .addMigrations(migration1To2)
                .build()
    }
}
