package com.example.bluetoothchattingsystem.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Ignore
import androidx.room.ColumnInfo

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val senderAddress: String,
    val senderName: String,
    val messageText: String,
    val timestamp: Long,
    val isSent: Boolean,
    val isRead: Boolean = true,
    val avatarId: Int = 1,
    val isDelivered: Boolean = false,
    val sendAttempts: Int = 0,
    val isEncrypted: Boolean = false,
    @ColumnInfo(defaultValue = "''")
    val peerId: String = "",
    @ColumnInfo(defaultValue = "''")
    val messageId: String = java.util.UUID.randomUUID().toString(),

    /**
     * Rich delivery status for outbound messages (isSent == true).
     * Stored as a String so Room can persist it without a TypeConverter.
     *
     * Default: SENT (legacy rows that have no status column will read null
     * from SQLite and Room will fall back to the defaultValue below).
     */
    @ColumnInfo(defaultValue = "'SENT'")
    val status: String = MessageStatus.SENT.name
) {
    /** Convenience accessor — never null, safe to call from UI. */
    @get:Ignore
    val messageStatus: MessageStatus
        get() = try {
            if (status == null) MessageStatus.SENT else MessageStatus.valueOf(status)
        } catch (_: Exception) {
            MessageStatus.SENT
        }
}
