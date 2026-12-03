package com.kitakkun.jetwhale.host.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.kitakkun.jetwhale.host.di.JetWhaleAppGraph

// This builds its entries from the whole dependency graph it takes as a context parameter, which a
// `@Preview` has no way to build.
@Suppress("KOTRAIL_COMPOSABLE_WITHOUT_PREVIEW")
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
context(appGraph: JetWhaleAppGraph)
fun JetWhaleNavDisplay(
    backStack: NavBackStack<NavKey>,
    modifier: Modifier = Modifier,
) {
    val listDetailSceneStrategy = rememberListDetailSceneStrategy<NavKey>()
    val dialogSceneStrategy = remember { StableDialogSceneStrategy<NavKey>() }
    val windowSceneStrategy = remember(backStack) {
        WindowSceneStrategy<NavKey> { contentKey ->
            // A NavEntry's contentKey defaults to its key's toString(), so the closed window's
            // entry is found by that string.
            backStack.removeAll { it.toString() == contentKey.toString() }
        }
    }

    NavDisplay<NavKey>(
        backStack = backStack,
        sceneStrategies = listOf(dialogSceneStrategy, windowSceneStrategy, listDetailSceneStrategy),
        transitionSpec = {
            ContentTransform(
                fadeIn(animationSpec = tween(100)),
                fadeOut(animationSpec = tween(100)),
            )
        },
        popTransitionSpec = {
            ContentTransform(
                fadeIn(animationSpec = tween(100)),
                fadeOut(animationSpec = tween(100)),
            )
        },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberRetainedNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            infoEntry(onClickOSSLicenses = { backStack.addSingleTop(LicensesNavKey) })
            emptyPluginEntry()
            settingsEntry(
                onClickClose = { backStack.removeIf { it is SettingsNavKey } },
                // At the bottom of the stack, not on top: dismissing a dialog pops the last entry,
                // so with the log viewer window last, closing Settings would close the log viewer
                // instead.
                onOpenLogViewer = { backStack.addSingleTop(0, LogViewerNavKey) },
            )
            licensesEntry(onClickBack = backStack::removeLastOrNull)
            logViewerEntry()
            mcpToolsEntry()
            appQaEntry()
            pluginEntries(
                isPoppedOut = backStack::isPluginPoppedOut,
                onBringBackToMainWindow = backStack::bringPluginBackToMainWindow,
            )
            disabledPluginEntry(onEnabled = backStack::openEnabledPlugin)
        },
        modifier = modifier.fillMaxSize(),
    )
}
