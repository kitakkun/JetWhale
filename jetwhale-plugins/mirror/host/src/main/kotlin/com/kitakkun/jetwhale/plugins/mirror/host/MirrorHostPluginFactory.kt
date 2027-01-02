package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidence
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceProvider
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceRequest
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginFactory
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginUi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCapablePlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.plugins.xctestrunner.XcTestRunners
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Clock
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// Instantiated by the host via the fully-qualified name declared in plugin-manifest.json.
@Suppress("UNUSED")
class MirrorHostPluginFactory : JetWhaleHostPluginFactory {
    override fun createPlugin(): JetWhaleHostPlugin = MirrorHostPlugin()
}

private val toolLocationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * The tools this plugin drives, located once per process when first awaited. A tool found nowhere
 * else is looked for on the login shell's PATH, which can take seconds to read, so callers suspend on
 * it rather than block the thread that first needs a tool, which may be the UI thread.
 */
private val toolPaths: Deferred<MirrorToolPaths> = toolLocationScope.async(start = CoroutineStart.LAZY) {
    val home = System.getProperty("user.home")
    val toolSearchResult = MirrorToolLocator(
        hostPathVariable = System.getenv("PATH"),
        wellKnownDirectories = if (runsOnWindows) emptyList() else WellKnownToolDirectories(File(home)).list(),
        androidSdkDirectories = listOfNotNull(
            System.getenv("ANDROID_HOME"),
            System.getenv("ANDROID_SDK_ROOT"),
            "$home/Library/Android/sdk",
            "$home/Android/Sdk",
            System.getenv("LOCALAPPDATA")?.let { "$it/Android/Sdk" },
        ),
        loginShellPathVariableResolver = if (runsOnWindows) {
            null
        } else {
            val shellPath = System.getenv("SHELL")?.takeIf(String::isNotBlank) ?: if (System.getProperty("os.name").orEmpty().startsWith("Mac")) "/bin/zsh" else "/bin/sh"
            LoginShellPathVariableResolver(shellPath = shellPath, timeout = 5.seconds)
        },
    ).locateTools()
    // On Windows the search adds nothing to the PATH, and the variable is spelled `Path` there, so
    // setting `PATH` would add a second one beside it.
    if (!runsOnWindows) SystemProcessLauncher.launchedProcessPathVariable = toolSearchResult.searchedDirectories.joinToString(File.pathSeparator)
    toolSearchResult.toolPaths
}

/**
 * The directories this plugin's tools are commonly installed in on macOS and Linux, for the user
 * whose home is [homeDirectory], searched whether or not a PATH lists them:
 * - Homebrew's, where it links ffmpeg, libimobiledevice's iproxy and the adb of its
 *   android-platform-tools cask: `/opt/homebrew` on Apple silicon, `/usr/local` on Intel Macs;
 * - `~/.local/bin`, the user's own, where the guide has a tool linked that only the login shell's
 *   PATH reaches.
 */
@VisibleForTesting
internal class WellKnownToolDirectories(private val homeDirectory: File) {
    fun list(): List<String> = listOf("/opt/homebrew/bin", "/usr/local/bin", File(homeDirectory, ".local/bin").path)
}

private val ffmpegPath: Deferred<String?> = toolLocationScope.async(start = CoroutineStart.LAZY) { toolPaths.await().ffmpegPath }

/**
 * How long an iPhone's screen capture outlives its last user. Starting one takes seconds and
 * drops iproxy's connection to the iPhone, so switching back soon reuses it; meanwhile the iPhone
 * shows the 9:41 status bar and plays its sound through this Mac.
 */
private val IPHONE_SCREEN_CAPTURE_IDLE_TIMEOUT = 30.seconds

/** How long a failed capture of an iPhone answers for it, so callers one after the other wait for the iPhone once. */
private val IPHONE_SCREEN_CAPTURE_FAILURE_RETENTION_PERIOD = 5.seconds

/** Builds of the iPhone capture helper not run for this long are deleted by the next build. */
private val UNUSED_HELPER_BUILD_LIFETIME = 30.days

/**
 * How long a command that builds the iPhone capture helper may take. A build takes a few seconds, but
 * a failed one is remembered until the host restarts, so a slow Mac gets as long as the XCTest
 * runner's builds do.
 */
private val HELPER_BUILD_COMMAND_TIMEOUT = 5.minutes

private val iphoneScreenCapturePool: Deferred<IphoneScreenCapturePool?> = toolLocationScope.async(start = CoroutineStart.LAZY) {
    val xcrunPath = toolPaths.await().xcrunPath ?: return@async null
    val helperBuildCache = IphoneCaptureHelperBuildCache(
        buildsDirectory = File(appDataDirectory(), "plugin-data/com.kitakkun.jetwhale.mirror/iphone-capture"),
        source = readIphoneCaptureHelperSource(),
        xcrunPath = xcrunPath,
        unusedBuildLifetime = UNUSED_HELPER_BUILD_LIFETIME,
        clock = Clock.systemUTC(),
    ) { command -> runCommand(HELPER_BUILD_COMMAND_TIMEOUT, *command.toTypedArray()) }
    val helperExecutable = toolLocationScope.async(start = CoroutineStart.LAZY) { helperBuildCache.findOrBuildHelperExecutable() }
    IphoneScreenCapturePool(
        processLauncher = SystemProcessLauncher,
        idleTimeout = IPHONE_SCREEN_CAPTURE_IDLE_TIMEOUT,
        failureRetentionPeriod = IPHONE_SCREEN_CAPTURE_FAILURE_RETENTION_PERIOD,
        timeSource = TimeSource.Monotonic,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        helperExecutable = helperExecutable,
    )
}

/** The team the runners sign with for iPhones; every Mirror instance in this host shows the same one. */
private val runnerSigningTeam = RunnerSigningTeam()

private val xcTestRunners: Deferred<XcTestRunners?> = toolLocationScope.async(start = CoroutineStart.LAZY) {
    val located = toolPaths.await()
    val xcrunPath = located.xcrunPath ?: return@async null
    XcTestRunners.onThisMac(stateDirectory = File(appDataDirectory(), "xctest-runner"), xcrunPath = xcrunPath, iproxyPath = located.iproxyPath, settings = runnerSigningTeam)
}

private val liveInstances = AtomicInteger()

private val emulatorRunningDirectories: List<File> by lazy {
    emulatorRunningDirectories(
        osName = System.getProperty("os.name").orEmpty(),
        home = File(System.getProperty("user.home")),
        temp = File(System.getProperty("java.io.tmpdir")),
        runtimeDir = System.getenv("XDG_RUNTIME_DIR"),
    )
}

private val emulatorGrpcEndpoints: EmulatorGrpcEndpoints by lazy { EmulatorGrpcEndpoints(emulatorRunningDirectories) }

private val emulatorScreens: EmulatorScreens by lazy { EmulatorScreens(emulatorGrpcEndpoints) }

private val xrEmulatorClients: XrEmulatorClients by lazy { XrEmulatorClients(emulatorGrpcEndpoints) }

@OptIn(ExperimentalJetWhaleApi::class)
private class MirrorHostPlugin :
    JetWhaleHostPlugin(),
    JetWhaleHostPluginUi,
    JetWhaleMcpCapablePlugin,
    JetWhaleEvidenceProvider {

    init {
        liveInstances.incrementAndGet()
    }

    private val mirror by lazy {
        val notices = MirrorNotices(pluginScope)
        DeviceMirror(
            discovery = DeviceDiscovery(toolPaths, iphoneScreenCapturePool, xcTestRunners, emulatorScreens, xrEmulatorClients),
            developmentTeamSetting = DevelopmentTeamSetting(storage, pluginScope, runnerSigningTeam),
            captures = MirrorCaptures(File(appDataDirectory(), "plugin-data/com.kitakkun.jetwhale.mirror/captures"), storage, pluginScope, ZoneId.systemDefault(), notices, ffmpegPath, CaptureClipboard(osascriptPath = "/usr/bin/osascript".takeIf { File(it).canExecute() })),
            notices = notices,
            scope = pluginScope,
        )
    }

    override fun onDispose() {
        // onDispose cannot suspend, and pluginScope is cancelled with the instance, so the running
        // recordings are stopped and saved here before it returns.
        runBlocking {
            try {
                mirror.dispose()
            } finally {
                // await() would start the lazy Deferred, locating the tools only to stop nothing.
                if (liveInstances.decrementAndGet() == 0 && iphoneScreenCapturePool.isCompleted) iphoneScreenCapturePool.await()?.stopAll()
            }
        }
    }

    @Composable
    override fun Content() {
        MirrorScreenRoot(mirror)
    }

    /**
     * A screenshot of each device the step ran on, as the step left it. It is written straight to
     * the run's directory rather than among the user's captures.
     */
    override suspend fun provideEvidence(request: JetWhaleEvidenceRequest): List<JetWhaleEvidence> = request.deviceIds.mapNotNull { deviceId ->
        val png = try {
            mirror.resolve(deviceId).controller.captureScreenshot()
        } catch (_: DeviceControlException) {
            return@mapNotNull null
        } catch (_: IllegalArgumentException) {
            return@mapNotNull null
        }
        JetWhaleEvidence.FileContent(
            kind = "screenshot",
            title = "Screen of $deviceId",
            description = "What the device showed when the step ended, at the device's own resolution.",
            file = File(request.outputDirectory, "screenshot-${deviceId.replace(Regex("[^A-Za-z0-9._-]"), "_")}.png").apply { writeBytes(png) },
            mediaType = "image/png",
        )
    }

    override val mcpCommands: List<JetWhaleMcpCommand> by lazy {
        listOf(
            ListDevicesCommand(mirror),
            CaptureScreenshotCommand(mirror),
            TapCommand(mirror),
            LongPressCommand(mirror),
            SwipeCommand(mirror),
            PressButtonCommand(mirror),
            SetScreenCommand(mirror),
            InputTextCommand(mirror),
            TurnXrViewCommand(mirror),
            MoveXrViewCommand(mirror),
            RecenterXrViewCommand(mirror),
            SetXrPassthroughCommand(mirror),
            KeepRunnerAliveCommand(mirror),
            StartRecordingCommand(mirror),
            StopRecordingCommand(mirror),
            ListCapturesCommand(mirror),
        )
    }
}

/**
 * The host's app data: `jetwhale.appDataDir` (a sandbox for development launches) or `~/.jetwhale`.
 * Captures go under this plugin's directory there unless the user picks a folder, and the XCTest
 * runners keep their builds and shared state there, where every plugin finds them.
 */
private fun appDataDirectory(): File = File(System.getProperty("jetwhale.appDataDir")?.takeIf(String::isNotBlank) ?: "${System.getProperty("user.home")}/.jetwhale")
