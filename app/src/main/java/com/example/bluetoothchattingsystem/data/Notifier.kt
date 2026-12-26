package com.example.bluetoothchattingsystem.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.SoundPool
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.bluetoothchattingsystem.MainActivity
import com.example.bluetoothchattingsystem.R
import com.example.bluetoothchattingsystem.ble.has
import com.example.bluetoothchattingsystem.ui.AvatarColors
import com.example.bluetoothchattingsystem.ui.initialsOf

class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val threads = HashMap<String, Thread>()
    // By name, because the channel keeps this address while resource numbers change between versions.
    private val messageSound = Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/raw/${context.resources.getResourceEntryName(R.raw.message)}")
    private val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()
    ).build()
    private val pop = pool.load(context, R.raw.pop, 1)

    init {
        if (Build.VERSION.SDK_INT >= 26) {
            val system = context.getSystemService(NotificationManager::class.java)
            // A channel's sound cannot be changed later, so this one replaces "messages" and keeps its importance.
            val importance = system.getNotificationChannel("messages")?.importance ?: NotificationManager.IMPORTANCE_HIGH
            system.createNotificationChannel(NotificationChannel(MESSAGES, "Messages", importance).apply {
                description = "New messages from people you chat with"
                setSound(
                    messageSound,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                )
                enableVibration(true)
                vibrationPattern = VIBRATION
                enableLights(true)
                lightColor = ContextCompat.getColor(context, R.color.brand)
            })
            system.deleteNotificationChannel("messages")
            system.createNotificationChannel(NotificationChannel(SERVICE, "Staying reachable", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while B-Chat keeps receiving messages in the background"
                setShowBadge(false)
            })
            system.createNotificationChannel(NotificationChannel(UPDATES, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
            system.deleteNotificationChannel("bchat_messages_channel")
            system.deleteNotificationChannel("bchat_service_channel")
            system.deleteNotificationChannel("bchat_updates_channel")
        }
    }

    fun chime() {
        pool.play(pop, 0.6f, 0.6f, 1, 0, 1f)
    }

    @Synchronized
    fun message(peerId: String, name: String, avatarId: Int, text: String, at: Long) {
        val sender = Person.Builder().setName(name).setKey(peerId).setIcon(IconCompat.createWithBitmap(avatar(name, avatarId))).build()
        val thread = threads.getOrPut(peerId) { Thread(NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())) }
        thread.sender = sender
        thread.style.addMessage(text, at, sender)
        show(peerId, thread, again = false)
    }

    /** Adds a reply sent from the notification. Until it is posted again, Android shows the reply as still being sent. */
    @Synchronized
    fun replied(peerId: String, text: String, at: Long) {
        val thread = threads[peerId]
        if (thread == null) {
            manager.cancel(peerId, MESSAGE_ID)
            return
        }
        thread.style.addMessage(text, at, null as Person?)
        show(peerId, thread, again = true)
    }

    /** Swiped away: the next message starts a new notification instead of repeating these. */
    @Synchronized
    fun dismissed(peerId: String) {
        threads.remove(peerId)
    }

    @SuppressLint("MissingPermission")
    private fun show(peerId: String, thread: Thread, again: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 && !context.has(Manifest.permission.POST_NOTIFICATIONS)) return
        val reply = NotificationCompat.Action.Builder(R.drawable.ic_notification, "Reply", action(NotificationActions.REPLY, peerId, mutable = true))
            .addRemoteInput(RemoteInput.Builder(NotificationActions.TEXT).setLabel("Message").build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .setAllowGeneratedReplies(false)
            .setAuthenticationRequired(true)
            .build()
        val read = NotificationCompat.Action.Builder(R.drawable.ic_notification, "Mark as read", action(NotificationActions.READ, peerId))
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
        // On a lock screen that hides private content.
        val hidden = base(MESSAGES).setContentTitle("B-Chat").setContentText("New message").build()
        val note = base(MESSAGES)
            .setStyle(thread.style)
            .setLargeIcon(thread.sender?.icon?.bitmap)
            .setContentIntent(open(peerId))
            .setDeleteIntent(action(NotificationActions.DISMISS, peerId))
            .addAction(reply)
            .addAction(read)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(hidden)
            .setSound(messageSound)
            .setVibrate(VIBRATION)
            .setLights(ContextCompat.getColor(context, R.color.brand), 700, 2_500)
            .setOnlyAlertOnce(again)
            .setAutoCancel(true)
            .build()
        manager.notify(peerId, MESSAGE_ID, note)
    }

    private fun base(channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(ContextCompat.getColor(context, R.color.brand))

    /** The same circle with initials that the app shows for this person. */
    private fun avatar(name: String, avatarId: Int): Bitmap {
        val size = (48 * context.resources.displayMetrics.density).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = AvatarColors[Math.floorMod(avatarId - 1, AvatarColors.size)].toArgb()
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = Color.WHITE
        paint.textSize = size * 0.38f
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText(initialsOf(name), size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        return bitmap
    }

    @Synchronized
    fun clear(peerId: String) {
        threads.remove(peerId)
        manager.cancel(peerId, MESSAGE_ID)
    }

    @Synchronized
    fun clearAll() {
        // Also those from before this start, which nobody here remembers.
        threads.clear()
        manager.cancelAll()
    }

    fun service(text: String): Notification = base(SERVICE)
        .setContentTitle("B-Chat is reachable")
        .setContentText(text)
        .setContentIntent(open(null))
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .build()

    private class Thread(val style: NotificationCompat.MessagingStyle) {
        var sender: Person? = null
    }

    private fun action(name: String, peerId: String, mutable: Boolean = false): PendingIntent {
        val intent = Intent(context, NotificationActions::class.java).setAction(name).putExtra(EXTRA_PEER, peerId)
            // Extras don't count when Android compares these, so each person needs an address of their own.
            .setData(Uri.fromParts("bchat", peerId, null))
        val change = when {
            !mutable -> PendingIntent.FLAG_IMMUTABLE
            Build.VERSION.SDK_INT >= 31 -> PendingIntent.FLAG_MUTABLE
            else -> 0
        }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or change)
    }

    private fun open(peerId: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (peerId != null) intent.putExtra(EXTRA_PEER, peerId)
        return PendingIntent.getActivity(
            context, peerId?.hashCode() ?: 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val EXTRA_PEER = "peer"
        const val SERVICE_ID = 1
        const val UPDATES = "updates"
        const val MESSAGES = "messages_2"
        private val VIBRATION = longArrayOf(0, 35, 70, 55)
        private const val SERVICE = "service"
        private const val MESSAGE_ID = 2
    }
}
