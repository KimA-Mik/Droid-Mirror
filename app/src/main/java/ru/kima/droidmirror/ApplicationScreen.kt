package ru.kima.droidmirror

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import ru.kima.droidmirror.feature.host.HostScreen
import ru.kima.droidmirror.feature.settings.SettingsScreen
import ru.kima.droidmirror.feature.viewer.ConnectScreen
import ru.kima.droidmirror.feature.viewer.ViewerScreen

private enum class TopLevelTab(
    val route: NavKey,
    @StringRes val labelRes: Int,
    val icon: ImageVector,
) {
    CONNECT(ConnectRoute, R.string.nav_connect, Icons.Rounded.Devices),
    HOST(HostRoute, R.string.nav_host, Icons.AutoMirrored.Rounded.ScreenShare),
    SETTINGS(SettingsRoute, R.string.nav_settings, Icons.Rounded.Settings),
}

@Composable
fun ApplicationScreen() {
    val backStack = rememberNavBackStack(ConnectRoute)
    val selectedTab = when (backStack.firstOrNull()) {
        HostRoute -> TopLevelTab.HOST
        SettingsRoute -> TopLevelTab.SETTINGS
        else -> TopLevelTab.CONNECT
    }
    val showChrome = backStack.lastOrNull() != ViewerRoute

    val onSelectTab: (TopLevelTab) -> Unit = { tab ->
        if (backStack.lastOrNull() != tab.route) {
            backStack.clear()
            backStack.add(tab.route)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= WIDE_LAYOUT_MIN_WIDTH

            when {
                !showChrome -> {
                    AppNavDisplay(
                        backStack = backStack,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                useNavigationRail -> {
                    Row(modifier = Modifier.fillMaxSize()) {
                        NavigationRail(modifier = Modifier.fillMaxHeight()) {
                            Column(
                                modifier = Modifier.fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(
                                    space = 4.dp,
                                    alignment = Alignment.CenterVertically,
                                ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                TopLevelTab.entries.forEach { tab ->
                                    NavigationRailItem(
                                        selected = tab == selectedTab,
                                        onClick = { onSelectTab(tab) },
                                        icon = {
                                            Icon(
                                                imageVector = tab.icon,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text(stringResource(tab.labelRes)) },
                                    )
                                }
                            }
                        }
                        AppNavDisplay(
                            backStack = backStack,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.safeDrawing),
                        )
                    }
                }

                else -> {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        bottomBar = {
                            NavigationBar {
                                TopLevelTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = tab == selectedTab,
                                        onClick = { onSelectTab(tab) },
                                        icon = {
                                            Icon(
                                                imageVector = tab.icon,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text(stringResource(tab.labelRes)) },
                                    )
                                }
                            }
                        },
                    ) { innerPadding ->
                        AppNavDisplay(
                            backStack = backStack,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppNavDisplay(
    backStack: NavBackStack<NavKey>,
    modifier: Modifier,
) {
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        onBack = {
            if (backStack.size > 1) {
                backStack.removeAt(backStack.lastIndex)
            }
        },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<ConnectRoute> {
                ConnectScreen(
                    onOpenViewer = {
                        if (backStack.lastOrNull() != ViewerRoute) {
                            backStack.add(ViewerRoute)
                        }
                    },
                )
            }
            entry<HostRoute> {
                HostScreen()
            }
            entry<SettingsRoute> {
                SettingsScreen()
            }
            entry<ViewerRoute> {
                ViewerScreen(
                    onClose = {
                        if (backStack.lastOrNull() == ViewerRoute) {
                            backStack.removeAt(backStack.lastIndex)
                        }
                    },
                )
            }
        },
    )
}

private val WIDE_LAYOUT_MIN_WIDTH = 600.dp
