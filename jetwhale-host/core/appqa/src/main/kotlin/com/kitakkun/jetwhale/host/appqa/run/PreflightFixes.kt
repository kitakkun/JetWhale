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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The one-attempt fixes preflight may apply to the host for a check that failed. Each says what it
 * did, so the record lists it, and what the run changed it puts back at the end.
 */
interface PreflightFixes {
    /** Whether [tool] is offered in [sessionId], which tells whether its plugin is on there. */
    fun isToolOffered(sessionId: String, tool: String): Boolean

    /**
     * Turns [pluginId] on when it is installed but off and waits for [probeTool] to be offered in
     * [sessionId]; returns what it did, or null when that cannot help or the "Manage plugins"
     * permission, which turning a plugin on needs, is not granted.
     */
    suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String?

    /** Undoes [enablePlugin] for every plugin it turned on. */
    suspend fun restorePlugins(): List<String>

    /** Maps the host's agent port on an Android device with `adb reverse`; returns what it did. */
    suspend fun restoreAdbReverse(deviceSerial: String, services: ExternalServices): String?
}

@Inject
@ContributesBinding(AppScope::class)
class HostPreflightFixes(
    private val toolCaller: PluginToolCaller,
    private val enabledPluginsRepository: EnabledPluginsRepository,
    private val pluginFactoryRepository: PluginFactoryRepository,
    private val debugWebSocketServer: DebugWebSocketServer,
    private val permissionsRepository: McpPermissionsRepository,
) : PreflightFixes {
    private val pluginIdsEnabledByRun = mutableSetOf<String>()

    override fun isToolOffered(sessionId: String, tool: String): Boolean = toolCaller.isToolOffered(sessionId, tool)

    override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? {
        if (pluginId !in pluginFactoryRepository.loadedPlugins || enabledPluginsRepository.isPluginEnabled(pluginId)) return null
        if (!permissionsRepository.permissionsFlow.value.allows(McpToolPermission.HostGroup(McpHostToolGroup.MANAGE_PLUGINS), pluginId = null)) return null
        enabledPluginsRepository.setPluginEnabled(pluginId, enabled = true)
        pluginIdsEnabledByRun += pluginId
        val offered = withTimeoutOrNull(PLUGIN_READY_TIMEOUT_MILLIS) {
            while (!isToolOffered(sessionId, probeTool)) delay(PLUGIN_READY_POLL_MILLIS)
        } != null
        return "enabled $pluginId" + if (offered) "" else ", but its tools did not appear within ${PLUGIN_READY_TIMEOUT_MILLIS / 1000} s"
    }

    override suspend fun restorePlugins(): List<String> = pluginIdsEnabledByRun.map { pluginId ->
        enabledPluginsRepository.setPluginEnabled(pluginId, enabled = false)
        "plugin $pluginId: enabled for the run, disabled again"
    }.also { pluginIdsEnabledByRun.clear() }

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
