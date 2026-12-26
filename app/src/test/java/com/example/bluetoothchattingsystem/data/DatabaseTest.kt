package com.example.bluetoothchattingsystem.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.bluetoothchattingsystem.data.local.AttachmentEntity
import com.example.bluetoothchattingsystem.data.local.ChatDatabase
import com.example.bluetoothchattingsystem.data.local.CourierRow
import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.data.local.MessageDao
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import com.example.bluetoothchattingsystem.data.local.MessageKind
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.PeerEntity
import com.example.bluetoothchattingsystem.data.local.RemovedRow
import com.example.bluetoothchattingsystem.data.local.RoomPostEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DatabaseTest {
    /** Builds the tables exactly as that version of the app exported them. */
    private fun old(file: File, version: Int) = SQLiteDatabase.openOrCreateDatabase(file, null).apply {
        val schema = JSONObject(File("schemas/${ChatDatabase::class.java.name}/$version.json").readText()).getJSONObject("database")
        val tables = schema.getJSONArray("entities")
        for (i in 0 until tables.length()) {
            val table = tables.getJSONObject(i)
            execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) execSQL(setup.getString(i))
        this.version = version
        fun message(address: String, name: String, text: String, at: Long, sent: Int, read: Int, status: String) = execSQL(
            "INSERT INTO messages (senderAddress, senderName, messageText, timestamp, isSent, isRead, avatarId, isDelivered, sendAttempts, isEncrypted, status) VALUES (?,?,?,?,?,?,3,0,0,0,?)",
            arrayOf<Any>(address, name, text, at, sent, read, status)
        )
        message("AA:BB:CC:00:00:01", "Zara", "hello", 100, 0, 1, "SENT")
        message("aa:bb:cc:00:00:01", "Me", "it's me", 200, 1, 1, "DELIVERED")
        message("AA:BB:CC:00:00:01", "Zara", "image:file:///data/x/p.jpg", 300, 0, 0, "SENT")
        message("AA:BB:CC:00:00:02", "Omar", "audio:file:///data/x/v.m4a", 400, 0, 0, "SENT")
        message("AA:BB:CC:00:00:02", "Me", "lost", 500, 1, 1, "SENT")
        execSQL("INSERT INTO peers (address, name, avatarId, isFavorite, isBlocked, isVerified) VALUES ('AA:BB:CC:00:00:01', 'Zara', 3, 1, 0, 0)")
        close()
    }

    @Test fun `old chats survive the upgrade`() = runBlocking {
        for (version in listOf(8, 9, 10)) {
            val context = ApplicationProvider.getApplicationContext<android.app.Application>()
            context.deleteDatabase("old.db")
            old(context.getDatabasePath("old.db").apply { parentFile!!.mkdirs() }, version)
            // Opening compares every table with what the new version expects and fails on any difference.
            val db = Room.databaseBuilder(context, ChatDatabase::class.java, "old.db")
                .addMigrations(ChatDatabase.MIGRATION_8_9, ChatDatabase.MIGRATION_9_10, ChatDatabase.MIGRATION_10_11, ChatDatabase.MIGRATION_11_12).build()
            val chats = db.messageDao().chats().first()
            assertEquals(listOf("Omar", "Zara"), chats.map { it.peer.name })
            assertEquals(listOf(1, 1), chats.map { it.unread })
            assertNull(chats[0].peer.publicKey)
            assertTrue(chats[1].peer.isFavorite)
            val zara = db.messageDao().thread(chats[1].peer.peerId, 50).first()
            assertEquals(listOf(MessageKind.IMAGE, MessageKind.TEXT, MessageKind.TEXT), zara.map { it.message.kind })
            assertEquals("/data/x/p.jpg", zara[0].attachment?.path?.removePrefix("file://"))
            assertEquals(listOf("it's me", "hello"), zara.drop(1).map { it.message.body })
            assertEquals(MessageStatus.DELIVERED, zara[1].message.status)
            assertEquals(MessageStatus.FAILED, db.messageDao().thread(chats[0].peer.peerId, 50).first()[0].message.status)
            db.close()
        }
    }

    @Test fun `a database too old to upgrade is set aside, not deleted`() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val file = context.getDatabasePath(ChatDatabase.NAME).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 5; it.execSQL("CREATE TABLE x (y)") }
        val db = ChatDatabase.open(context)
        db.openHelper.writableDatabase
        db.close()
        assertTrue(file.parentFile!!.list()!!.any { it.startsWith("chat_database_backup_v5") })
    }

    private fun memory() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ChatDatabase::class.java).allowMainThreadQueries().build()
    private fun message(id: String, peer: String, at: Long, outgoing: Boolean = false) =
        MessageEntity(id, peer, outgoing, MessageKind.TEXT, "text $id", at, at, if (outgoing) MessageStatus.WAITING else MessageStatus.RECEIVED, outgoing)

    @Test fun `chat list counts, sorts and hides blocked people`() = runBlocking {
        val db = memory()
        val people = db.peerDao()
        val messages = db.messageDao()
        for (id in listOf("a", "b", "c")) people.put(PeerEntity(id, id, 1))
        messages.insert(message("1", "a", 10)); messages.insert(message("2", "a", 20)); messages.insert(message("3", "b", 30)); messages.insert(message("4", "c", 40))
        assertEquals(-1L, messages.insert(message("4", "c", 40)))
        assertEquals(listOf("c", "b", "a"), messages.chats().first().map { it.peer.peerId })
        assertEquals(4, messages.unreadTotal().first())
        people.setPinned("a", true); people.setBlocked("c", true)
        assertEquals(listOf("a" to 2, "b" to 1), messages.chats().first().map { it.peer.peerId to it.unread })
        assertEquals(3, messages.unreadTotal().first())
        messages.markRead("a")
        assertEquals(1, messages.unreadTotal().first())
        // Saving a person again must not reset their messages.
        people.put(people.find("a")!!.copy(name = "Anna"))
        assertEquals("Anna", messages.chats().first()[0].peer.name)
        db.close()
    }

    @Test fun `edits and deletions only touch the author's own message`() = runBlocking {
        val db = memory()
        val messages = db.messageDao()
        messages.insert(message("1", "a", 10)); messages.insert(message("2", "a", 20, outgoing = true))
        assertEquals(0, messages.edit("1", "b", false, "hacked", 99))
        assertEquals(0, messages.edit("2", "a", false, "hacked", 99))
        assertEquals(1, messages.edit("1", "a", false, "newer", 50))
        assertEquals("an older edit arriving late is ignored", 0, messages.edit("1", "a", false, "older", 40))
        assertEquals(0, messages.retract("2", "a", false))
        assertEquals(1, messages.retract("1", "a", false))
        assertTrue(messages.find("1")!!.deleted)
        assertEquals("", messages.find("1")!!.body)
        assertEquals(0, messages.markSeenByPeer("b", listOf("2")))
        assertEquals(1, messages.markSeenByPeer("a", listOf("2")))
        assertEquals("a late delivery notice must not undo read", 0, messages.setStatus("2", MessageStatus.DELIVERED))
        db.close()
    }

    @Test fun `media, courier mail and posts are stored and cleaned up`() = runBlocking {
        val db = memory()
        val messages = db.messageDao()
        val photo = message("1", "a", 10).copy(kind = MessageKind.IMAGE)
        assertTrue(messages.insertWithMedia(photo, AttachmentEntity("1", "p.jpg", "image/jpeg", 10, ByteArray(32), ByteArray(32), "/x", MediaState.OFFERED, 0)))
        assertFalse(messages.insertWithMedia(photo, AttachmentEntity("1", "other", "image/jpeg", 10, ByteArray(32), ByteArray(32), "/y", MediaState.OFFERED, 0)))
        assertEquals("/x", messages.attachment("1")!!.path)
        messages.setProgress("1", MediaState.TRANSFERRING, 5)
        assertEquals(1, messages.unfinishedFrom("a").size)
        messages.delete("1")
        assertEquals(1, messages.deleteOrphanAttachments())

        db.courierDao().put(CourierRow("k", "s", "d", byteArrayOf(1), 1, true))
        db.courierDao().put(CourierRow("k", "s", "d", byteArrayOf(2), 1, true))
        assertEquals(2.toByte(), db.courierDao().all().single().payload[0])
        assertEquals(1, db.courierDao().remove(listOf("k", "missing")))

        db.roomDao().insert(RoomPostEntity("p", "", "a", "A", 1, "hi", 5, false))
        assertEquals(1, db.roomDao().posts("").first().size)
        assertTrue(db.roomDao().posts("ttsg1").first().isEmpty())
        assertEquals(1, db.roomDao().prune(6))
        db.close()
    }

    @Test fun `strangers are forgotten but contacts stay`() = runBlocking {
        val db = memory()
        val people = db.peerDao()
        people.put(PeerEntity("old", "x", 1, lastSeen = 1))
        people.put(PeerEntity("fav", "x", 1, lastSeen = 1, isFavorite = true))
        people.put(PeerEntity("chat", "x", 1, lastSeen = 1))
        db.messageDao().insert(message("1", "chat", 1))
        people.forgetStrangers(100)
        assertEquals(setOf("fav", "chat"), people.all().first().map { it.peerId }.toSet())
        db.close()
    }

    @Test fun `an earlier 2_0 build keeps its chats`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        context.deleteDatabase("eleven.db")
        val file = context.getDatabasePath("eleven.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val schema = JSONObject(File("schemas/${ChatDatabase::class.java.name}/11.json").readText()).getJSONObject("database")
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val table = tables.getJSONObject(i)
                val name = table.getString("tableName")
                db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", name))
                val indices = table.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", name))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO messages VALUES ('m', 'p', 0, 'TEXT', 'still here', 1, 1, 'RECEIVED', 0, 0, 0)")
            db.version = 11
        }
        val db = Room.databaseBuilder(context, ChatDatabase::class.java, "eleven.db").addMigrations(ChatDatabase.MIGRATION_11_12).build()
        assertEquals("still here", db.messageDao().find("m")!!.body)
        assertFalse(db.messageDao().wasRemoved("m", "p"))
        db.close()
    }

    @Test fun `removed messages are remembered for a while`() = runBlocking {
        val db = memory()
        val messages = db.messageDao()
        val now = MessageDao.REMEMBER_MS * 3
        for ((i, peer) in listOf("a", "a", "a", "b", "b").withIndex()) messages.insert(message("$i", peer, now))
        messages.insert(message("mine", "a", now, outgoing = true)); messages.insert(message("ancient", "a", 5))
        messages.removeForGood("0", now)
        assertNull(messages.find("0"))
        assertTrue(messages.wasRemoved("0", "a"))
        assertFalse("another person may use the same id", messages.wasRemoved("0", "b"))
        messages.removeThreadForGood("a", now)
        assertEquals(listOf(true, true, false, false, false), listOf("1", "2", "3", "mine", "ancient").map { messages.wasRemoved(it, if (it == "3") "b" else "a") })
        messages.removeAllForGood(now)
        assertTrue(messages.wasRemoved("3", "b") && messages.wasRemoved("4", "b"))
        messages.remember(RemovedRow("never seen", "b", now + 5))
        assertEquals(5, messages.forgetRemoved(now + 1))
        assertEquals(1, messages.removedCount("b"))
        db.close()
    }

    @Test fun `crowds are trimmed, chosen people are not`() = runBlocking {
        val db = memory()
        val people = db.peerDao()
        for (i in 1..20) people.put(PeerEntity("s$i", "x", 1, lastSeen = i + 100L))
        people.put(PeerEntity("fav", "x", 1, lastSeen = 1, isFavorite = true))
        people.put(PeerEntity("friend", "x", 1, lastSeen = 1)); people.put(PeerEntity("wrote", "x", 1, lastSeen = 1))
        db.messageDao().insert(message("1", "friend", 1, outgoing = true)); db.messageDao().insert(message("2", "wrote", 1))
        assertEquals(15, people.trimStrangers(5))
        assertEquals(setOf("s16", "s17", "s18", "s19", "s20", "fav", "friend", "wrote"), people.all().first().map { it.peerId }.toSet())
        assertEquals(setOf("fav", "friend"), people.chosen().first().toSet())
        assertTrue(db.messageDao().haveWrittenTo("friend"))
        assertFalse(db.messageDao().haveWrittenTo("wrote"))
        for (i in 1..9) db.roomDao().insert(RoomPostEntity("p$i", if (i > 6) "far" else "", "a", "A", 1, "hi", i.toLong(), false))
        db.roomDao().trim("", 2)
        assertEquals(listOf("p6", "p5"), db.roomDao().posts("").first().map { it.id })
        assertEquals(3, db.roomDao().posts("far").first().size)
        db.close()
    }
}
