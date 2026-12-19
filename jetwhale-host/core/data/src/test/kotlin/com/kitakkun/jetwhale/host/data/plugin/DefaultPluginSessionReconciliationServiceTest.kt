package com.kitakkun.jetwhale.host.data.plugin

import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.EnabledPluginsRepository
import com.kitakkun.jetwhale.host.model.FailedPluginJar
import com.kitakkun.jetwhale.host.model.HeadlessPlugins
import com.kitakkun.jetwhale.host.model.HostSession
import com.kitakkun.jetwhale.host.model.LoadedHostPlugin
import com.kitakkun.jetwhale.host.model.LoadedPluginInstance
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import com.kitakkun.jetwhale.host.model.PluginInstanceEvent
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.model.PluginReconciliationEvent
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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

    private val bothSessionsPluginId = "com.example.inspector"

    private val bothSessionsPlugin = LoadedHostPlugin(
        manifest = JetWhaleHostPluginManifest(
            pluginId = bothSessionsPluginId,
            pluginName = "Inspector",
            version = "1.0.0",
            factoryClass = "com.example.InspectorFactory",
            runsInHostSession = true,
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

    @Test
    fun `a plugin that runs in the host session too targets it and the apps that advertise it`() {
        val factoryRepository = FakePluginFactoryRepository().apply { load(bothSessionsPlugin) }
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(MutableStateFlow(persistentListOf())),
            enabledPluginsRepository = FakeEnabledPluginsRepository(emptySet()),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = FakePluginInstanceService(factoryRepository),
        )
        val advertisingSession = activeSession.copy(id = "session-2", installedPlugins = persistentListOf(JetWhalePluginInfo(bothSessionsPluginId, "1.0.0")))

        assertEquals(setOf(HostSession.ID, "session-2"), service.targetSessionIds(bothSessionsPluginId, listOf(activeSession, advertisingSession)))
        assertEquals(setOf(HostSession.ID), service.targetSessionIds(bothSessionsPluginId, emptyList()))
    }

    @Test
    fun `runsInHostSession changes nothing for a plugin that needs no agent`() {
        val factoryRepository = FakePluginFactoryRepository().apply {
            load(
                hostOnlyPlugin.copy(
                    manifest = JetWhaleHostPluginManifest(
                        pluginId = hostOnlyPluginId,
                        pluginName = "Device",
                        version = "1.0.0",
                        factoryClass = "com.example.DeviceFactory",
                        requiresAgent = false,
                        runsInHostSession = true,
                    ),
                ),
            )
        }
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(MutableStateFlow(persistentListOf())),
            enabledPluginsRepository = FakeEnabledPluginsRepository(emptySet()),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = FakePluginInstanceService(factoryRepository),
        )

        assertEquals(setOf(HostSession.ID), service.targetSessionIds(hostOnlyPluginId, listOf(activeSession)))
    }

    @Test
    fun `the host session's instance exists with no app connected and is never announced to an agent`() = runBlocking {
        val factoryRepository = FakePluginFactoryRepository().apply { load(bothSessionsPlugin) }
        val instanceService = FakePluginInstanceService(factoryRepository)
        val sessions = MutableStateFlow<ImmutableList<DebugSession>>(persistentListOf())
        val service = DefaultPluginSessionReconciliationService(
            sessionRepository = FakeDebugSessionRepository(sessions),
            enabledPluginsRepository = FakeEnabledPluginsRepository(setOf(bothSessionsPluginId)),
            pluginFactoryRepository = factoryRepository,
            pluginInstanceService = instanceService,
        )
        val events = Channel<PluginReconciliationEvent>(Channel.UNLIMITED)
        val collectJob = launch { service.reconciliationEvents().collect(events::send) }

        assertEquals(setOf(HostSession.ID), withTimeout(TIMEOUT_MILLIS) { instanceService.calls.receive() })

        sessions.value = persistentListOf(activeSession.copy(installedPlugins = persistentListOf(JetWhalePluginInfo(bothSessionsPluginId, "1.0.0"))))

        assertEquals(setOf(sessionId), withTimeout(TIMEOUT_MILLIS) { instanceService.calls.receive() })
        assertEquals(PluginReconciliationEvent.Activated(bothSessionsPluginId, setOf(sessionId)), withTimeout(TIMEOUT_MILLIS) { events.receive() })
        assertNull(events.tryReceive().getOrNull())

        collectJob.cancel()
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
        override fun getLoadedPluginInstances(): List<LoadedPluginInstance> = emptyList()
        override fun unloadPluginInstanceForSession(sessionId: String) = Unit
        override fun getPluginInstanceForSession(pluginId: String, sessionId: String): JetWhaleHostPlugin? = null
        override fun unloadPluginInstancesForPlugin(pluginId: String) = Unit
        override fun clearAppSessionPluginInstances() = Unit
        override suspend fun routeFrame(sessionId: String, frame: PluginFrame) = Unit
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
