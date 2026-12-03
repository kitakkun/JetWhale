package com.kitakkun.jetwhale.host.appqa.target

import com.kitakkun.jetwhale.host.model.FailedPluginJar
import com.kitakkun.jetwhale.host.model.HeadlessPlugins
import com.kitakkun.jetwhale.host.model.LoadedHostPlugin
import com.kitakkun.jetwhale.host.model.LoadedPluginInstance
import com.kitakkun.jetwhale.host.model.McpHostToolGroup
import com.kitakkun.jetwhale.host.model.McpPermissions
import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import com.kitakkun.jetwhale.host.model.PluginInstanceEvent
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidence
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceProvider
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceRequest
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.protocol.messaging.PluginFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginEvidenceCollectorTest {
    @Test
    fun `a file a provider hands that cannot be copied is left out, and the rest of its evidence is kept`() = runBlocking<Unit> {
        val collector = PluginEvidenceCollector(OneProviderInstanceService, NoLoadedPluginFactoryRepository, AllowAllPermissionsRepository)

        val evidence = collector.collect(sessionIds = listOf(SESSION_ID), deviceIds = emptyList(), fromEpochMillis = 0, toEpochMillis = 1, outputDirectory = Files.createTempDirectory("jetwhale-evidence-collector-test"))

        assertEquals(listOf("state"), evidence.map(CollectedEvidence::kind))
    }

    /** Gives its state as JSON, and a screenshot file that is already gone. */
    private class VanishedScreenshotProvider :
        JetWhaleHostPlugin(),
        JetWhaleEvidenceProvider {
        override suspend fun provideEvidence(request: JetWhaleEvidenceRequest): List<JetWhaleEvidence> = listOf(
            JetWhaleEvidence.Json(kind = "state", title = "State", description = "The plugin's state.", json = JsonObject(emptyMap())),
            JetWhaleEvidence.FileContent(kind = "screenshot", title = "Screen", description = "The device's screen.", file = Files.createTempDirectory("jetwhale-vanished").resolve("screen.png").toFile(), mediaType = "image/png"),
        )
    }

    private object OneProviderInstanceService : PluginInstanceService {
        private val instance = LoadedPluginInstance(pluginId = "com.example.mirror", sessionId = SESSION_ID, plugin = VanishedScreenshotProvider())

        override val pluginInstanceEventFlow: SharedFlow<PluginInstanceEvent> = MutableSharedFlow()

        override val headlessPluginsFlow: StateFlow<HeadlessPlugins> = MutableStateFlow(HeadlessPlugins(emptyMap()))

        override fun getLoadedPluginInstances(): List<LoadedPluginInstance> = listOf(instance)

        override fun unloadPluginInstanceForSession(sessionId: String) = Unit

        override fun getPluginInstanceForSession(pluginId: String, sessionId: String): JetWhaleHostPlugin? = null

        override fun unloadPluginInstancesForPlugin(pluginId: String) = Unit

        override fun clearAppSessionPluginInstances() = Unit

        override fun initializePluginInstancesForSessionsIfNeeded(pluginId: String, sessionIds: Set<String>): Set<String> = emptySet()

        override fun startPluginInstancePreparation(pluginId: String, sessionId: String) = Unit

        override suspend fun routeFrame(sessionId: String, frame: PluginFrame) = Unit
    }

    private object NoLoadedPluginFactoryRepository : PluginFactoryRepository {
        override val loadedPlugins: Map<String, LoadedHostPlugin> = emptyMap()

        override val loadedPluginsFlow: Flow<Map<String, LoadedHostPlugin>> = MutableStateFlow(emptyMap())

        override val failedJarsFlow: Flow<List<FailedPluginJar>> = emptyFlow()

        override suspend fun loadPlugin(pluginJarPath: String, expectedSha256: String?) = Unit

        override suspend fun unloadPluginJar(pluginJarPath: String) = Unit

        override fun findPluginIdsByJarPath(pluginJarPath: String): List<String> = emptyList()

        override suspend fun reloadPlugin(pluginJarPath: String, expectedSha256: String?): List<String> = emptyList()

        override fun tryRedefinePlugin(pluginJarPath: String): List<String> = emptyList()
    }

    private object AllowAllPermissionsRepository : McpPermissionsRepository {
        override val permissionsFlow: StateFlow<McpPermissions> = MutableStateFlow(McpPermissions.AllowAll)

        override suspend fun setHostGroupAllowed(group: McpHostToolGroup, allowed: Boolean) = Unit

        override suspend fun setPluginInspectAllowed(pluginId: String, allowed: Boolean) = Unit

        override suspend fun setPluginInteractAllowed(pluginId: String, allowed: Boolean) = Unit

        override suspend fun setPluginToolAllowed(toolName: String, allowed: Boolean) = Unit
    }
}

private const val SESSION_ID = "session-1"
