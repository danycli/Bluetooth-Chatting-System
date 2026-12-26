package com.example.bluetoothchattingsystem

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.example.bluetoothchattingsystem.data.update.AppUpdateInfo
import com.example.bluetoothchattingsystem.data.update.AppUpdateManager
import com.example.bluetoothchattingsystem.data.update.UpdateSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.util.Log
import io.mockk.mockkStatic

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppUpdateManagerTest {

    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var packageManager: PackageManager
    private lateinit var primarySource: UpdateSource
    private lateinit var fallbackSource: UpdateSource

    @Before
    fun setup() {
        context = mockk()
        prefs = mockk(relaxed = true)
        packageManager = mockk()
        primarySource = mockk()
        fallbackSource = mockk()

        every { context.getSharedPreferences(any(), any()) } returns prefs
        every { context.packageName } returns "com.example.bluetoothchattingsystem"
        every { context.packageManager } returns packageManager
        
        // Mock current installation as versionCode = 1
        val pkgInfo = PackageInfo().apply {
            versionName = "1.0.0"
            versionCode = 1
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                longVersionCode = 1L
            }
        }
        every { packageManager.getPackageInfo(any<String>(), any<Int>()) } returns pkgInfo
    }

    @Test
    fun onlyStoresTakeOverUpdates() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val installer = org.robolectric.Shadows.shadowOf(app.packageManager)
        for ((name, expected) in listOf("com.android.vending" to true, "org.fdroid.fdroid" to true, "com.google.android.packageinstaller" to false)) {
            installer.setInstallSourceInfo(app.packageName, name, name)
            org.junit.Assert.assertEquals(name, expected, AppUpdateManager.updatesByStore(app))
        }
    }

    @Test
    fun testVersionCodeComparisonPrefersNewerVersion() = runBlocking {
        // Latest version is 2
        coEvery { primarySource.fetchLatestVersion() } returns AppUpdateInfo(
            versionName = "1.0.0-beta",
            versionCode = 2,
            releaseNotes = "",
            releaseDate = "",
            downloadUrl = ""
        )

        val manager = AppUpdateManager(context, primarySource, fallbackSource)
        val update = manager.checkForUpdates(force = true)

        assertNotNull("Should return update when latest versionCode (2) > installed versionCode (1)", update)
    }

    @Test
    fun testVersionCodeComparisonIgnoresOlderVersion() = runBlocking {
        // Latest version on GitHub is 0 (old build)
        coEvery { primarySource.fetchLatestVersion() } returns AppUpdateInfo(
            versionName = "2.0.0", // versionName looks newer
            versionCode = 0,       // but versionCode is older
            releaseNotes = "",
            releaseDate = "",
            downloadUrl = ""
        )

        val manager = AppUpdateManager(context, primarySource, fallbackSource)
        val update = manager.checkForUpdates(force = true)

        assertNull("Should ignore update when latest versionCode (0) <= installed versionCode (1)", update)
    }
}
