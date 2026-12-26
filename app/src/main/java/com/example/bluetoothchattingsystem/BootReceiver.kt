package com.example.bluetoothchattingsystem

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Someone who chose to stay reachable stays so after the phone restarts or the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            ChatService.sync(context.applicationContext as BChatApplication)
        }
    }
}
