package com.example.bluetoothchattingsystem.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.example.bluetoothchattingsystem.data.ChatRepository
import com.example.bluetoothchattingsystem.data.SettingsState
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.Serializable

@Serializable data object HomeKey : NavKey
@Serializable data class ThreadKey(val peerId: String) : NavKey
@Serializable data class PersonKey(val peerId: String) : NavKey
@Serializable data object MyCodeKey : NavKey

@Composable
fun App(repository: ChatRepository, settings: SettingsState, openChat: Channel<String>) {
    if (!settings.onboarded) {
        Onboarding(repository)
        return
    }
    val stack = rememberNavBackStack(HomeKey)
    fun open(key: NavKey) {
        if (stack.lastOrNull() != key) stack.add(key)
    }
    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
    LaunchedEffect(Unit) {
        for (peerId in openChat) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            stack.add(ThreadKey(peerId))
        }
    }
    NavDisplay(
        backStack = stack,
        modifier = Modifier.background(MaterialTheme.colorScheme.background),
        onBack = ::back,
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
        entryProvider = entryProvider {
            entry<HomeKey> { Home(repository, settings, ::open) }
            entry<ThreadKey> { key -> ThreadScreen(repository, key.peerId, onBack = ::back, onPerson = { open(PersonKey(key.peerId)) }) }
            entry<PersonKey> { key -> PersonScreen(repository, key.peerId, onBack = ::back) }
            entry<MyCodeKey> { MyCodeScreen(repository, settings, onBack = ::back, onChat = { back(); open(ThreadKey(it)) }) }
        }
    )
}

private enum class Tab(val label: String, val icon: ImageVector) {
    CHATS("Chats", Icons.AutoMirrored.Rounded.Chat),
    NEARBY("Nearby", Icons.Rounded.Radar),
    ROOM("Around", Icons.Rounded.Campaign),
    YOU("You", Icons.Rounded.Person)
}

@Composable
private fun Home(repository: ChatRepository, settings: SettingsState, open: (NavKey) -> Unit) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val unread by repository.unread.collectAsStateWithLifecycle(0)
    val holder = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val tab = Tab.entries[index]
    androidx.activity.compose.BackHandler(index != 0) { index = 0 }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = t == tab, onClick = { index = t.ordinal },
                        icon = {
                            BadgedBox({ if (t == Tab.CHATS && unread > 0) Badge { Text(if (unread > 99) "99+" else "$unread") } }) { Icon(t.icon, null) }
                        },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer, indicatorColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    )
                }
            }
        }
    ) { padding ->
        val bar = PaddingValues(bottom = padding.calculateBottomPadding())
        // Consumed, or a text box would rise by the height of the bar on top of the keyboard's.
        Box(Modifier.fillMaxSize().padding(bar).consumeWindowInsets(bar)) {
            holder.SaveableStateProvider(tab.name) {
                when (tab) {
                    Tab.CHATS -> ChatsScreen(repository, settings, snackbar, onOpen = { open(ThreadKey(it)) }, onFind = { index = Tab.NEARBY.ordinal })
                    Tab.NEARBY -> NearbyScreen(repository, settings, snackbar, onOpen = { open(ThreadKey(it)) }, onMyCode = { open(MyCodeKey) })
                    Tab.ROOM -> RoomScreen(repository, settings, snackbar)
                    Tab.YOU -> SettingsScreen(repository, settings, snackbar, onMyCode = { open(MyCodeKey) })
                }
            }
        }
    }
}
