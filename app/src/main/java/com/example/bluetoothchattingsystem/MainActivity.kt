package com.example.bluetoothchattingsystem

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bluetoothchattingsystem.data.Notifier
import com.example.bluetoothchattingsystem.data.ThemeMode
import com.example.bluetoothchattingsystem.ui.App
import com.example.bluetoothchattingsystem.ui.BChatTheme
import kotlinx.coroutines.channels.Channel

class MainActivity : ComponentActivity() {
    /** Chats to open because a notification was tapped. */
    private val openChat = Channel<String>(Channel.CONFLATED)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        val app = application as BChatApplication
        setContent {
            val settings by app.settings.state.collectAsStateWithLifecycle()
            val dark = when (settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(style, style)
            }
            BChatTheme(settings.theme) { App(app.repository, settings, openChat) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        intent?.getStringExtra(Notifier.EXTRA_PEER)?.let { openChat.trySend(it) }
    }
}
