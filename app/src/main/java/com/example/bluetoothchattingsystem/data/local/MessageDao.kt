package com.example.bluetoothchattingsystem.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query("SELECT * FROM messages WHERE senderAddress = :senderAddress ORDER BY timestamp ASC")
    fun getMessagesForDevice(senderAddress: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE id IN (SELECT MAX(id) FROM messages GROUP BY senderAddress) ORDER BY timestamp DESC")
    fun getAllLastMessages(): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity): Long

    @Query("DELETE FROM messages")
    suspend fun clearAllMessages(): Int
    
    @Query("DELETE FROM messages WHERE senderAddress = :senderAddress")
    suspend fun deleteConversation(senderAddress: String): Int

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: Int): Int

    @Query("UPDATE messages SET messageText = :newText WHERE id = :messageId")
    suspend fun updateMessageText(messageId: Int, newText: String): Int

    @Query("UPDATE messages SET senderName = :newName, avatarId = :avatarId WHERE senderAddress = :senderAddress")
    suspend fun updateSenderProfile(senderAddress: String, newName: String, avatarId: Int): Int

    @Query("UPDATE messages SET isRead = 1 WHERE senderAddress = :senderAddress AND isRead = 0")
    suspend fun markConversationAsRead(senderAddress: String): Int

    @Query("DELETE FROM messages WHERE timestamp = :timestamp")
    suspend fun deleteMessageByTimestamp(timestamp: Long): Int

    @Query("UPDATE messages SET messageText = :newText WHERE timestamp = :timestamp")
    suspend fun updateMessageByTimestamp(timestamp: Long, newText: String): Int

    /**
     * Mark an outbound message as DELIVERED.
     *
     * Scoped by [senderAddress] == our local address (isSent = 1) so a timestamp
     * collision with an inbound message cannot flip the wrong row.
     */
    @Query("UPDATE messages SET isDelivered = 1, status = 'DELIVERED' WHERE timestamp = :timestamp AND isSent = 1")
    suspend fun markMessageAsDelivered(timestamp: Long): Int

    /**
     * Mark an outbound message as READ (peer opened the conversation).
     *
     * Also keeps isDelivered = 1 for backward compatibility.
     */
    @Query("UPDATE messages SET isDelivered = 1, status = 'READ' WHERE timestamp = :timestamp AND isSent = 1")
    suspend fun markMessageAsRead(timestamp: Long): Int

    /**
     * Transition a locally-inserted message from SENDING → SENT after the BLE
     * write confirms the bytes left our radio.
     */
    @Query("UPDATE messages SET status = 'SENT' WHERE timestamp = :timestamp AND isSent = 1")
    suspend fun markMessageAsSent(timestamp: Long): Int

    @Query("UPDATE messages SET status = 'SENT' WHERE id = :id")
    suspend fun markMessageAsSent(id: Int): Int

    /**
     * Mark an inbound message as READ by the remote peer.
     */
    @Query("UPDATE messages SET status = 'READ' WHERE timestamp = :timestamp AND isSent = 1")
    suspend fun markMessageAsRemoteRead(timestamp: Long): Int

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
    @Query("SELECT * FROM messages WHERE senderAddress = :senderAddress AND isSent = 0 ORDER BY timestamp ASC")
    suspend fun getMessagesForDeviceSync(senderAddress: String): List<MessageEntity>

    @Query("SELECT * FROM messages ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentMessagesSync(limit: Int = 100): List<MessageEntity>

    @Query("SELECT COUNT(*) > 0 FROM messages WHERE timestamp = :timestamp")
    suspend fun messageExists(timestamp: Long): Boolean

    @Query("SELECT * FROM messages WHERE timestamp = :timestamp LIMIT 1")
    suspend fun getMessageByTimestamp(timestamp: Long): MessageEntity?

    @Query("UPDATE messages SET senderAddress = :newAddress WHERE senderAddress = :oldAddress")
    suspend fun updateSenderAddress(oldAddress: String, newAddress: String): Int
}
