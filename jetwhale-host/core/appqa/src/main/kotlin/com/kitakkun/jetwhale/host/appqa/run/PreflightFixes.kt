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

/**
 * The one-attempt fixes preflight may apply to the host for a check that failed. Each says what it
 * did, so the record lists it, and what the run changed it puts back at the end. Runs share the host,
 * so a plugin any run turned on stays on until the last active run ends.
 */
interface PreflightFixes {
    /** Counts [runId] among the active runs, whose ends [restorePlugins] waits for. */
    suspend fun addActiveRun(runId: String)

    /** Whether [tool] is offered in [sessionId], which tells whether its plugin is on there. */
    fun isToolOffered(sessionId: String, tool: String): Boolean

    /**
     * Turns [pluginId] on when it is installed but off and waits for [probeTool] to be offered in
     * [sessionId]; returns what it did, or null when that cannot help or the "Manage plugins"
     * permission, which turning a plugin on needs, is not granted.
     */
    suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String?

    /**
     * Ends [runId]; once no other run is active, turns off every plugin a run turned on. Returns what it
     * did, or what it left on for a run still going.
     */
    suspend fun restorePlugins(runId: String): List<String>

    /** Maps the host's agent port on an Android device with `adb reverse`; returns what it did. */
    suspend fun restoreAdbReverse(deviceSerial: String, services: ExternalServices): String?
}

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
    private val pluginIdsEnabledByRuns = mutableSetOf<String>()

    override suspend fun addActiveRun(runId: String) {
        mutex.withLock { activeRunIds += runId }
    }

    override fun isToolOffered(sessionId: String, tool: String): Boolean = toolCaller.isToolOffered(sessionId, tool)

    override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? {
        if (pluginId !in pluginFactoryRepository.loadedPlugins || enabledPluginsRepository.isPluginEnabled(pluginId)) return null
        if (!permissionsRepository.permissionsFlow.value.allows(McpToolPermission.HostGroup(McpHostToolGroup.MANAGE_PLUGINS), pluginId = null)) return null
        mutex.withLock {
            enabledPluginsRepository.setPluginEnabled(pluginId, enabled = true)
            pluginIdsEnabledByRuns += pluginId
        }
        val offered = withTimeoutOrNull(PLUGIN_READY_TIMEOUT_MILLIS) {
            while (!isToolOffered(sessionId, probeTool)) delay(PLUGIN_READY_POLL_MILLIS)
        } != null
        return "enabled $pluginId" + if (offered) "" else ", but its tools did not appear within ${PLUGIN_READY_TIMEOUT_MILLIS / 1000} s"
    }

    override suspend fun restorePlugins(runId: String): List<String> = mutex.withLock {
        activeRunIds -= runId
        if (activeRunIds.isNotEmpty()) {
            return@withLock pluginIdsEnabledByRuns.map { "plugin $it: enabled for app QA, left on while another run goes on" }
        }
        pluginIdsEnabledByRuns.map { pluginId ->
            enabledPluginsRepository.setPluginEnabled(pluginId, enabled = false)
            "plugin $pluginId: enabled for app QA, disabled again"
        }.also { pluginIdsEnabledByRuns.clear() }
    }

    override suspend fun restoreAdbReverse(deviceSerial: String, services: ExternalServices): String? {
        val port = (debugWebSocketServer.statusFlow.value as? DebugWebSocketServerStatus.Started)?.port ?: return null
        val arguments = listOf("adb", "-s", deviceSerial, "reverse", "tcp:$port", "tcp:$port")
        val result = services.runCommand(arguments = arguments, displayArguments = arguments, workingDirectory = null, timeoutMillis = ADB_REVERSE_TIMEOUT_MILLIS)
        return if (result.succeeded) "adb reverse tcp:$port on $deviceSerial" else null
    }
}

private const val PLUGIN_READY_TIMEOUT_MILLIS = 5_000L
private const val PLUGIN_READY_POLL_MILLIS = 200L
private const val ADB_REVERSE_TIMEOUT_MILLIS = 5_000L
