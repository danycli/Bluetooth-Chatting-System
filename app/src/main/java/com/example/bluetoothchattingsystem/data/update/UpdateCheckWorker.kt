package com.example.bluetoothchattingsystem.data.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.bluetoothchattingsystem.R
import com.example.bluetoothchattingsystem.data.Notifier
import com.example.bluetoothchattingsystem.data.Settings

class UpdateCheckWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        private const val NOTIFICATION_ID = 1002
    }

    override suspend fun doWork(): Result {
        Log.d("UpdateCheckWorker", "Background periodic update check running...")
        
        val updatesEnabled = Settings(applicationContext).now.updates

        if (!updatesEnabled || AppUpdateManager.updatesByStore(applicationContext)) {
            Log.d("UpdateCheckWorker", "Update checks are off, or a store takes care of them.")
            return Result.success()
        }

        val updateManager = AppUpdateManager(applicationContext)

        try {
            val updateInfo = updateManager.checkForUpdates(force = false)
            if (updateInfo != null) {
                Log.i("UpdateCheckWorker", "New update available: ${updateInfo.versionName}. Sending notification.")
                sendUpdateNotification(updateInfo)
            }
            return Result.success()
        } catch (e: Exception) {
            Log.e("UpdateCheckWorker", "Error checking for updates in background", e)
            return Result.retry()
        }
    }

    private fun sendUpdateNotification(updateInfo: AppUpdateInfo) {
        val context = applicationContext
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(updateInfo.downloadUrl))
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, Notifier.UPDATES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(context, R.color.brand))
            .setContentTitle("A new version of B-Chat is ready")
            .setContentText("Tap to download version ${updateInfo.versionName}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Tap to download version ${updateInfo.versionName}\n\n${updateInfo.releaseNotes}"
            ))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
