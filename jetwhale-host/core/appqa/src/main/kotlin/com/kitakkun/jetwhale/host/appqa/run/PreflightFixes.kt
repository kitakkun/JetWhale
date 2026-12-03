package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.target.PluginToolCaller
import com.kitakkun.jetwhale.host.model.DebugWebSocketServer
import com.kitakkun.jetwhale.host.model.DebugWebSocketServerStatus
import com.kitakkun.jetwhale.host.model.EnabledPluginsRepository
import com.kitakkun.jetwhale.host.model.McpHostToolGroup
import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.McpToolPermission
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The one-attempt fixes preflight may apply to the host for a check that failed. Each says what it
 * did, so the record lists it, and what a run changed it puts back at the end. A run puts back only
 * what it changed itself; runs share the host, so a plugin a run turned on stays on until the last
 * active run ends.
 */
interface PreflightFixes {
    /** Counts [runId] among the active runs, whose ends [restorePlugins] waits for. */
    suspend fun addActiveRun(runId: String)

    /** Whether [tool] is offered in [sessionId], which tells whether its plugin is on there. */
    fun isToolOffered(sessionId: String, tool: String): Boolean

    /** Turns [pluginId] on as [enablePlugin] does, but for [runId], which turns it off again when it ends. */
    suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String?

    /**
     * Turns [pluginId] on, to stay on, when it is installed but off, and waits for [probeTool] to be
     * offered in [sessionId]. Returns what it did, or null when that cannot help or the "Manage
     * plugins" permission, which turning a plugin on needs, is not granted.
     */
    suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String?

    /**
     * Ends [runId] and turns off the plugins it turned on, or, while another run is active, leaves them
     * for the last run to end. Returns what it did.
     */
    suspend fun restorePlugins(runId: String): List<String>

    /**
     * Maps the host's agent port on an Android device with `adb reverse`, unless the device already
     * maps that port; returns the mapping it added, or null when it added none.
     */
    suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse?

    /** Removes a mapping [addAdbReverse] added; returns whether adb removed it. */
    suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean

    /** Whether the Android device [deviceSerial] has [androidPackage] installed; null when adb cannot tell. */
    suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean?
}

/** An `adb reverse` that maps [port] on the device [deviceSerial] to the same port on the host. */
data class AdbReverse(val deviceSerial: String, val port: Int)

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class HostPreflightFixes(
    private val toolCaller: PluginToolCaller,
    private val enabledPluginsRepository: EnabledPluginsRepository,
    private val pluginFactoryRepository: PluginFactoryRepository,
    private val debugWebSocketServer: DebugWebSocketServer,
    private val permissionsRepository: McpPermissionsRepository,
) : PreflightFixes {
    private val mutex = Mutex()
    private val activeRunIds = mutableSetOf<String>()
    private val pluginIdsEnabledByRunId = mutableMapOf<String, MutableSet<String>>()
    private val pluginIdsLeftEnabledByEndedRuns = mutableSetOf<String>()

    override suspend fun addActiveRun(runId: String) {
        mutex.withLock { activeRunIds += runId }
    }

    override fun isToolOffered(sessionId: String, tool: String): Boolean = toolCaller.isToolOffered(sessionId, tool)

    override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = enablePluginAndWaitForProbeTool(pluginId = pluginId, sessionId = sessionId, probeTool = probeTool, runId = runId)

    override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = enablePluginAndWaitForProbeTool(pluginId = pluginId, sessionId = sessionId, probeTool = probeTool, runId = null)

    /** @param runId The run that turns the plugin off again when it ends; null to leave it on. */
    private suspend fun enablePluginAndWaitForProbeTool(pluginId: String, sessionId: String, probeTool: String, runId: String?): String? {
        if (pluginId !in pluginFactoryRepository.loadedPlugins || enabledPluginsRepository.isPluginEnabled(pluginId)) return null
        if (!permissionsRepository.permissionsFlow.value.allows(McpToolPermission.HostGroup(McpHostToolGroup.MANAGE_PLUGINS), pluginId = null)) return null
        mutex.withLock {
            enabledPluginsRepository.setPluginEnabled(pluginId, enabled = true)
            if (runId != null) pluginIdsEnabledByRunId.getOrPut(runId, ::mutableSetOf) += pluginId
        }
        val offered = withTimeoutOrNull(PLUGIN_READY_TIMEOUT_MILLIS) {
            while (!isToolOffered(sessionId, probeTool)) delay(PLUGIN_READY_POLL_MILLIS)
        } != null
        return "enabled $pluginId" + if (offered) "" else ", but its tools did not appear within ${PLUGIN_READY_TIMEOUT_MILLIS / 1000} s"
    }

    override suspend fun restorePlugins(runId: String): List<String> = mutex.withLock {
        activeRunIds -= runId
        val pluginIdsOfRun = pluginIdsEnabledByRunId.remove(runId).orEmpty()
        if (activeRunIds.isNotEmpty()) {
            pluginIdsLeftEnabledByEndedRuns += pluginIdsOfRun
            return@withLock pluginIdsOfRun.map { "plugin $it: enabled for app QA, left on while another run goes on" }
        }
        val pluginIdsOfEarlierRuns = pluginIdsLeftEnabledByEndedRuns - pluginIdsOfRun
        pluginIdsLeftEnabledByEndedRuns.clear()
        pluginIdsOfRun.map { pluginId ->
            enabledPluginsRepository.setPluginEnabled(pluginId, enabled = false)
            "plugin $pluginId: enabled for app QA, disabled again"
        } + pluginIdsOfEarlierRuns.map { pluginId ->
            enabledPluginsRepository.setPluginEnabled(pluginId, enabled = false)
            "plugin $pluginId: enabled by an earlier run that ended while this one went on, disabled again"
        }
    }

    /**
     * A device port that already has a mapping is left alone: running `adb reverse` again would change
     * nothing, and removing it after the run would take away a mapping someone else made, such as
     * the host's own automatic port mapping.
     */
    override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse? {
        val port = (debugWebSocketServer.statusFlow.value as? DebugWebSocketServerStatus.Started)?.port ?: return null
        val listing = runAdb(services, "-s", deviceSerial, "reverse", "--list")
        if (!listing.succeeded) return null
        val stdout = ((listing.output as? JsonObject)?.get("stdout") as? JsonPrimitive)?.content.orEmpty()
        // `adb reverse --list` prints each mapping as "<transport> <device port> <host port>".
        if (stdout.lines().any { it.trim().split(Regex("\\s+")).getOrNull(1) == "tcp:$port" }) return null
        val added = runAdb(services, "-s", deviceSerial, "reverse", "tcp:$port", "tcp:$port")
        return AdbReverse(deviceSerial, port).takeIf { added.succeeded }
    }

    override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = runAdb(services, "-s", reverse.deviceSerial, "reverse", "--remove", "tcp:${reverse.port}").succeeded

    override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean? {
        val listing = runAdb(services, "-s", deviceSerial, "shell", "pm", "list", "packages", androidPackage)
        if (!listing.succeeded) return null
        val stdout = ((listing.output as? JsonObject)?.get("stdout") as? JsonPrimitive)?.content.orEmpty()
        // `pm list packages <filter>` prints a "package:<name>" line for every package whose name
        // contains the filter.
        return stdout.lines().any { it.trim() == "package:$androidPackage" }
    }

    private suspend fun runAdb(services: ExternalServices, vararg arguments: String): ServiceCallResult {
        val command = listOf("adb") + arguments
        return services.runCommand(arguments = command, displayArguments = command, workingDirectory = null, timeoutMillis = ADB_TIMEOUT_MILLIS)
    }
}

private const val PLUGIN_READY_TIMEOUT_MILLIS = 5_000L
private const val PLUGIN_READY_POLL_MILLIS = 200L
private const val ADB_TIMEOUT_MILLIS = 5_000L
