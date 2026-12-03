package com.kitakkun.jetwhale.host

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.awaitApplication
import ch.qos.logback.classic.Level
import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.report.ScenarioReportWriter
import com.kitakkun.jetwhale.host.appqa.report.overallVerdict
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.cli.AppQaDiff
import com.kitakkun.jetwhale.host.cli.CommandLineArgumentsParser
import com.kitakkun.jetwhale.host.cli.JetWhaleLogLevel
import com.kitakkun.jetwhale.host.component.InitializingDialog
import com.kitakkun.jetwhale.host.component.ShuttingDownDialog
import com.kitakkun.jetwhale.host.di.JetWhaleAppGraph
import com.kitakkun.jetwhale.host.headless.AppQaExitCode
import com.kitakkun.jetwhale.host.instance.HostInstance
import com.kitakkun.jetwhale.host.instance.HostInstanceClaim
import com.kitakkun.jetwhale.host.model.AdditionalPluginDirectories
import com.kitakkun.jetwhale.host.model.HostLaunch
import com.kitakkun.jetwhale.host.model.PersistedWindowState
import com.kitakkun.jetwhale.host.model.WindowStateRepository
import com.kitakkun.jetwhale.host.release.HostDirectory
import com.kitakkun.jetwhale.host.release.HostVersion
import com.kitakkun.jetwhale.host.release.LauncherContract
import com.kitakkun.jetwhale.host.release.LockFiles
import com.kitakkun.jetwhale.host.theme.isShortcutModifierPressed
import com.kitakkun.jetwhale.host.ui.JwTheme
import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.painterResource
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.awt.Desktop
import java.awt.Taskbar
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import javax.imageio.ImageIO
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds
import ch.qos.logback.classic.Logger as LogbackLogger

fun main(args: Array<String>) = runBlocking {
    defaultToSystemAppearance(System.getProperties())
    val cliOptions = CommandLineArgumentsParser().parse(args)
    cliOptions.appQaReportDirectory?.let { runDirectory -> exitProcess(writeAppQaReport(runDirectory, cliOptions.appQaDiff)) }
    cliOptions.appQaPlanScenarioPath?.let { scenarioPath -> exitProcess(printAppQaPlan(scenarioPath)) }
    val hostInstance = claimLauncherInstance()

    if (cliOptions.headless) {
        // AWT reads this once, when its first class is loaded, so it has to be set before anything
        // else here touches AWT.
        System.setProperty("java.awt.headless", "true")
    } else {
        configureAppMetadata()
    }

    cliOptions.logLevel?.let(::applyLogLevel)

    val appGraph: JetWhaleAppGraph = createGraphFactory<JetWhaleAppGraph.Factory>()
        .create(
            serverPortOverrides = cliOptions.serverPortOverrides,
            mcpPermissionOverride = cliOptions.mcpPermissionOverride,
            additionalPluginDirectories = AdditionalPluginDirectories(cliOptions.pluginDirs),
            hostLaunch = hostLaunchOf(args),
        )

    appGraph.logCaptureService.startCapture()

    appGraph.applicationLifecycleOwner.initialize()

    if (cliOptions.headless) {
        val appQaTask = cliOptions.appQaRunOptions?.let { options -> suspend { appGraph.headlessAppQaRunner.run(options, cliOptions.appQaDiff).code } }
        exitProcess(appGraph.headlessHostRunner.run(onReady = { hostInstance?.publishInstanceJson() }, task = appQaTask))
    }

    val windowState = appGraph.windowStateRepository.loadWindowState().toWindowState()

    awaitApplication {
        JetWhaleMainWindow(appGraph = appGraph, windowState = windowState, hostInstance = hostInstance)
    }
}

/** How the launcher, if it started this host, described it in the launcher contract's properties. */
private fun hostLaunchOf(args: Array<String>): HostLaunch {
    val contract = System.getProperty(LauncherContract.CONTRACT_PROPERTY)?.toIntOrNull() ?: return HostLaunch.Standalone
    val hostDirectory = System.getProperty(LauncherContract.HOST_DIRECTORY_PROPERTY) ?: return HostLaunch.Standalone
    return HostLaunch.ByLauncher(
        launcherContract = contract,
        launcherExecutable = System.getProperty(LauncherContract.EXECUTABLE_PROPERTY),
        hostDirectoryPath = Path.of(hostDirectory),
        setAsideVersion = System.getProperty(LauncherContract.SET_ASIDE_VERSION_PROPERTY)?.let(HostVersion::parse),
        arguments = args.toList(),
        javaToolOptions = System.getenv("JAVA_TOOL_OPTIONS"),
    )
}

/**
 * Has macOS draw the window frame in the system's light or dark appearance, unless the launcher or
 * the command line chose one. AWT reads the property once, when it starts, so this runs before
 * anything touches AWT.
 */
@VisibleForTesting
internal fun defaultToSystemAppearance(properties: Properties) {
    properties.putIfAbsent("apple.awt.application.appearance", "system")
}

/**
 * Makes a host the launcher started the only one of its app data directory: it takes
 * `instance.lock`, or asks the host that holds it to bring its window forward and exits. Null for a
 * host started any other way.
 */
private fun claimLauncherInstance(): HostInstance? {
    if (System.getProperty(LauncherContract.CONTRACT_PROPERTY) == null) return null
    val hostDirectory = System.getProperty(LauncherContract.HOST_DIRECTORY_PROPERTY) ?: return null
    return when (val claim = HostInstance.claim(HostDirectory(Path.of(hostDirectory)), LockFiles.Os)) {
        is HostInstanceClaim.Claimed -> claim.instance
        is HostInstanceClaim.HeldByAnother -> exitProcess(0)
    }
}

/**
 * Applies the application name and icon at runtime so they are correct even when the host is
 * launched as a plain JVM process (e.g. the `runJetWhale`/`runJetWhaleLocal` Gradle tasks or
 * `java -jar` on the uber jar). Packaged distributions get them from the installer metadata,
 * where these calls are harmless no-ops.
 */
private fun configureAppMetadata() {
    // Read by macOS AWT during initialization, so this must run before any AWT class is touched.
    System.setProperty("apple.awt.application.name", "JetWhale")

    if (Taskbar.isTaskbarSupported()) {
        val taskbar = Taskbar.getTaskbar()
        if (taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) {
            object {}.javaClass.getResource("/icon.png")?.let { iconUrl ->
                taskbar.iconImage = ImageIO.read(iconUrl)
            }
        }
    }
}

/** Restores the geometry of the previous run; an unplaced or absent one opens centered. */
private fun PersistedWindowState?.toWindowState(): WindowState {
    val x = this?.x
    val y = this?.y
    return WindowState(
        size = this?.let { DpSize(it.width.dp, it.height.dp) } ?: DefaultWindowSize,
        position = if (x != null && y != null) {
            WindowPosition(x.dp, y.dp)
        } else {
            WindowPosition.Aligned(Alignment.Center)
        },
    )
}

private val DefaultWindowSize = DpSize(1280.dp, 800.dp)

@Composable
private fun ApplicationScope.JetWhaleMainWindow(
    appGraph: JetWhaleAppGraph,
    windowState: WindowState,
    hostInstance: HostInstance?,
) {
    val applicationState by appGraph
        .applicationLifecycleOwner
        .applicationStateFlow
        .collectAsState()

    val verifyingTrustRegistry by appGraph
        .pluginTrustService
        .verifyingTrustRegistryFlow
        .collectAsState()

    ExitApplicationWhenStoppedEffect(applicationLifecycleOwner = appGraph.applicationLifecycleOwner)
    SaveFloatingWindowStateEffect(windowState = windowState, windowStateRepository = appGraph.windowStateRepository)

    Window(
        title = "JetWhale",
        icon = painterResource(Res.drawable.app_icon),
        state = windowState,
        onCloseRequest = appGraph.applicationLifecycleOwner::shutdown,
        onPreviewKeyEvent = { keyEvent ->
            if (keyEvent.type == KeyEventType.KeyDown && keyEvent.isShortcutModifierPressed && keyEvent.key == Key.Q) {
                appGraph.applicationLifecycleOwner.shutdown()
                true
            } else {
                false
            }
        },
    ) {
        PublishInstanceAndBringToFrontEffect(hostInstance = hostInstance, windowState = windowState)
        HostWindowAdditions()

        JwTheme(darkTheme = isSystemInDarkTheme()) {
            ApplicationLifecycleDialog(applicationState = applicationState, verifyingTrustRegistry = verifyingTrustRegistry)
        }

        context(appGraph) {
            JetWhaleApp()
        }
    }
}

@Composable
private fun ApplicationScope.ExitApplicationWhenStoppedEffect(applicationLifecycleOwner: ApplicationLifecycleOwner) {
    LaunchedEffect(Unit) {
        applicationLifecycleOwner
            .applicationStateFlow
            .collect {
                if (it == ApplicationLifecycleOwner.ApplicationState.STOPPED) {
                    exitApplication()
                }
            }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun SaveFloatingWindowStateEffect(windowState: WindowState, windowStateRepository: WindowStateRepository) {
    LaunchedEffect(windowState) {
        snapshotFlow { Triple(windowState.size, windowState.position, windowState.placement) }
            // Only a floating window's geometry is saved: a maximized or full-screen one would
            // overwrite it, and the next launch would open a floating window the size of the
            // screen.
            .map { (size, position, placement) ->
                if (placement != WindowPlacement.Floating) return@map null
                PersistedWindowState(
                    width = size.width.value,
                    height = size.height.value,
                    x = position.takeIf(WindowPosition::isSpecified)?.x?.value,
                    y = position.takeIf(WindowPosition::isSpecified)?.y?.value,
                )
            }
            .debounce(500.milliseconds)
            .collect { state ->
                if (state != null) {
                    windowStateRepository.saveWindowState(state)
                }
            }
    }
}

@Composable
private fun FrameWindowScope.PublishInstanceAndBringToFrontEffect(hostInstance: HostInstance?, windowState: WindowState) {
    LaunchedEffect(hostInstance) {
        hostInstance?.publishInstanceJson()
        hostInstance?.bringToFrontRequests?.collect {
            windowState.isMinimized = false
            window.toFront()
            window.requestFocus()
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) {
                Desktop.getDesktop().requestForeground(true)
            }
        }
    }
}

@Composable
private fun ApplicationLifecycleDialog(
    applicationState: ApplicationLifecycleOwner.ApplicationState,
    verifyingTrustRegistry: Boolean,
) {
    when (applicationState) {
        ApplicationLifecycleOwner.ApplicationState.INITIALIZING ->
            InitializingDialog(verifyingTrustRegistry = verifyingTrustRegistry)

        ApplicationLifecycleOwner.ApplicationState.STOPPING -> ShuttingDownDialog()

        ApplicationLifecycleOwner.ApplicationState.NONE,
        ApplicationLifecycleOwner.ApplicationState.INITIALIZED,
        ApplicationLifecycleOwner.ApplicationState.STOPPED,
        -> Unit
    }
}

/**
 * Raises or lowers the root logger for this launch.
 *
 * Applied only when `--log-level` was passed. `logback.xml` configures the root at `trace`, so
 * defaulting this would silently reduce what the host logs — and so what the log viewer can show —
 * for every launch that never asked.
 *
 * Set before the graph is built, so nothing constructed there logs at the old level first.
 */
private fun applyLogLevel(level: JetWhaleLogLevel) {
    val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)
    if (root !is LogbackLogger) {
        return
    }
    root.level = when (level) {
        JetWhaleLogLevel.DEBUG -> Level.DEBUG
        JetWhaleLogLevel.INFO -> Level.INFO
        JetWhaleLogLevel.WARN -> Level.WARN
        JetWhaleLogLevel.ERROR -> Level.ERROR
    }
}

/** `--app-qa-report`: writes a finished run's report, with coverage when a diff is given, and exits. */
private fun writeAppQaReport(runDirectory: String, diff: AppQaDiff?): Int {
    val directory = Path.of(runDirectory).toAbsolutePath().normalize()
    val record = ScenarioReportWriter.readRunRecord(directory)
    val writtenReport = ScenarioReportWriter().write(directory, record, diff?.diffFile?.let { Files.readString(Path.of(it)) }, diff?.diffBase)
    Files.writeString(directory.resolve(RUN_JSON_FILE_NAME), RUN_RECORD_JSON.encodeToString(writtenReport.record))
    println("JetWhale app QA: verdict: ${writtenReport.record.overallVerdict().label}; report: ${writtenReport.markdownFile}")
    return 0
}

/** `--app-qa-plan`: prints the scenarios' plan as Markdown, or their problems, and exits. */
private fun printAppQaPlan(scenarioPathText: String): Int {
    val scenarioPath = Path.of(scenarioPathText).toAbsolutePath().normalize()
    if (!Files.exists(scenarioPath)) return AppQaExitCode.Refused.code.also { System.err.println("$scenarioPath does not exist") }
    val project = AppQaProject.containing(scenarioPath) ?: return AppQaExitCode.Refused.code.also { System.err.println("no .jetwhale/app-qa directory contains $scenarioPath") }
    val configReading = project.readConfig()
    val scenarioReadings = configReading.config?.let { project.readScenarios(listOf(scenarioPath), it, previousRunDirectory = null) }
    val problems = configReading.problems + scenarioReadings?.problems.orEmpty()
    problems.forEach { System.err.println("${it.file}${it.problem.at}: ${it.problem.message}") }
    scenarioReadings?.scenarios?.forEach { println(ScenarioPlanRenderer(includesActorNames = it.scenario.actors.size > 1).renderScenario(it.scenario)) }
    return if (problems.isEmpty()) 0 else AppQaExitCode.Refused.code
}
