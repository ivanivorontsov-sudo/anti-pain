package ru.ivanivorontsov.tropa.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.ivanivorontsov.tropa.R
import ru.ivanivorontsov.tropa.apps.AppsScreen
import ru.ivanivorontsov.tropa.apps.AppsViewModel
import ru.ivanivorontsov.tropa.files.Browse
import ru.ivanivorontsov.tropa.files.FilesScreen
import ru.ivanivorontsov.tropa.files.FilesViewModel
import ru.ivanivorontsov.tropa.player.MiniPlayer
import ru.ivanivorontsov.tropa.player.PipState
import ru.ivanivorontsov.tropa.player.PlayerScreen

private enum class Tab(val label: String) { Files("Файлы"), Apps("Приложения"), Player("Плеер") }

@Composable
fun Root() {
    val colors = LocalTropaColors.current
    val files = viewModel<FilesViewModel>()
    val apps = viewModel<AppsViewModel>()
    // Saveable: the open tab survives rotation, dark-mode switches and process restore.
    var tab by rememberSaveable { mutableStateOf(Tab.Files) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val inPip by PipState.inPip.collectAsState()
    // In the PiP window only the video is drawn: no bars, no insets.
    val bare = fullscreen || inPip
    val shown = if (inPip) Tab.Player else tab
    val snackbar = remember { SnackbarHostState() }
    val browse by files.browse.collectAsState()
    val selection by files.selection.collectAsState()
    LaunchedEffect(Unit) { UiBus.openPlayer.collect { tab = Tab.Player } }
    LaunchedEffect(Unit) { UiBus.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(tab) { if (tab != Tab.Player) fullscreen = false }
    // Opening the player tab re-reads the player folder, so files added meanwhile
    // are in the queue when the user gets there.
    LaunchedEffect(shown) {
        if (shown == Tab.Player) ru.ivanivorontsov.tropa.player.FolderWatcher.recheck()
    }
    BackHandler(enabled = tab == Tab.Files && (selection.isNotEmpty() || browse is Browse.Folder)) {
        files.back()
    }
    Scaffold(
        containerColor = colors.canvas,
        contentWindowInsets = if (bare) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
        snackbarHost = { if (!inPip) SnackbarHost(snackbar) },
        bottomBar = {
            if (!bare) {
                Column {
                    if (tab != Tab.Player) MiniPlayer { tab = Tab.Player }
                    NavigationBar(containerColor = colors.surface) {
                        Tab.entries.forEach { item ->
                            NavigationBarItem(
                                selected = tab == item,
                                onClick = { tab = item },
                                icon = {
                                    when (item) {
                                        Tab.Files -> Icon(painterResource(R.drawable.ic_folder), contentDescription = null)
                                        Tab.Apps -> Icon(painterResource(R.drawable.ic_grid), contentDescription = null)
                                        Tab.Player -> Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    }
                                },
                                label = { Text(item.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = colors.text,
                                    selectedTextColor = colors.text,
                                    unselectedIconColor = colors.muted,
                                    unselectedTextColor = colors.muted,
                                    indicatorColor = colors.elevated,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (shown) {
                Tab.Files -> FilesScreen(files) { tab = Tab.Player }
                Tab.Apps -> AppsScreen(apps, files)
                Tab.Player -> PlayerScreen { fullscreen = it }
            }
        }
    }
}
