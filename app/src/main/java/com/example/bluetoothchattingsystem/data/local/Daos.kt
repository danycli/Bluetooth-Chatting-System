package com.example.bluetoothchattingsystem.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    @Query(
        """SELECT p.*, m.body AS lastBody, m.kind AS lastKind, m.outgoing AS lastOutgoing, m.status AS lastStatus,
             m.deleted AS lastDeleted, m.sortAt AS lastAt,
             (SELECT COUNT(*) FROM messages u WHERE u.peerId = p.peerId AND u.outgoing = 0 AND u.isRead = 0) AS unread
           FROM peers p JOIN messages m ON m.rowid =
             (SELECT x.rowid FROM messages x WHERE x.peerId = p.peerId ORDER BY x.sortAt DESC, x.rowid DESC LIMIT 1)
           WHERE p.isBlocked = 0
           ORDER BY p.isPinned DESC, m.sortAt DESC"""
    )
    fun chats(): Flow<List<ChatRow>>

    /** Newest first. */
    @Transaction
    @Query("SELECT * FROM messages WHERE peerId = :peerId ORDER BY sortAt DESC, rowid DESC LIMIT :limit")
    fun thread(peerId: String, limit: Int): Flow<List<MessageWithAttachment>>

    @Query("SELECT COUNT(*) FROM messages m JOIN peers p ON p.peerId = m.peerId WHERE m.outgoing = 0 AND m.isRead = 0 AND p.isBlocked = 0")
    fun unreadTotal(): Flow<Int>

    @Query("SELECT * FROM messages WHERE peerId = :peerId AND outgoing = 0 AND isRead = 0 ORDER BY sortAt DESC, rowid DESC LIMIT :limit")
    suspend fun unread(peerId: String, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun find(id: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(attachment: AttachmentEntity): Long

    /** Both rows or neither. False when the message was already here. */
    @Transaction
    suspend fun insertWithMedia(message: MessageEntity, attachment: AttachmentEntity): Boolean {
        if (insert(message) == -1L) return false
        insert(attachment)
        return true
    }

    @Query("UPDATE messages SET status = :status WHERE id = :id AND outgoing = 1 AND status != 'READ'")
    suspend fun setStatus(id: String, status: MessageStatus): Int

    @Query("UPDATE messages SET status = 'READ' WHERE id IN (:ids) AND outgoing = 1 AND peerId = :peerId")
    suspend fun markSeenByPeer(peerId: String, ids: List<String>): Int

    @Query("UPDATE messages SET isRead = 1 WHERE peerId = :peerId AND isRead = 0")
    suspend fun markRead(peerId: String): Int

    @Query("UPDATE messages SET body = :body, editedAt = :at WHERE id = :id AND peerId = :peerId AND outgoing = :outgoing AND kind = 'TEXT' AND deleted = 0 AND editedAt < :at")
    suspend fun edit(id: String, peerId: String, outgoing: Boolean, body: String, at: Long): Int

    @Query("UPDATE messages SET body = '', deleted = 1, isRead = 1 WHERE id = :id AND peerId = :peerId AND outgoing = :outgoing")
    suspend fun retract(id: String, peerId: String, outgoing: Boolean): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun remember(row: RemovedRow): Long

    @Query("INSERT OR REPLACE INTO removed (id, peerId, at) SELECT id, peerId, :now FROM messages WHERE outgoing = 0 AND sortAt > :since AND (:id IS NULL OR id = :id) AND (:peerId IS NULL OR peerId = :peerId)")
    suspend fun rememberMessages(id: String?, peerId: String?, since: Long, now: Long): Long

    @Query("SELECT EXISTS(SELECT 1 FROM removed WHERE id = :id AND peerId = :peerId)")
    suspend fun wasRemoved(id: String, peerId: String): Boolean

    @Query("SELECT COUNT(*) FROM removed WHERE peerId = :peerId")
    suspend fun removedCount(peerId: String): Int

    @Query("DELETE FROM removed WHERE at < :before")
    suspend fun forgetRemoved(before: Long): Int

    /** Senders repeat a message for a week, so it is remembered a little longer. */
    @Transaction
    suspend fun removeForGood(id: String, now: Long): Int {
        rememberMessages(id, null, now - REMEMBER_MS, now)
        deleteAttachment(id)
        return delete(id)
    }

    @Transaction
    suspend fun removeThreadForGood(peerId: String, now: Long): Int {
        rememberMessages(null, peerId, now - REMEMBER_MS, now)
        return deleteThread(peerId)
    }

    @Transaction
    suspend fun removeAllForGood(now: Long): Int {
        rememberMessages(null, null, now - REMEMBER_MS, now)
        deleteAll()
        return deleteOrphanAttachments()
    }

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE peerId = :peerId AND outgoing = 1)")
    suspend fun haveWrittenTo(peerId: String): Boolean

    /** Bytes of files from this person that were downloaded, or are being downloaded. */
    @Query("SELECT COALESCE(SUM(a.size), 0) FROM attachments a JOIN messages m ON m.id = a.messageId WHERE m.peerId = :peerId AND m.outgoing = 0 AND m.sortAt > :since AND a.state != 'OFFERED'")
    suspend fun loadedFrom(peerId: String, since: Long): Long

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM messages WHERE peerId = :peerId")
    suspend fun deleteThread(peerId: String): Int

    @Query("SELECT id FROM messages WHERE peerId = :peerId AND outgoing = 1 AND status = 'WAITING'")
    suspend fun waitingIds(peerId: String): List<String>

    @Query("DELETE FROM messages")
    suspend fun deleteAll(): Int

    @Query("SELECT * FROM attachments WHERE messageId = :id")
    suspend fun attachment(id: String): AttachmentEntity?

    @Query("SELECT a.* FROM attachments a JOIN messages m ON m.id = a.messageId WHERE m.peerId = :peerId")
    suspend fun attachmentsOf(peerId: String): List<AttachmentEntity>

    @Query("SELECT a.* FROM attachments a JOIN messages m ON m.id = a.messageId WHERE m.peerId = :peerId AND m.outgoing = 0 AND m.deleted = 0 AND a.state = 'TRANSFERRING'")
    suspend fun unfinishedFrom(peerId: String): List<AttachmentEntity>

    @Query("UPDATE attachments SET state = :state, doneBytes = :doneBytes WHERE messageId = :id")
    suspend fun setProgress(id: String, state: MediaState, doneBytes: Long): Int

    @Query("DELETE FROM attachments WHERE messageId = :id")
    suspend fun deleteAttachment(id: String): Int

    @Query("DELETE FROM attachments WHERE messageId NOT IN (SELECT id FROM messages)")
    suspend fun deleteOrphanAttachments(): Int

    companion object { const val REMEMBER_MS = 9L * 24 * 3600 * 1000 }
}

@Dao
interface PeerDao {
    @Query("SELECT * FROM peers")
    fun all(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers WHERE peerId = :peerId")
    fun watch(peerId: String): Flow<PeerEntity?>

    @Query("SELECT * FROM peers WHERE peerId = :peerId")
    suspend fun find(peerId: String): PeerEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(peer: PeerEntity): Long

    @Update
    suspend fun change(peer: PeerEntity): Int

    /** Adds the person, or replaces what we knew. */
    @Transaction
    suspend fun put(peer: PeerEntity): Boolean = add(peer) != -1L || change(peer) > 0

    @Query("UPDATE peers SET isFavorite = :on WHERE peerId = :peerId")
    suspend fun setFavorite(peerId: String, on: Boolean): Int

    @Query("UPDATE peers SET isBlocked = :on WHERE peerId = :peerId")
    suspend fun setBlocked(peerId: String, on: Boolean): Int

    @Query("UPDATE peers SET isPinned = :on WHERE peerId = :peerId")
    suspend fun setPinned(peerId: String, on: Boolean): Int

    @Query("UPDATE peers SET isVerified = :on WHERE peerId = :peerId")
    suspend fun setVerified(peerId: String, on: Boolean): Int

    @Query("SELECT peerId FROM peers WHERE isBlocked = 1")
    suspend fun blocked(): List<String>

    /** Passers-by we never talked to. */
    @Query("DELETE FROM peers WHERE lastSeen < :before AND isFavorite = 0 AND isBlocked = 0 AND isVerified = 0 AND peerId NOT IN (SELECT DISTINCT peerId FROM messages)")
    suspend fun forgetStrangers(before: Long): Int

    /** A crowd, or one phone pretending to be a crowd, must not fill the list. */
    @Query("DELETE FROM peers WHERE peerId IN (SELECT peerId FROM peers WHERE isFavorite = 0 AND isBlocked = 0 AND isVerified = 0 AND peerId NOT IN (SELECT DISTINCT peerId FROM messages) ORDER BY lastSeen DESC LIMIT -1 OFFSET :keep)")
    suspend fun trimStrangers(keep: Int): Int

    /** People this person chose: favourites, verified ones, and everyone they have written to. */
    @Query("SELECT peerId FROM peers WHERE isFavorite = 1 OR isVerified = 1 OR peerId IN (SELECT DISTINCT peerId FROM messages WHERE outgoing = 1)")
    fun chosen(): Flow<List<String>>
}

@Dao
interface CourierDao {
    @Query("SELECT * FROM courier ORDER BY createdAt")
    suspend fun all(): List<CourierRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: CourierRow): Long

    @Query("DELETE FROM courier WHERE `key` IN (:keys)")
    suspend fun remove(keys: List<String>): Int
}

@Dao
interface RoomDao {
    /** Newest first. */
    @Query("SELECT * FROM room_posts WHERE room = :room ORDER BY at DESC LIMIT 300")
    fun posts(room: String): Flow<List<RoomPostEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(post: RoomPostEntity): Long

    @Query("DELETE FROM room_posts WHERE at < :before")
    suspend fun prune(before: Long): Int

    @Query("DELETE FROM room_posts WHERE room = :room AND id NOT IN (SELECT id FROM room_posts WHERE room = :room ORDER BY at DESC LIMIT :keep)")
    suspend fun trim(room: String, keep: Int): Int

    @Query("DELETE FROM room_posts")
    suspend fun deleteAll(): Int
}
