package app.tunnellock.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tunnellock.R
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.tl

enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, TunnelIcons.Home),
    SERVERS(R.string.tab_servers, TunnelIcons.Servers),
    APPS(R.string.tab_apps, TunnelIcons.Apps),
    SETTINGS(R.string.tab_settings, TunnelIcons.Settings),
}

/** The app inside the secure space. */
@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { vm.ensureGuard() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    BackHandler(enabled = tab != Tab.HOME) { tab = Tab.HOME }

    Scaffold(
        containerColor = tl.bg,
        bottomBar = { TabBar(tab) { tab = it } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Only the bottom: every tab paints its dark header under the status bar.
        Box(Modifier.padding(bottom = padding.calculateBottomPadding()).fillMaxSize()) {
            when (tab) {
                Tab.HOME -> HomeScreen(vm, onOpen = { tab = it })
                Tab.SERVERS -> ServersScreen(vm)
                Tab.APPS -> AppsScreen(vm)
                Tab.SETTINGS -> SettingsScreen(vm)
            }
        }
    }
}

@Composable
fun TabBar(tab: Tab, onSelect: (Tab) -> Unit) {
    Column {
        Line()
        NavigationBar(containerColor = tl.surface, tonalElevation = 0.dp) {
            Tab.entries.forEach { item ->
                NavigationBarItem(
                    selected = tab == item,
                    onClick = { onSelect(item) },
                    icon = { Icon(item.icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                    label = { Text(stringResource(item.label), style = MaterialTheme.typography.labelSmall) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = tl.brand,
                        selectedTextColor = tl.brand,
                        indicatorColor = tl.soft,
                        unselectedIconColor = tl.muted,
                        unselectedTextColor = tl.muted,
                    ),
                )
            }
        }
    }
}
