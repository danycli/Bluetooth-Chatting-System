package com.example.bluetoothchattingsystem.data

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30])
class NotifierTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val system = app.getSystemService(NotificationManager::class.java)
    private lateinit var notifier: Notifier

    @Before
    fun setUp() {
        system.createNotificationChannel(NotificationChannel("messages", "Messages", NotificationManager.IMPORTANCE_LOW))
        notifier = Notifier(app)
    }

    private fun shown(): List<Notification> = shadowOf(system).allNotifications
    private fun texts() = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shown().single())!!.messages.map { it.text.toString() }

    @Test
    fun `the message channel has the app's own sound and keeps the chosen importance`() {
        val channel = system.getNotificationChannel(Notifier.MESSAGES)
        assertEquals("android.resource://${app.packageName}/raw/message", channel.sound.toString())
        assertTrue(app.resources.getIdentifier("message", "raw", app.packageName) != 0)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(system.getNotificationChannel("messages"))
    }

    @Test
    fun `a message shows who wrote it and can be answered in place`() {
        notifier.message("p1", "Zara Khan", 2, "hello", 1_000)
        val note = shown().single()
        assertEquals(listOf("Reply", "Mark as read"), note.actions.map { it.title.toString() })
        assertEquals(NotificationActions.TEXT, note.actions[0].remoteInputs.single().resultKey)
        assertNotNull(note.getLargeIcon())
        assertEquals("New message", note.publicVersion.extras.getCharSequence("android.text").toString())
    }

    @Test
    fun `a reply joins the conversation without sounding again`() {
        notifier.message("p1", "Zara", 2, "hello", 1_000)
        notifier.replied("p1", "hi", 2_000)
        assertEquals(listOf("hello", "hi"), texts())
        assertTrue(shown().single().flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        notifier.message("p1", "Zara", 2, "how are you", 3_000)
        assertTrue(shown().single().flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)
    }

    @Test
    fun `messages that were swiped away do not come back`() {
        notifier.message("p1", "Zara", 2, "old", 1_000)
        notifier.dismissed("p1")
        notifier.message("p1", "Zara", 2, "new", 2_000)
        assertEquals(listOf("new"), texts())
    }

    @Test
    fun `people have separate buttons`() {
        notifier.message("p1", "Zara", 2, "a", 1_000)
        notifier.message("p2", "Omar", 3, "b", 1_000)
        val targets = shown().map { shadowOf(it.actions[0].actionIntent).savedIntent.getStringExtra(Notifier.EXTRA_PEER) }
        assertEquals(setOf("p1", "p2"), targets.toSet())
    }
}
