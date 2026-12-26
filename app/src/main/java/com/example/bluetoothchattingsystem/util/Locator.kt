package com.example.bluetoothchattingsystem.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.example.bluetoothchattingsystem.ble.has
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object Locator {
    fun allowed(context: Context) =
        context.has(Manifest.permission.ACCESS_COARSE_LOCATION) || context.has(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Works without internet when GPS can see the sky. Null rather than an old position when nothing answers in time. */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context): Location? {
        if (!allowed(context)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = manager.getProviders(true)
        val recent = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        if (recent != null && System.currentTimeMillis() - recent.time < 5 * 60_000) return recent
        for (provider in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
            if (provider !in providers) continue
            val fix = withTimeoutOrNull(if (provider == LocationManager.GPS_PROVIDER) 40_000 else 12_000) {
                suspendCancellableCoroutine { waiting ->
                    val cancel = CancellationSignal()
                    waiting.invokeOnCancellation { cancel.cancel() }
                    try {
                        LocationManagerCompat.getCurrentLocation(manager, provider, cancel, ContextCompat.getMainExecutor(context)) { waiting.resume(it) }
                    } catch (e: SecurityException) {
                        waiting.resume(null)
                    }
                }
            }
            if (fix != null) return fix
        }
        return null
    }
}
