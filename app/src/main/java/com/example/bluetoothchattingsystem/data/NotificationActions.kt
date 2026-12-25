package com.example.bluetoothchattingsystem.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.example.bluetoothchattingsystem.BChatApplication

/** The buttons on a message notification. */
class NotificationActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val repository = (context.applicationContext as BChatApplication).repository
        val peerId = intent.getStringExtra(Notifier.EXTRA_PEER) ?: return
        val pending = goAsync()
        val done = { pending.finish() }
        when (intent.action) {
            REPLY -> repository.replyFromNotification(peerId, RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TEXT)?.toString().orEmpty(), done)
            READ -> repository.readFromNotification(peerId, done)
            else -> {
                repository.notificationDismissed(peerId)
                done()
            }
        }
    }

    companion object {
        const val REPLY = "reply"
        const val READ = "read"
        const val DISMISS = "dismiss"
        const val TEXT = "text"
    }
}
