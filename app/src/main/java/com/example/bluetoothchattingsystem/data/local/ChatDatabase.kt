package com.example.bluetoothchattingsystem.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

@Database(entities = [MessageEntity::class, GroupEntity::class, PeerEntity::class], version = 10, exportSchema = true)
abstract class ChatDatabase : RoomDatabase() {

    abstract fun messageDao(): MessageDao
    abstract fun groupDao(): GroupDao
    abstract fun peerDao(): PeerDao

    companion object {
        @Volatile
        private var INSTANCE: ChatDatabase? = null

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Empty migration: Assume schema matches version 9.
                // If it doesn't match, Room will throw an IllegalStateException during validation.
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN peerId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE messages ADD COLUMN messageId TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE messages SET peerId = senderAddress")
            }
        }

        fun getDatabase(context: Context): ChatDatabase {
            return INSTANCE ?: synchronized(this) {
                val dbFile = context.getDatabasePath("chat_database")
                if (dbFile.exists()) {
                    try {
                        val sqliteDb = android.database.sqlite.SQLiteDatabase.openDatabase(
                            dbFile.absolutePath,
                            null,
                            android.database.sqlite.SQLiteDatabase.OPEN_READONLY
                        )
                        val version = sqliteDb.version
                        sqliteDb.close()

                        // If version is older than 8, we do not have a migration path.
                        // Instead of destructive fallback (which deletes data), we back it up.
                        if (version in 1..7) {
                            val backupFile = File(dbFile.parent, "chat_database_backup_v${version}_${System.currentTimeMillis()}.db")
                            dbFile.renameTo(backupFile)
                            android.util.Log.e("ChatDatabase", "Missing migration from version $version to 9. Backed up DB to ${backupFile.name} and starting fresh.")
                            
                            val walFile = File(dbFile.path + "-wal")
                            if (walFile.exists()) walFile.renameTo(File(backupFile.path + "-wal"))
                            val shmFile = File(dbFile.path + "-shm")
                            if (shmFile.exists()) shmFile.renameTo(File(backupFile.path + "-shm"))
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("ChatDatabase", "Error checking database version prior to Room initialization", e)
                    }
                }

                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    ChatDatabase::class.java,
                    "chat_database"
                )
                .addMigrations(MIGRATION_8_9, MIGRATION_9_10)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
