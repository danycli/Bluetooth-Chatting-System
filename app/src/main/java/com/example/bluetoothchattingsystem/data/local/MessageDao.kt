package com.example.bluetoothchattingsystem.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query("SELECT * FROM messages WHERE peerId = :peerId COLLATE NOCASE ORDER BY timestamp ASC")
    fun getMessagesForDevice(peerId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE id IN (SELECT MAX(id) FROM messages GROUP BY peerId COLLATE NOCASE) ORDER BY timestamp DESC")
    fun getAllLastMessages(): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity): Long

    @Query("DELETE FROM messages")
    suspend fun clearAllMessages(): Int
    
    @Query("DELETE FROM messages WHERE peerId = :peerId COLLATE NOCASE")
    suspend fun deleteConversation(peerId: String): Int

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: Int): Int

    @Query("UPDATE messages SET messageText = :newText WHERE id = :messageId")
    suspend fun updateMessageText(messageId: Int, newText: String): Int

    @Query("UPDATE messages SET senderName = :newName, avatarId = :avatarId WHERE peerId = :peerId COLLATE NOCASE AND isSent = 0")
    suspend fun updateSenderProfile(peerId: String, newName: String, avatarId: Int): Int

    @Query("UPDATE messages SET isRead = 1 WHERE peerId = :peerId COLLATE NOCASE AND isRead = 0")
    suspend fun markConversationAsRead(peerId: String): Int

    @Query("DELETE FROM messages WHERE messageId = :messageId")
    suspend fun deleteMessageByMessageId(messageId: String): Int

    @Query("UPDATE messages SET messageText = :newText WHERE messageId = :messageId")
    suspend fun updateMessageByMessageId(messageId: String, newText: String): Int

    /**
     * Mark an outbound message as DELIVERED.
     */
    @Query("UPDATE messages SET isDelivered = 1, status = 'DELIVERED' WHERE messageId = :messageId AND isSent = 1")
    suspend fun markMessageAsDelivered(messageId: String): Int

    /**
     * Mark an outbound message as READ (peer opened the conversation).
     */
    @Query("UPDATE messages SET isDelivered = 1, status = 'READ' WHERE messageId = :messageId AND isSent = 1")
    suspend fun markMessageAsRead(messageId: String): Int

    /**
     * Transition a locally-inserted message from SENDING → SENT after the BLE
     * write confirms the bytes left our radio.
     */
    @Query("UPDATE messages SET status = 'SENT' WHERE messageId = :messageId AND isSent = 1")
    suspend fun markMessageAsSent(messageId: String): Int

    @Query("UPDATE messages SET status = 'SENT' WHERE id = :id")
    suspend fun markMessageAsSent(id: Int): Int

    /**
     * Mark an inbound message as READ by the remote peer.
     */
    @Query("UPDATE messages SET status = 'READ' WHERE messageId = :messageId AND isSent = 1")
    suspend fun markMessageAsRemoteRead(messageId: String): Int

    /**
     * Returns all outbound messages that have not been sent yet (status = 'SENDING').
     */
    @Query("SELECT * FROM messages WHERE isSent = 1 AND status = 'SENDING' ORDER BY timestamp ASC")
    fun getPendingOutboxMessages(): kotlinx.coroutines.flow.Flow<List<MessageEntity>>

    @Query("UPDATE messages SET sendAttempts = sendAttempts + 1 WHERE id = :id")
    suspend fun incrementSendAttempts(id: Int): Int

    /**
     * Returns all inbound (isSent = 0) messages for a peer synchronously.
     * Used to build the set of __MESSAGE_READ__ packets to broadcast on conversation open.
     */
    @Query("SELECT * FROM messages WHERE peerId = :peerId AND isSent = 0 ORDER BY timestamp ASC")
    suspend fun getMessagesForDeviceSync(peerId: String): List<MessageEntity>

    @Query("SELECT * FROM messages ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentMessagesSync(limit: Int = 100): List<MessageEntity>

    @Query("SELECT COUNT(*) > 0 FROM messages WHERE messageId = :messageId")
    suspend fun messageExists(messageId: String): Boolean

    @Query("SELECT * FROM messages WHERE messageId = :messageId LIMIT 1")
    suspend fun getMessageByMessageId(messageId: String): MessageEntity?

    @Query("UPDATE messages SET peerId = :newId WHERE peerId = :oldId")
    suspend fun updatePeerId(oldId: String, newId: String): Int
}
