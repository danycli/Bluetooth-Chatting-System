package com.example.bluetoothchattingsystem

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.Settings
import com.example.bluetoothchattingsystem.data.local.ChatDatabase
import com.example.bluetoothchattingsystem.data.update.UpdateCheckWorker
import java.util.concurrent.TimeUnit

class BChatApplication : Application() {
    val settings by lazy { Settings(this) }
    val repository by lazy { ChatRepository(this, ChatDatabase.open(this), settings) }

    override fun onCreate() {
        super.onCreate()
        rememberCrashes()
        registerActivityLifecycleCallbacks(Visibility())
        repository.start()
        // Scheduled by earlier versions; its code no longer exists.
        WorkManager.getInstance(this).cancelUniqueWork("MacRotationWork")
        scheduleUpdateChecks(settings.now.updates)
    }

    fun scheduleUpdateChecks(on: Boolean) {
        val work = WorkManager.getInstance(this)
        if (!on) {
            work.cancelUniqueWork(UPDATE_WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(UPDATE_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Keeps the last crash on the phone, to be shared from Settings if the person wants to. */
    private fun rememberCrashes() {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            getSharedPreferences("crash_prefs", MODE_PRIVATE).edit(commit = true) { putString("last_crash", Log.getStackTraceString(error)) }
            next?.uncaughtException(thread, error)
        }
    }

    private inner class Visibility : ActivityLifecycleCallbacks {
        private var started = 0

        override fun onActivityStarted(activity: Activity) {
            if (started++ == 0) {
                repository.setVisible(true)
                if (settings.now.onboarded && !settings.now.demo) repository.radio.start()
                ChatService.sync(this@BChatApplication)
            }
        }

        override fun onActivityStopped(activity: Activity) {
            // Turning the phone is not leaving the app.
            if (--started == 0 && !activity.isChangingConfigurations) {
                repository.setVisible(false)
                if (!settings.now.background) repository.radio.stop()
            }
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private companion object {
        const val UPDATE_WORK = "UpdateCheckWork"
    }
}
