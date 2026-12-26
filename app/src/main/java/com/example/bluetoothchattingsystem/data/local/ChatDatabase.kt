package com.example.bluetoothchattingsystem.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

@Database(
    entities = [MessageEntity::class, AttachmentEntity::class, PeerEntity::class, CourierRow::class, RoomPostEntity::class, RemovedRow::class],
    version = 12,
    exportSchema = true
)
abstract class ChatDatabase : RoomDatabase() {

    abstract fun messageDao(): MessageDao
    abstract fun peerDao(): PeerDao
    abstract fun courierDao(): CourierDao
    abstract fun roomDao(): RoomDao

    companion object {
        const val NAME = "chat_database"

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) = Unit // The two versions have the same tables.
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN peerId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE messages ADD COLUMN messageId TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE messages SET peerId = senderAddress")
            }
        }

        /**
         * Chats used to be filed under Bluetooth addresses, which change every few minutes. They now
         * belong to a person's key. Old chats have no key, so they are kept to read but cannot be sent to.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages RENAME TO old_messages")
                db.execSQL("ALTER TABLE peers RENAME TO old_peers")
                db.execSQL("DROP TABLE IF EXISTS `groups`")

                db.execSQL("CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `peerId` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `kind` TEXT NOT NULL, `body` TEXT NOT NULL, `sentAt` INTEGER NOT NULL, `sortAt` INTEGER NOT NULL, `status` TEXT NOT NULL, `isRead` INTEGER NOT NULL, `editedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_peerId_sortAt` ON `messages` (`peerId`, `sortAt`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `attachments` (`messageId` TEXT NOT NULL, `name` TEXT NOT NULL, `mime` TEXT NOT NULL, `size` INTEGER NOT NULL, `sha256` BLOB NOT NULL, `key` BLOB NOT NULL, `path` TEXT NOT NULL, `state` TEXT NOT NULL, `doneBytes` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `waveform` BLOB NOT NULL, PRIMARY KEY(`messageId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `peers` (`peerId` TEXT NOT NULL, `name` TEXT NOT NULL, `avatarId` INTEGER NOT NULL, `publicKey` BLOB, `isFavorite` INTEGER NOT NULL, `isBlocked` INTEGER NOT NULL, `isVerified` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, PRIMARY KEY(`peerId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `courier` (`key` TEXT NOT NULL, `src` TEXT NOT NULL, `dst` TEXT NOT NULL, `payload` BLOB NOT NULL, `createdAt` INTEGER NOT NULL, `own` INTEGER NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `room_posts` (`id` TEXT NOT NULL, `room` TEXT NOT NULL, `authorId` TEXT NOT NULL, `name` TEXT NOT NULL, `avatarId` INTEGER NOT NULL, `text` TEXT NOT NULL, `at` INTEGER NOT NULL, `mine` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_room_posts_room_at` ON `room_posts` (`room`, `at`)")

                // Old code compared addresses without regard to case.
                val peer = "UPPER(CASE WHEN peerId = '' THEN senderAddress ELSE peerId END)"
                db.execSQL(
                    """INSERT INTO messages (id, peerId, outgoing, kind, body, sentAt, sortAt, status, isRead, editedAt, deleted)
                       SELECT 'legacy-' || id, $peer, isSent,
                         CASE WHEN messageText LIKE 'image:file://%' THEN 'IMAGE' WHEN messageText LIKE 'audio:file://%' THEN 'VOICE' ELSE 'TEXT' END,
                         CASE WHEN messageText LIKE 'image:file://%' OR messageText LIKE 'audio:file://%' THEN '' ELSE messageText END,
                         timestamp, timestamp,
                         CASE WHEN isSent = 0 THEN 'RECEIVED' WHEN status = 'READ' THEN 'READ'
                              WHEN status = 'DELIVERED' OR isDelivered = 1 THEN 'DELIVERED' ELSE 'FAILED' END,
                         CASE WHEN isSent = 1 THEN 1 ELSE isRead END, 0, 0
                       FROM old_messages ORDER BY id"""
                )
                // Both prefixes are 13 characters long.
                db.execSQL(
                    """INSERT INTO attachments (messageId, name, mime, size, sha256, `key`, path, state, doneBytes, durationMs, width, height, waveform)
                       SELECT 'legacy-' || id, CASE WHEN messageText LIKE 'image:%' THEN 'Photo' ELSE 'Voice note' END,
                         CASE WHEN messageText LIKE 'image:%' THEN 'image/jpeg' ELSE 'audio/mp4' END,
                         0, x'', x'', SUBSTR(messageText, 14), 'READY', 0, 0, 0, 0, x''
                       FROM old_messages WHERE messageText LIKE 'image:file://%' OR messageText LIKE 'audio:file://%'"""
                )
                db.execSQL(
                    """INSERT OR IGNORE INTO peers (peerId, name, avatarId, publicKey, isFavorite, isBlocked, isVerified, isPinned, lastSeen)
                       SELECT UPPER(address), name, avatarId, NULL, isFavorite, isBlocked, 0, 0, 0 FROM old_peers"""
                )
                db.execSQL(
                    """INSERT OR IGNORE INTO peers (peerId, name, avatarId, publicKey, isFavorite, isBlocked, isVerified, isPinned, lastSeen)
                       SELECT $peer, senderName, avatarId, NULL, 0, 0, 0, 0, 0 FROM old_messages ORDER BY isSent, id DESC"""
                )
                db.execSQL("DROP TABLE old_messages")
                db.execSQL("DROP TABLE old_peers")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `removed` (`id` TEXT NOT NULL, `peerId` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`id`, `peerId`))")
            }
        }

        fun open(context: Context): ChatDatabase {
            setAsideAncient(context.getDatabasePath(NAME))
            return Room.databaseBuilder(context.applicationContext, ChatDatabase::class.java, NAME)
                .addMigrations(MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
                .build()
        }

        /** Versions before 8 have no upgrade path. Keep the file rather than deleting someone's messages. */
        private fun setAsideAncient(file: File) {
            if (!file.exists()) return
            try {
                val version = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
                if (version !in 1..7) return
                val backup = File(file.parent, "${NAME}_backup_v${version}_${System.currentTimeMillis()}.db")
                file.renameTo(backup)
                for (suffix in listOf("-wal", "-shm")) File(file.path + suffix).takeIf { it.exists() }?.renameTo(File(backup.path + suffix))
                Log.w("ChatDatabase", "Set aside database version $version as ${backup.name}")
            } catch (e: Exception) {
                Log.e("ChatDatabase", "Could not check the database version", e)
            }
        }
    }
}
