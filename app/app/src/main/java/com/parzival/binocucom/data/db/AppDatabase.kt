package com.parzival.binocucom.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Schema changes need a version bump AND a real migration. Never add destructive migration:
 * this database holds unsent drops.
 */
@Database(
    entities = [ProjectEntity::class, OutboxEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)], // adds the outbox table
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao

    abstract fun outboxDao(): OutboxDao

    companion object {
        const val NAME = "binocucom.db"

        fun create(context: Context, name: String = NAME): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name).build()
    }
}
