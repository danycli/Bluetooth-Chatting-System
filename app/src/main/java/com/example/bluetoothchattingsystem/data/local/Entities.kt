package com.example.bluetoothchattingsystem.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

enum class MessageKind { TEXT, IMAGE, VOICE, FILE }

enum class MessageStatus {
    /** Written by us, not confirmed yet. It is retried until it arrives. */
    WAITING,
    DELIVERED,
    READ,
    FAILED,
    /** Written by the other person. */
    RECEIVED
}

enum class MediaState {
    /** The other person has a file for us, but we have not asked for it. */
    OFFERED,
    TRANSFERRING,
    READY,
    FAILED
}

@Entity(tableName = "messages", indices = [Index("peerId", "sortAt")])
data class MessageEntity(
    @PrimaryKey val id: String,
    val peerId: String,
    val outgoing: Boolean,
    val kind: MessageKind,
    val body: String,
    val sentAt: Long,
    /** When it entered this phone. Late mail goes to the end, where it gets noticed. */
    val sortAt: Long,
    val status: MessageStatus,
    val isRead: Boolean,
    val editedAt: Long = 0,
    val deleted: Boolean = false
)

@Entity(tableName = "attachments")
data class AttachmentEntity(
    @PrimaryKey val messageId: String,
    val name: String,
    val mime: String,
    val size: Long,
    /** Empty for files from before transfers were encrypted. */
    val sha256: ByteArray,
    val key: ByteArray,
    val path: String,
    val state: MediaState,
    val doneBytes: Long,
    val durationMs: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val waveform: ByteArray = ByteArray(0)
) {
    // Arrays compare by identity, which would make every database emission look like a change.
    override fun equals(other: Any?) = other is AttachmentEntity && other.messageId == messageId &&
        other.state == state && other.doneBytes == doneBytes && other.path == path && other.size == size && other.name == name
    override fun hashCode() = messageId.hashCode() * 31 + doneBytes.hashCode() + state.hashCode()
}

data class MessageWithAttachment(
    @Embedded val message: MessageEntity,
    @Relation(parentColumn = "id", entityColumn = "messageId") val attachment: AttachmentEntity?
)

@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val peerId: String,
    val name: String,
    val avatarId: Int,
    /** Null for chats from before people had lasting identities: readable, but nobody can be reached there. */
    val publicKey: ByteArray? = null,
    val isFavorite: Boolean = false,
    val isBlocked: Boolean = false,
    val isVerified: Boolean = false,
    val isPinned: Boolean = false,
    val lastSeen: Long = 0
) {
    override fun equals(other: Any?) = other is PeerEntity && other.peerId == peerId && other.name == name &&
        other.avatarId == avatarId && other.isFavorite == isFavorite && other.isBlocked == isBlocked &&
        other.isVerified == isVerified && other.isPinned == isPinned && other.lastSeen == lastSeen &&
        (other.publicKey == null) == (publicKey == null)
    override fun hashCode() = peerId.hashCode()
}

/** Sealed mail: ours until confirmed, or somebody else's that we carry. */
@Entity(tableName = "courier")
class CourierRow(
    @PrimaryKey val key: String,
    val src: String,
    val dst: String,
    val payload: ByteArray,
    val createdAt: Long,
    val own: Boolean
)

@Entity(tableName = "room_posts", indices = [Index("room", "at")])
data class RoomPostEntity(
    @PrimaryKey val id: String,
    /** Empty for everyone nearby, or the geohash of a wider area. */
    val room: String,
    val authorId: String,
    val name: String,
    val avatarId: Int,
    val text: String,
    val at: Long,
    val mine: Boolean
)

/** Messages taken off this phone, so that a late copy does not bring them back. */
@Entity(tableName = "removed", primaryKeys = ["id", "peerId"])
class RemovedRow(val id: String, val peerId: String, val at: Long)

data class ChatRow(
    @Embedded val peer: PeerEntity,
    val lastBody: String,
    val lastKind: MessageKind,
    val lastOutgoing: Boolean,
    val lastStatus: MessageStatus,
    val lastDeleted: Boolean,
    val lastAt: Long,
    val unread: Int
)
