package com.kitakkun.jetwhale.host.data.plugin

import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.EnabledPluginsRepository
import com.kitakkun.jetwhale.host.model.FailedPluginJar
import com.kitakkun.jetwhale.host.model.HeadlessPlugins
import com.kitakkun.jetwhale.host.model.HostSession
import com.kitakkun.jetwhale.host.model.LoadedHostPlugin
import com.kitakkun.jetwhale.host.model.LoadedPluginInstance
import com.kitakkun.jetwhale.host.model.PluginComposeScene
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import com.kitakkun.jetwhale.host.model.PluginInstanceEvent
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.model.PluginScreenState
import com.kitakkun.jetwhale.host.model.SessionTransportSecurity
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginFactory
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginManifest
import com.kitakkun.jetwhale.protocol.messaging.PluginFrame
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleAppMetadata
import com.kitakkun.jetwhale.protocol.negotiation.JetWhalePluginInfo
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultPluginSessionReconciliationServiceTest {
    private val pluginId = "com.example.plugin"
    private val sessionId = "session-1"

    private val activeSession = DebugSession(
        id = sessionId,
        name = "test",
        isActive = true,
        transportSecurity = SessionTransportSecurity.LOOPBACK,
        installedPlugins = persistentListOf(JetWhalePluginInfo(pluginId, "1.0.0")),
    )

    private val loadedPlugin = LoadedHostPlugin(
        manifest = JetWhaleHostPluginManifest(
            pluginId = pluginId,
            pluginName = "Test",
            version = "1.0.0",
            factoryClass = "com.example.TestFactory",
        ),
        factory = object : JetWhaleHostPluginFactory {
            override fun createPlugin(): JetWhaleHostPlugin = object : JetWhaleHostPlugin() {}
        },
    )

    private val hostOnlyPluginId = "com.example.device"

    private val hostOnlyPlugin = LoadedHostPlugin(
        manifest = JetWhaleHostPluginManifest(
            pluginId = hostOnlyPluginId,
            pluginName = "Device",
            version = "1.0.0",
            factoryClass = "com.example.DeviceFactory",
            requiresAgent = false,
        ),
        factory = object : JetWhaleHostPluginFactory {
            override fun createPlugin(): JetWhaleHostPlugin = object : JetWhaleHostPlugin() {}
        },
    )

    /**
     * A plugin installed while its id is already in the enabled set changes neither the enabled set
     * nor the session list, so loading it must be a reconciliation trigger of its own. Without it the
     * plugin never gets an instance and opening it fails until the app is restarted.
     */
    @Test
    fun `loading a plugin whose id is already enabled initializes its instances`() = runBlocking {
        val factoryRepository = FakePluginFactoryRepository()
        val instanceService = FakePluginInstanceService(factoryRepository)
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(MutableStateFlow(persistentListOf(activeSession))),
            enabledPluginsRepository = FakeEnabledPluginsRepository(setOf(pluginId)),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = instanceService,
        )

        val collectJob = launch { service.reconciliationEvents().collect { } }

        assertEquals(emptySet(), withTimeout(TIMEOUT_MILLIS) { instanceService.calls.receive() })

        factoryRepository.load(loadedPlugin)

        assertEquals(setOf(sessionId), withTimeout(TIMEOUT_MILLIS) { instanceService.calls.receive() })

        collectJob.cancel()
    }

    @Test
    fun `a plugin disabled while reconciliation was not running has its instances unloaded when it resumes`() = runBlocking {
        val factoryRepository = FakePluginFactoryRepository().apply { load(hostOnlyPlugin) }
        val instanceService = FakePluginInstanceService(factoryRepository).apply {
            loadedPluginIds = setOf(hostOnlyPluginId)
        }
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(MutableStateFlow(persistentListOf())),
            enabledPluginsRepository = FakeEnabledPluginsRepository(emptySet()),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = instanceService,
        )

        val collectJob = launch { service.reconciliationEvents().collect { } }

        assertEquals(hostOnlyPluginId, withTimeout(TIMEOUT_MILLIS) { instanceService.unloadedPluginIds.receive() })

        collectJob.cancel()
    }

    @Test
    fun `a plugin that needs no app is instantiated in the host session with no app connected`() = runBlocking {
        val factoryRepository = FakePluginFactoryRepository().apply { load(hostOnlyPlugin) }
        val instanceService = FakePluginInstanceService(factoryRepository)
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(MutableStateFlow(persistentListOf())),
            enabledPluginsRepository = FakeEnabledPluginsRepository(setOf(hostOnlyPluginId)),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = instanceService,
        )

        val collectJob = launch { service.reconciliationEvents().collect { } }

        assertEquals(setOf(HostSession.ID), withTimeout(TIMEOUT_MILLIS) { instanceService.calls.receive() })

        collectJob.cancel()
    }

    @Test
    fun `a plugin that needs no app targets the host session only and an app plugin never does`() {
        val factoryRepository = FakePluginFactoryRepository().apply {
            load(loadedPlugin)
            load(hostOnlyPlugin)
        }
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(MutableStateFlow(persistentListOf(activeSession))),
            enabledPluginsRepository = FakeEnabledPluginsRepository(emptySet()),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = FakePluginInstanceService(factoryRepository),
        )

        assertEquals(setOf(HostSession.ID), service.targetSessionIds(hostOnlyPluginId, listOf(activeSession)))
        assertEquals(setOf(sessionId), service.targetSessionIds(pluginId, listOf(activeSession)))
        assertEquals(emptySet(), service.targetSessionIds(pluginId, emptyList()))
    }

    private class FakeDebugSessionRepository(
        override val debugSessionsFlow: MutableStateFlow<ImmutableList<DebugSession>>,
    ) : DebugSessionRepository {
        override suspend fun registerDebugSession(
            sessionId: String,
            sessionName: String?,
            transportSecurity: SessionTransportSecurity,
            installedPlugins: List<JetWhalePluginInfo>,
            appMetadata: JetWhaleAppMetadata,
            appPlatform: String?,
        ) = Unit

        override fun unregisterDebugSession(sessionId: String) = Unit
        override fun markAllSessionsInactive() = Unit
    }

    private class FakeEnabledPluginsRepository(enabled: Set<String>) : EnabledPluginsRepository {
        override val enabledPluginIdsFlow: MutableStateFlow<Set<String>> = MutableStateFlow(enabled)
        override val disabledPluginIdFlow: MutableSharedFlow<String> = MutableSharedFlow()

        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) {
            enabledPluginIdsFlow.value = if (enabled) {
                enabledPluginIdsFlow.value + pluginId
            } else {
                enabledPluginIdsFlow.value - pluginId
            }
        }

        override suspend fun isPluginEnabled(pluginId: String): Boolean = pluginId in enabledPluginIdsFlow.value
    }

    private class FakePluginFactoryRepository : PluginFactoryRepository {
        override val loadedPluginsFlow: Flow<Map<String, LoadedHostPlugin>>
            field = MutableStateFlow<Map<String, LoadedHostPlugin>>(emptyMap())
        override val loadedPlugins: Map<String, LoadedHostPlugin> get() = loadedPluginsFlow.value
        override val failedJarsFlow: Flow<List<FailedPluginJar>> = MutableStateFlow(emptyList())

        fun load(plugin: LoadedHostPlugin) {
            loadedPluginsFlow.value = loadedPluginsFlow.value + (plugin.manifest.pluginId to plugin)
        }

        override suspend fun loadPlugin(pluginJarPath: String, expectedSha256: String?) = Unit
        override suspend fun unloadPluginJar(pluginJarPath: String) = Unit
        override fun findPluginIdsByJarPath(pluginJarPath: String): List<String> = emptyList()
        override suspend fun reloadPlugin(pluginJarPath: String, expectedSha256: String?): List<String> = emptyList()
        override fun tryRedefinePlugin(pluginJarPath: String): List<String> = emptyList()
    }

    private class FakePluginInstanceService(
        private val factoryRepository: PluginFactoryRepository,
    ) : PluginInstanceService {
        /** The session ids newly initialized by each reconciliation pass, in order. */
        val calls: Channel<Set<String>> = Channel(Channel.UNLIMITED)

        private val initializedSessionIds = mutableSetOf<String>()

        /** Plugins reported as having an instance in the host session. */
        var loadedPluginIds: Set<String> = emptySet()

        val unloadedPluginIds: Channel<String> = Channel(Channel.UNLIMITED)

        override val pluginInstanceEventFlow: SharedFlow<PluginInstanceEvent> = MutableSharedFlow()

        override val headlessPluginsFlow: StateFlow<HeadlessPlugins> = MutableStateFlow(HeadlessPlugins.Empty)

        override fun initializePluginInstancesForSessionsIfNeeded(pluginId: String, sessionIds: Set<String>): Set<String> {
            val newSessionIds = if (factoryRepository.loadedPlugins[pluginId] == null) {
                emptySet()
            } else {
                sessionIds - initializedSessionIds
            }
            initializedSessionIds += newSessionIds
            calls.trySend(newSessionIds)
            return newSessionIds
        }

        override fun startPluginInstancePreparation(pluginId: String, sessionId: String) = Unit
        override fun getLoadedPluginInstances(): List<LoadedPluginInstance> = loadedPluginIds.map { pluginId ->
            LoadedPluginInstance(pluginId = pluginId, sessionId = HostSession.ID, plugin = object : JetWhaleHostPlugin() {})
        }
        override fun unloadPluginInstanceForSession(sessionId: String) = Unit
        override fun getPluginInstanceForSession(pluginId: String, sessionId: String): JetWhaleHostPlugin? = null
        override fun pluginScreenStateFlow(pluginId: String, sessionId: String): Flow<PluginScreenState> = flowOf(PluginScreenState.Starting)
        override suspend fun getOrCreatePluginScene(pluginId: String, sessionId: String): PluginComposeScene? = null
        override fun recreatePluginScenes(pluginId: String) = Unit
        override fun unloadPluginInstancesForPlugin(pluginId: String) {
            unloadedPluginIds.trySend(pluginId)
        }
        override fun clearAppSessionPluginInstances() = Unit
        override suspend fun routeFrame(sessionId: String, frame: PluginFrame) = Unit
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
