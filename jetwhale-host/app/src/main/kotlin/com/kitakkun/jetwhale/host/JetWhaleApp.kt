package com.kitakkun.jetwhale.host

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.savedstate.serialization.SavedStateConfiguration
import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.TrackedRun
import com.kitakkun.jetwhale.host.architecture.SoilDataBoundary
import com.kitakkun.jetwhale.host.architecture.SoilFallbackDefaults
import com.kitakkun.jetwhale.host.component.HostRestartFailedBanner
import com.kitakkun.jetwhale.host.component.HostSetAsideBanner
import com.kitakkun.jetwhale.host.component.HostUpdateBanner
import com.kitakkun.jetwhale.host.component.PluginJarArrivalBanner
import com.kitakkun.jetwhale.host.di.JetWhaleAppGraph
import com.kitakkun.jetwhale.host.drawer.ToolingScaffoldRoot
import com.kitakkun.jetwhale.host.model.AppLanguage
import com.kitakkun.jetwhale.host.model.HostLaunch
import com.kitakkun.jetwhale.host.model.HostUpdateStatus
import com.kitakkun.jetwhale.host.model.JetWhaleColorScheme
import com.kitakkun.jetwhale.host.model.PostponeArrivedPluginJarRequest
import com.kitakkun.jetwhale.host.model.TrustPluginRequest
import com.kitakkun.jetwhale.host.navigation.DisabledPluginNavKey
import com.kitakkun.jetwhale.host.navigation.EmptyPluginNavKey
import com.kitakkun.jetwhale.host.navigation.InfoNavKey
import com.kitakkun.jetwhale.host.navigation.JetWhaleNavDisplay
import com.kitakkun.jetwhale.host.navigation.LicensesNavKey
import com.kitakkun.jetwhale.host.navigation.LogViewerNavKey
import com.kitakkun.jetwhale.host.navigation.PluginNavKey
import com.kitakkun.jetwhale.host.navigation.PluginPopoutNavKey
import com.kitakkun.jetwhale.host.navigation.SettingsNavKey
import com.kitakkun.jetwhale.host.navigation.addSingleTop
import com.kitakkun.jetwhale.host.navigation.bringPluginBackToMainWindow
import com.kitakkun.jetwhale.host.navigation.followPluginToSession
import com.kitakkun.jetwhale.host.navigation.isPluginPoppedOut
import com.kitakkun.jetwhale.host.navigation.openAppQaWindow
import com.kitakkun.jetwhale.host.navigation.openInfo
import com.kitakkun.jetwhale.host.navigation.openMcpTools
import com.kitakkun.jetwhale.host.navigation.openSettings
import com.kitakkun.jetwhale.host.navigation.removeAppPluginEntries
import com.kitakkun.jetwhale.host.navigation.toHostDestination
import com.kitakkun.jetwhale.host.settings.SettingsScreenPage
import com.kitakkun.jetwhale.host.theme.AppEnvironment
import com.kitakkun.jetwhale.host.theme.HostTheme
import com.kitakkun.jetwhale.host.theme.clearFocusOnBlankPress
import com.kitakkun.jetwhale.host.ui.JwSurface
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.modules.SerializersModule
import org.slf4j.LoggerFactory
import soil.query.compose.SwrClientProvider
import soil.query.compose.rememberMutation
import soil.query.compose.rememberSubscription
import java.awt.Desktop
import java.io.IOException
import java.nio.file.Path

// The window's entry point takes its whole dependency graph as a context parameter, which a
// `@Preview` has no way to build.
@Suppress("KOTRAIL_COMPOSABLE_WITHOUT_PREVIEW")
@Composable
context(appGraph: JetWhaleAppGraph)
fun JetWhaleApp() {
    val backStack = rememberNavBackStack(
        configuration = SavedStateConfiguration {
            serializersModule = SerializersModule {
                polymorphic(NavKey::class, EmptyPluginNavKey::class, EmptyPluginNavKey.serializer())
                polymorphic(NavKey::class, SettingsNavKey::class, SettingsNavKey.serializer())
                polymorphic(NavKey::class, InfoNavKey::class, InfoNavKey.serializer())
                polymorphic(NavKey::class, PluginNavKey::class, PluginNavKey.serializer())
                polymorphic(NavKey::class, DisabledPluginNavKey::class, DisabledPluginNavKey.serializer())
                polymorphic(NavKey::class, LicensesNavKey::class, LicensesNavKey.serializer())
            }
        },
        EmptyPluginNavKey,
    )

    HostWindowEffects(backStack)

    KeyboardShortcutHandlerProvider(
        onPressSettingsShortcut = { backStack.openSettings(SettingsScreenPage.Appearance) },
    ) {
        SwrClientProvider(appGraph.swrClient) {
            val checkForHostUpdateMutation = rememberMutation(appGraph.checkForHostUpdateMutationKey)
            LaunchedEffect(Unit) {
                if (appGraph.hostLaunch is HostLaunch.ByLauncher && appGraph.debuggerSettingsRepository.readCheckForUpdatesOnStartup()) {
                    checkForHostUpdateMutation.mutateAsync(Unit)
                }
            }
            SoilDataBoundary(
                state1 = rememberSubscription(appGraph.themeSubscriptionKey),
                state2 = rememberSubscription(appGraph.appearanceSettingsSubscriptionKey),
                fallback = SoilFallbackDefaults.none(),
            ) { theme, settings ->
                ThemedHostWindow(
                    colorScheme = theme.colorScheme,
                    appLanguage = settings.appLanguage,
                    backStack = backStack,
                )
            }
        }
    }
}

/**
 * The window's long-lived collectors: what the window shows, what the agent asks it to follow, and
 * the back stack entries that must go when the thing behind them disappears.
 */
@Composable
context(appGraph: JetWhaleAppGraph)
private fun HostWindowEffects(backStack: NavBackStack<NavKey>) {
    val density = LocalDensity.current
    LaunchedEffect(density) {
        appGraph.pluginComposeSceneService.updateHostDensity(density)
    }

    LaunchedEffect(backStack) {
        snapshotFlow { backStack.toList() }.collect { keys ->
            appGraph.hostNavigationService.updateDestination(keys.toHostDestination())
        }
    }

    LaunchedEffect(Unit) {
        appGraph.followAiOperationService.followAiOperations()
    }

    LaunchedEffect(Unit) {
        appGraph.debugWebSocketServer.serverStoppedFlow.collect {
            backStack.removeAppPluginEntries()
            appGraph.pluginComposeSceneService.disposeAppSessionPluginScenes()
        }
    }

    LaunchedEffect(backStack) {
        appGraph.debugWebSocketServer.sessionClosedFlow.collect {
            backStack.removeAll { navKey ->
                when (navKey) {
                    is PluginNavKey -> navKey.sessionId == it
                    is DisabledPluginNavKey -> navKey.sessionId == it
                    else -> false
                }
            }
            appGraph.pluginComposeSceneService.disposePluginSceneForSession(it)
        }
    }

    LaunchedEffect(backStack) {
        addRunsDirectoriesAndOpenAppQaWindowForNewRuns(backStack)
    }

    LaunchedEffect(backStack) {
        appGraph.enabledPluginsRepository.disabledPluginIdFlow.collect { disabledPluginId ->
            backStack.removeAll { navKey ->
                when (navKey) {
                    is PluginNavKey -> navKey.pluginId == disabledPluginId
                    is PluginPopoutNavKey -> navKey.pluginId == disabledPluginId
                    else -> false
                }
            }

            appGraph.pluginComposeSceneService.disposePluginScenesForPlugin(disabledPluginId)
        }
    }
}

/**
 * Remembers the runs directory of every app QA run this host starts, so the App QA window lists it
 * after a restart, and opens the window on the run unless the project's config turned the progress
 * screen off or the user took App QA out of the sidebar.
 */
context(appGraph: JetWhaleAppGraph)
private suspend fun addRunsDirectoriesAndOpenAppQaWindowForNewRuns(backStack: NavBackStack<NavKey>) {
    val knownRunIds = appGraph.appQaRunService.runsFlow.value.mapTo(mutableSetOf(), TrackedRun::runId)
    appGraph.appQaRunService.runsFlow.collect { runs ->
        runs.filter { knownRunIds.add(it.runId) }.forEach { run ->
            val progressScreenOn = withContext(Dispatchers.IO) {
                appGraph.appQaPreferencesRepository.addRunsDirectory(run.runDirectory.parent.toString())
                AppQaProject.containing(run.runDirectory)?.readConfig()?.config?.features?.progressScreen != false
            }
            if (progressScreenOn && appGraph.appQaPreferencesRepository.shownInSidebarFlow.value) backStack.openAppQaWindow()
        }
    }
}

@Composable
context(appGraph: JetWhaleAppGraph)
private fun ThemedHostWindow(
    colorScheme: JetWhaleColorScheme,
    appLanguage: AppLanguage,
    backStack: NavBackStack<NavKey>,
) {
    HostTheme(colorScheme) {
        AppEnvironment(appLanguage) {
            JwSurface(modifier = Modifier.fillMaxSize().clearFocusOnBlankPress()) {
                context(retain { appGraph.toolingScaffoldScreenContext }) {
                    ToolingScaffoldRoot(
                        onClickSettings = { backStack.openSettings(SettingsScreenPage.Appearance) },
                        onClickPluginSettings = { backStack.openSettings(SettingsScreenPage.InstalledPlugins) },
                        onClickInfo = backStack::openInfo,
                        onClickInactivePlugin = { pluginId, pluginName, sessionId, notInApp ->
                            backStack.addSingleTop(DisabledPluginNavKey(pluginId, pluginName, sessionId, notInApp))
                        },
                        onClickPlugin = { pluginId, sessionId ->
                            backStack.addSingleTop(PluginNavKey(pluginId, sessionId))
                        },
                        onOpenMcpTools = backStack::openMcpTools,
                        onOpenAppQa = backStack::openAppQaWindow,
                        onClickPopout = { pluginId, pluginName, sessionId ->
                            backStack.addSingleTop(
                                PluginPopoutNavKey(
                                    pluginId = pluginId,
                                    sessionId = sessionId,
                                    pluginName = pluginName,
                                ),
                            )
                        },
                        isPoppedOut = backStack::isPluginPoppedOut,
                        onClickBringBack = backStack::bringPluginBackToMainWindow,
                        onNavigateHome = {
                            backStack.removeAll { it !is EmptyPluginNavKey && it !is PluginPopoutNavKey }
                        },
                        onNavigateSettings = backStack::openSettings,
                        onNavigateLogViewer = { backStack.addSingleTop(LogViewerNavKey) },
                        onSelectedSessionChange = { selectedSession ->
                            backStack.followPluginToSession(
                                newSessionId = selectedSession.id,
                                isPluginAvailableOnNewSession = { pluginId ->
                                    selectedSession.installedPlugins.any { it.pluginId == pluginId }
                                },
                            )
                        },
                    ) {
                        HostWindowContent(
                            backStack = backStack,
                            onClickReviewArrivedPlugins = { backStack.openSettings(SettingsScreenPage.PluginSecurity) },
                            onClickOpenUpdateSettings = { backStack.openSettings(SettingsScreenPage.Application) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
context(appGraph: JetWhaleAppGraph)
private fun HostWindowContent(
    backStack: NavBackStack<NavKey>,
    onClickReviewArrivedPlugins: () -> Unit,
    onClickOpenUpdateSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val arrivedJars = rememberSubscription(appGraph.arrivedPluginJarsSubscriptionKey).data?.jars ?: persistentListOf()
    val trustPluginMutation = rememberMutation(appGraph.trustPluginMutationKey)
    val postponeMutation = rememberMutation(appGraph.postponeArrivedPluginJarMutationKey)
    val coroutineScope = rememberCoroutineScope()
    Column(modifier = modifier) {
        HostUpdateNotices(onClickOpenUpdateSettings = onClickOpenUpdateSettings)
        AnimatedVisibility(
            visible = arrivedJars.isNotEmpty(),
            enter = slideInVertically(initialOffsetY = Int::unaryMinus) + expandVertically(expandFrom = Alignment.Top),
            exit = slideOutVertically(targetOffsetY = Int::unaryMinus) + shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            PluginJarArrivalBanner(
                arrivedJars = arrivedJars,
                onLoad = { jar -> coroutineScope.launch { trustPluginMutation.mutateAsync(TrustPluginRequest(jar.jarPath, jar.sha256)) } },
                onPostpone = { jarPath -> coroutineScope.launch { postponeMutation.mutateAsync(PostponeArrivedPluginJarRequest(jarPath)) } },
                onReviewInSettings = onClickReviewArrivedPlugins,
            )
        }
        JetWhaleNavDisplay(backStack)
    }
}

/**
 * The notices of the update system: the version this launch set aside, a restart that could not
 * happen, and a newer version a check found. The first and the last go away for the session once
 * dismissed.
 */
@Composable
context(appGraph: JetWhaleAppGraph)
private fun HostUpdateNotices(onClickOpenUpdateSettings: () -> Unit) {
    val hostLaunch = appGraph.hostLaunch as? HostLaunch.ByLauncher ?: return
    val updateState = rememberSubscription(appGraph.hostUpdateStateSubscriptionKey).data
    val status = updateState?.status
    val restartMutation = rememberMutation(appGraph.restartToUpdateMutationKey)
    val tryAgainMutation = rememberMutation(appGraph.tryHostVersionAgainMutationKey)
    val coroutineScope = rememberCoroutineScope()
    var isSetAsideBannerDismissed by remember { mutableStateOf(false) }
    var isUpdateBannerDismissed by remember { mutableStateOf(false) }

    val setAside = updateState?.setAside?.takeIf { it.version == hostLaunch.setAsideVersion }
    AnimatedVisibility(visible = setAside != null && !isSetAsideBannerDismissed) {
        if (setAside != null) {
            HostSetAsideBanner(
                setAsideVersionName = setAside.version.name,
                runningVersionName = BuildConfig.VERSION,
                onClickViewLog = { openFile(setAside.logFile) },
                onClickTryAgain = { coroutineScope.launch { tryAgainMutation.mutateAsync(setAside.version) } },
                onDismiss = { isSetAsideBannerDismissed = true },
            )
        }
    }
    AnimatedVisibility(visible = updateState?.restartFailed == true) {
        HostRestartFailedBanner()
    }
    val newerVersion = when (status) {
        is HostUpdateStatus.Available -> status.version
        is HostUpdateStatus.ReadyToRestart -> status.version
        is HostUpdateStatus.NeedsNewInstaller -> status.version
        else -> null
    }
    AnimatedVisibility(visible = newerVersion != null && !isUpdateBannerDismissed) {
        if (newerVersion != null) {
            HostUpdateBanner(
                versionName = newerVersion.name,
                isInstalled = status is HostUpdateStatus.ReadyToRestart,
                onClickOpenSettings = {
                    isUpdateBannerDismissed = true
                    onClickOpenUpdateSettings()
                },
                onClickRestart = { coroutineScope.launch { restartMutation.mutateAsync(Unit) } },
                onDismiss = { isUpdateBannerDismissed = true },
            )
        }
    }
}

private fun openFile(file: Path) {
    try {
        Desktop.getDesktop().open(file.toFile())
    } catch (e: IOException) {
        logger.warn("Could not open $file", e)
    } catch (e: UnsupportedOperationException) {
        logger.warn("This desktop cannot open $file", e)
    } catch (e: IllegalArgumentException) {
        logger.warn("$file does not exist", e)
    }
}

private val logger = LoggerFactory.getLogger("com.kitakkun.jetwhale.host.JetWhaleApp")
