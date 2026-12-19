package com.kitakkun.jetwhale.host.mcp

import com.kitakkun.jetwhale.host.model.AiOperatedUiTargetsService
import com.kitakkun.jetwhale.host.model.McpCapablePlugins
import com.kitakkun.jetwhale.host.model.McpToolParameterSummary
import com.kitakkun.jetwhale.host.model.McpToolSummary
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.sdk.AiOperatedUiTargetsReporter
import com.kitakkun.jetwhale.host.sdk.InternalJetWhaleHostApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCapablePlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpToolDescriptor
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Registry that tracks MCP tools contributed by plugin instances that implement
 * [JetWhaleMcpCapablePlugin].
 *
 * A single tool entry covers all sessions that have the plugin installed. When a tool is
 * invoked, the caller must supply a `sessionId` argument so the registry can route the
 * call to the correct plugin instance.
 */
class McpToolRegistry(
    private val pluginInstanceService: PluginInstanceService,
    private val aiOperatedUiTargetsService: AiOperatedUiTargetsService,
) {
    private val logger = Logger.getLogger(McpToolRegistry::class.java.name)

    /**
     * Maps a tool name to its descriptor and the set of (sessionId → pluginId) pairs
     * that currently have the tool active.
     */
    private val registrations: ConcurrentHashMap<String, PluginToolEntry> = ConcurrentHashMap()

    private val publishLock = Any()

    /**
     * Which plugins currently offer MCP tools, so the UI can mark them before an agent acts.
     */
    val mcpCapablePluginsFlow: StateFlow<McpCapablePlugins>
        field = MutableStateFlow(McpCapablePlugins.Empty)

    /**
     * Registers all MCP tools declared by a plugin instance.
     * Only called if the plugin implements [JetWhaleMcpCapablePlugin].
     */
    fun register(pluginId: String, sessionId: String, plugin: JetWhaleMcpCapablePlugin) = synchronized(publishLock) {
        plugin.mcpCommands.forEach { command ->
            val entry = registrations.getOrPut(command.name) {
                PluginToolEntry(descriptor = command.toDescriptor(), sessionToPlugin = ConcurrentHashMap())
            }
            entry.sessionToPlugin[sessionId] = pluginId
        }
        publishCapablePlugins()
    }

    /**
     * Removes the given session from every tool entry.
     * Tool entries with no remaining sessions are cleaned up.
     */
    fun unregister(pluginId: String, sessionId: String) = synchronized(publishLock) {
        registrations.entries.removeIf { (_, entry) ->
            if (entry.sessionToPlugin[sessionId] == pluginId) {
                entry.sessionToPlugin.remove(sessionId)
            }
            entry.sessionToPlugin.isEmpty()
        }
        publishCapablePlugins()
    }

    /**
     * Dispatches a tool call to the owning plugin instance.
     *
     * The [arguments] map must contain a `sessionId` key that identifies the target session.
     * That key is stripped before forwarding to the plugin.
     *
     * A missing `sessionId`, or a session the tool is not offered in, is answered with an error result
     * that names the sessions the tool is available in.
     *
     * The command runs with the plugin instance's [AiOperatedUiTargetsReporter] in its coroutine
     * context, so its marked blocks reach that instance's UI.
     *
     * @return The command's result; an error result for a caller mistake or a command that threw;
     * or null when no plugin instance serves [toolName] in that session.
     */
    @OptIn(InternalJetWhaleHostApi::class)
    suspend fun dispatch(toolName: String, arguments: Map<String, JsonElement>): CallToolResult? {
        val entry = registrations[toolName] ?: return null
        val sessionId = (arguments["sessionId"] as? JsonPrimitive)?.content
            ?: return errorResult("'sessionId' is required: the session to run '$toolName' in (available in: ${entry.availableSessions()}).")
        val pluginId = entry.sessionToPlugin[sessionId]
            ?: return errorResult("'$toolName' is not available in session '$sessionId' (available in: ${entry.availableSessions()}).")
        val plugin = pluginInstanceService.getPluginInstanceForSession(
            pluginId = pluginId,
            sessionId = sessionId,
        ) as? JetWhaleMcpCapablePlugin ?: return null
        val command = plugin.mcpCommands.firstOrNull { it.name == toolName } ?: return null
        return try {
            val text = withContext(aiOperatedUiTargetsService.reporterFor(pluginId = pluginId, sessionId = sessionId)) {
                command.execute(JetWhaleMcpArguments(JsonObject(arguments - "sessionId")))
            }
            CallToolResult(content = listOf(TextContent(text)))
        } catch (e: JetWhaleMcpArgumentException) {
            errorResult(e.message.orEmpty())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.log(Level.WARNING, "MCP tool '$toolName' of plugin '$pluginId' threw", e)
            errorResult("the tool of plugin '$pluginId' failed: $e")
        }
    }

    /**
     * Resolves which plugin would handle [toolName] for [sessionId], without invoking it.
     * Used to attribute an in-flight tool call to a plugin for the AI activity indicator.
     */
    fun pluginIdFor(toolName: String, sessionId: String): String? = registrations[toolName]?.sessionToPlugin?.get(sessionId)

    // toSortedSet() copies the live view in one pass; sorted() on a single session reads the size,
    // then the key, and throws if the session leaves in between.
    private fun PluginToolEntry.availableSessions(): String = sessionToPlugin.keys.toSortedSet().joinToString().ifEmpty { "no session" }

    /** Removes all registered plugin tools. Call on server stop to avoid stale entries on restart. */
    fun clear() = synchronized(publishLock) {
        registrations.clear()
        publishCapablePlugins()
    }

    private fun publishCapablePlugins() {
        val toolsBySessionAndPlugin = mutableMapOf<String, MutableMap<String, MutableList<McpToolSummary>>>()
        registrations.forEach { (toolName, entry) ->
            val summary = McpToolSummary(
                name = toolName,
                description = entry.descriptor.description,
                parameters = entry.descriptor.parameters.map { (paramName, param) ->
                    McpToolParameterSummary(
                        name = paramName,
                        type = (param.schema["type"] as? JsonPrimitive)?.content.orEmpty(),
                        required = param.required,
                        description = param.description,
                    )
                },
            )
            entry.sessionToPlugin.forEach { (sessionId, pluginId) ->
                toolsBySessionAndPlugin
                    .getOrPut(sessionId) { mutableMapOf() }
                    .getOrPut(pluginId) { mutableListOf() }
                    .add(summary)
            }
        }
        mcpCapablePluginsFlow.value = McpCapablePlugins(
            toolsBySessionAndPlugin.mapValues { (_, byPlugin) ->
                byPlugin.mapValues { (_, tools) -> tools.sortedBy(McpToolSummary::name) }
            },
        )
    }

    /** Returns all tools that have at least one active session, with their descriptors. */
    fun allRegistrations(): List<Pair<String, JetWhaleMcpToolDescriptor>> = registrations.entries
        .filter { it.value.sessionToPlugin.isNotEmpty() }
        .map { (name, entry) -> name to entry.descriptor }
}

data class PluginToolEntry(
    val descriptor: JetWhaleMcpToolDescriptor,
    val sessionToPlugin: ConcurrentHashMap<String, String>,
)
