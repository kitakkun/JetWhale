package com.kitakkun.jetwhale.host.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.kitakkun.jetwhale.host.LocalComposeWindow
import com.kitakkun.jetwhale.host.Res
import com.kitakkun.jetwhale.host.app_qa_window_title
import com.kitakkun.jetwhale.host.appqa.screen.AppQaScreenRoot
import com.kitakkun.jetwhale.host.di.JetWhaleAppGraph
import com.kitakkun.jetwhale.host.drawer.McpToolsScreenRoot
import com.kitakkun.jetwhale.host.log_viewer_window_title
import com.kitakkun.jetwhale.host.plugin.PluginScreenRoot
import com.kitakkun.jetwhale.host.screen.DisabledPluginScreenRoot
import com.kitakkun.jetwhale.host.screen.EmptyPluginScreen
import com.kitakkun.jetwhale.host.screen.InfoScreen
import com.kitakkun.jetwhale.host.settings.SettingsScreenRoot
import com.kitakkun.jetwhale.host.settings.licenses.LicensesScreenRoot
import com.kitakkun.jetwhale.host.settings.logviewer.LogViewerScreenRoot
import com.kitakkun.jetwhale.host.ui.JwSurface
import com.kitakkun.jetwhale.host.ui.JwText
import org.jetbrains.compose.resources.stringResource

fun EntryProviderScope<NavKey>.infoEntry(
    onClickOSSLicenses: () -> Unit,
) {
    entry<InfoNavKey>(
        metadata = StableDialogSceneStrategy.dialog(),
    ) {
        InfoScreen(
            onClickOSSLicenses = onClickOSSLicenses,
        )
    }
}

fun EntryProviderScope<NavKey>.emptyPluginEntry() {
    entry<EmptyPluginNavKey> {
        EmptyPluginScreen()
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.pluginEntries(
    isPoppedOut: (pluginId: String, sessionId: String) -> Boolean,
    onBringBackToMainWindow: (pluginId: String, sessionId: String) -> Unit,
) {
    entry<PluginNavKey> { navKey ->
        context(
            retain {
                appGraph.pluginScreenContextFactory.create(
                    pluginId = navKey.pluginId,
                    sessionId = navKey.sessionId,
                )
            },
        ) {
            if (isPoppedOut(navKey.pluginId, navKey.sessionId)) {
                PluginPoppedOutScreen(
                    onBringBackToMainWindow = {
                        onBringBackToMainWindow(navKey.pluginId, navKey.sessionId)
                    },
                )
            } else {
                PluginScreenRoot()
            }
        }
    }
    entry<PluginPopoutNavKey>(
        metadata = WindowSceneStrategy.window(
            WindowProperties(
                width = 800.dp,
                height = 600.dp,
            ),
        ),
    ) { navKey ->
        val window = LocalComposeWindow.current

        LaunchedEffect(window, navKey) {
            window.title = "${navKey.pluginName} on ${navKey.sessionId}"
        }

        context(
            retain {
                appGraph.pluginScreenContextFactory.create(
                    pluginId = navKey.pluginId,
                    sessionId = navKey.sessionId,
                )
            },
        ) {
            JwSurface(modifier = Modifier.fillMaxSize()) {
                PluginScreenRoot()
            }
        }
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.disabledPluginEntry(onEnabled: (DisabledPluginNavKey) -> Unit) {
    entry<DisabledPluginNavKey> { navKey ->
        context(retain { appGraph.disabledPluginScreenContext }) {
            DisabledPluginScreenRoot(navKey = navKey, onEnabled = { onEnabled(navKey) })
        }
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.settingsEntry(
    onClickClose: () -> Unit,
    onOpenLogViewer: () -> Unit,
) {
    entry<SettingsNavKey>(
        metadata = StableDialogSceneStrategy.dialog(
            dialogProperties = DialogProperties(
                usePlatformDefaultWidth = false,
            ),
        ),
    ) { navKey ->
        context(
            retain {
                appGraph.settingsScreenContext
            },
        ) {
            SettingsScreenRoot(
                initialPage = navKey.initialPage,
                onClickClose = onClickClose,
                onOpenLogViewer = onOpenLogViewer,
            )
        }
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.licensesEntry(
    onClickBack: () -> Unit,
) {
    entry<LicensesNavKey>(
        metadata = StableDialogSceneStrategy.dialog(
            dialogProperties = DialogProperties(
                usePlatformDefaultWidth = false,
            ),
        ),
    ) {
        context(
            retain {
                appGraph.licensesScreenContext
            },
        ) {
            LicensesScreenRoot(
                onClickBack = onClickBack,
            )
        }
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.logViewerEntry() {
    entry<LogViewerNavKey>(
        metadata = WindowSceneStrategy.window(
            WindowProperties(
                width = 1000.dp,
                height = 700.dp,
            ),
        ),
    ) {
        val window = LocalComposeWindow.current
        val windowTitle = stringResource(Res.string.log_viewer_window_title)

        LaunchedEffect(window) {
            window.title = windowTitle
        }

        context(
            retain {
                appGraph.settingsScreenContext
            },
        ) {
            LogViewerScreenRoot()
        }
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.mcpToolsEntry() {
    entry<McpToolsNavKey>(
        metadata = StableDialogSceneStrategy.dialog(
            dialogProperties = DialogProperties(
                usePlatformDefaultWidth = false,
            ),
        ),
    ) { navKey ->
        context(
            retain {
                appGraph.mcpToolsScreenContext
            },
        ) {
            McpToolsScreenRoot(
                initialPluginId = navKey.pluginId,
                initialSessionId = navKey.sessionId,
                initialTab = navKey.initialTab,
            )
        }
    }
}

context(appGraph: JetWhaleAppGraph)
fun EntryProviderScope<NavKey>.appQaEntry() {
    entry<AppQaNavKey>(
        metadata = WindowSceneStrategy.window(
            WindowProperties(
                width = 1280.dp,
                height = 820.dp,
            ),
        ),
    ) {
        val window = LocalComposeWindow.current
        val windowTitle = stringResource(Res.string.app_qa_window_title)

        LaunchedEffect(window) {
            window.title = windowTitle
        }

        context(retain { appGraph.appQaScreenContext }) {
            AppQaScreenRoot()
        }
    }
}
