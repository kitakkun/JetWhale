package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.target.PluginToolCaller
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import com.kitakkun.jetwhale.host.model.DebugWebSocketServer
import com.kitakkun.jetwhale.host.model.DebugWebSocketServerStatus
import com.kitakkun.jetwhale.host.model.EnabledPluginsRepository
import com.kitakkun.jetwhale.host.model.FailedPluginJar
import com.kitakkun.jetwhale.host.model.LoadedHostPlugin
import com.kitakkun.jetwhale.host.model.McpHostToolGroup
import com.kitakkun.jetwhale.host.model.McpPermissions
import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginFactory
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginManifest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostPreflightFixesTest {
    private val enabledPluginsRepository = InMemoryEnabledPluginsRepository()
    private val fixes = HostPreflightFixes(
        toolCaller = AllToolsOfferedToolCaller,
        enabledPluginsRepository = enabledPluginsRepository,
        pluginFactoryRepository = PreloadedPluginFactoryRepository(setOf(INSPECTOR_PLUGIN_ID, NETWORK_PLUGIN_ID)),
        debugWebSocketServer = StoppedDebugWebSocketServer,
        permissionsRepository = AllowAllPermissionsRepository,
    )

    @Test
    fun `a plugin turned on outside a run stays on through a later run that found it on`() = runTest {
        fixes.enablePlugin(pluginId = INSPECTOR_PLUGIN_ID, sessionId = SESSION_ID, probeTool = PROBE_TOOL)
        fixes.addActiveRun("run-1")

        assertNull(fixes.enablePluginForRun(pluginId = INSPECTOR_PLUGIN_ID, sessionId = SESSION_ID, probeTool = PROBE_TOOL, runId = "run-1"))
        assertEquals(emptyList(), fixes.restorePlugins("run-1"))
        assertTrue(enabledPluginsRepository.isPluginEnabled(INSPECTOR_PLUGIN_ID))
    }

    @Test
    fun `a run turns off only the plugin it turned on`() = runTest {
        fixes.enablePlugin(pluginId = INSPECTOR_PLUGIN_ID, sessionId = SESSION_ID, probeTool = PROBE_TOOL)
        fixes.addActiveRun("run-1")
        fixes.enablePluginForRun(pluginId = NETWORK_PLUGIN_ID, sessionId = SESSION_ID, probeTool = PROBE_TOOL, runId = "run-1")

        assertEquals(listOf("plugin $NETWORK_PLUGIN_ID: enabled for app QA, disabled again"), fixes.restorePlugins("run-1"))
        assertEquals(setOf(INSPECTOR_PLUGIN_ID), enabledPluginsRepository.enabledPluginIds)
    }

    @Test
    fun `a plugin a run turned on stays on while another run goes on, and the last run turns it off`() = runTest {
        fixes.addActiveRun("run-1")
        fixes.addActiveRun("run-2")
        fixes.enablePluginForRun(pluginId = NETWORK_PLUGIN_ID, sessionId = SESSION_ID, probeTool = PROBE_TOOL, runId = "run-1")

        fixes.restorePlugins("run-1")
        assertTrue(enabledPluginsRepository.isPluginEnabled(NETWORK_PLUGIN_ID))

        fixes.restorePlugins("run-2")
        assertEquals(emptySet(), enabledPluginsRepository.enabledPluginIds)
    }

    private class InMemoryEnabledPluginsRepository : EnabledPluginsRepository {
        val enabledPluginIds = mutableSetOf<String>()

        override val enabledPluginIdsFlow: Flow<Set<String>> = emptyFlow()

        override val disabledPluginIdFlow: Flow<String> = emptyFlow()

        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) {
            if (enabled) enabledPluginIds += pluginId else enabledPluginIds -= pluginId
        }

        override suspend fun isPluginEnabled(pluginId: String): Boolean = pluginId in enabledPluginIds
    }

    private class PreloadedPluginFactoryRepository(pluginIds: Set<String>) : PluginFactoryRepository {
        override val loadedPlugins: Map<String, LoadedHostPlugin> = pluginIds.associateWith { pluginId ->
            LoadedHostPlugin(
                manifest = JetWhaleHostPluginManifest(pluginId = pluginId, pluginName = pluginId, version = "1.0.0", factoryClass = "unused"),
                factory = UnusedPluginFactory,
            )
        }

        override val loadedPluginsFlow: Flow<Map<String, LoadedHostPlugin>> = MutableStateFlow(loadedPlugins)

        override val failedJarsFlow: Flow<List<FailedPluginJar>> = emptyFlow()

        override suspend fun loadPlugin(pluginJarPath: String, expectedSha256: String?) = Unit

        override suspend fun unloadPluginJar(pluginJarPath: String) = Unit

        override fun findPluginIdsByJarPath(pluginJarPath: String): List<String> = emptyList()

        override suspend fun reloadPlugin(pluginJarPath: String, expectedSha256: String?): List<String> = emptyList()

        override fun tryRedefinePlugin(pluginJarPath: String): List<String> = emptyList()
    }

    private object UnusedPluginFactory : JetWhaleHostPluginFactory {
        override fun createPlugin(): JetWhaleHostPlugin = error("no plugin is created in this test")
    }

    private object AllToolsOfferedToolCaller : PluginToolCaller {
        override suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult = TargetResult.Done(output = null)

        override fun isToolOffered(sessionId: String, tool: String): Boolean = true
    }

    private object StoppedDebugWebSocketServer : DebugWebSocketServer {
        override val statusFlow: StateFlow<DebugWebSocketServerStatus> = MutableStateFlow(DebugWebSocketServerStatus.Stopped)

        override val sessionClosedFlow: Flow<String> = emptyFlow()

        override val serverStoppedFlow: Flow<Unit> = emptyFlow()

        override suspend fun start(host: String, port: Int, wssPort: Int?) = Unit

        override suspend fun stop() = Unit
    }

    private object AllowAllPermissionsRepository : McpPermissionsRepository {
        override val permissionsFlow: StateFlow<McpPermissions> = MutableStateFlow(McpPermissions.AllowAll)

        override suspend fun setHostGroupAllowed(group: McpHostToolGroup, allowed: Boolean) = Unit

        override suspend fun setPluginInspectAllowed(pluginId: String, allowed: Boolean) = Unit

        override suspend fun setPluginInteractAllowed(pluginId: String, allowed: Boolean) = Unit

        override suspend fun setPluginToolAllowed(toolName: String, allowed: Boolean) = Unit
    }
}

private const val INSPECTOR_PLUGIN_ID = "com.example.inspector"
private const val NETWORK_PLUGIN_ID = "com.example.network"
private const val SESSION_ID = "session-1"
private const val PROBE_TOOL = "com.example.inspector.getTree"
