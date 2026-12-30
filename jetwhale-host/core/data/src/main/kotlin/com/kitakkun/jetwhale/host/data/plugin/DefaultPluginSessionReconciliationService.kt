package com.kitakkun.jetwhale.host.data.plugin

import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.EnabledPluginsRepository
import com.kitakkun.jetwhale.host.model.HostSession
import com.kitakkun.jetwhale.host.model.PluginFactoryRepository
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.model.PluginReconciliationEvent
import com.kitakkun.jetwhale.host.model.PluginSessionReconciliationService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultPluginSessionReconciliationService(
    private val sessionRepository: DebugSessionRepository,
    private val enabledPluginsRepository: EnabledPluginsRepository,
    private val pluginFactoryRepository: PluginFactoryRepository,
    private val pluginInstanceService: PluginInstanceService,
) : PluginSessionReconciliationService {
    override fun requiresAgent(pluginId: String): Boolean = pluginFactoryRepository.loadedPlugins[pluginId]?.manifest?.requiresAgent ?: true

    override fun targetSessionIds(pluginId: String, sessions: List<DebugSession>): Set<String> = if (requiresAgent(pluginId)) {
        sessions
            .filter { session -> session.installedPlugins.any { it.pluginId == pluginId } }
            .map(DebugSession::id)
            .toSet()
    } else {
        setOf(HostSession.ID)
    }

    override fun reconciliationEvents(): Flow<PluginReconciliationEvent> = channelFlow {
        val activeSessionsFlow = sessionRepository.debugSessionsFlow.map { sessions -> sessions.filter(DebugSession::isActive) }
        // Held while either collector changes instances and reports it, so the agents hear the
        // changes in the order they were made.
        val instanceChangeLock = Mutex()

        launch {
            combine(
                enabledPluginsRepository.enabledPluginIdsFlow,
                activeSessionsFlow,
                // Loading a plugin is a trigger of its own: the enabled set only grows, so
                // installing a jar whose pluginId is already enabled changes neither flow above,
                // and the plugin would never get an instance.
                pluginFactoryRepository.loadedPluginsFlow,
            ) { enabledPluginIds, activeSessions, _ -> enabledPluginIds to activeSessions }
                .collect { (enabledPluginIds, activeSessions) ->
                    instanceChangeLock.withLock {
                        enabledPluginIds.forEach { pluginId -> activatePluginIfEnabled(pluginId, activeSessions) }
                    }
                }
        }

        launch {
            enabledPluginsRepository.disabledPluginIdFlow.collect { pluginId ->
                instanceChangeLock.withLock {
                    if (requiresAgent(pluginId)) {
                        send(PluginReconciliationEvent.Deactivated(pluginId))
                    }
                    pluginInstanceService.unloadPluginInstancesForPlugin(pluginId)
                    // When the plugin was enabled again before this unload, the collector above may
                    // already have found the old instances and activated nothing.
                    activatePluginIfEnabled(pluginId, activeSessionsFlow.first())
                }
            }
        }

        awaitClose { }
    }

    /**
     * Creates the instances [pluginId] lacks for [activeSessions], and reports the sessions that got one when it has an agent.
     * Does nothing when the plugin is disabled by now: the caller may have waited behind the disable that unloaded it.
     */
    private suspend fun ProducerScope<PluginReconciliationEvent>.activatePluginIfEnabled(pluginId: String, activeSessions: List<DebugSession>) {
        if (!enabledPluginsRepository.isPluginEnabled(pluginId)) return
        val activatedSessionIds = pluginInstanceService.initializePluginInstancesForSessionsIfNeeded(
            pluginId = pluginId,
            sessionIds = targetSessionIds(pluginId, activeSessions),
        )
        if (requiresAgent(pluginId) && activatedSessionIds.isNotEmpty()) {
            send(PluginReconciliationEvent.Activated(pluginId, activatedSessionIds))
        }
    }
}
