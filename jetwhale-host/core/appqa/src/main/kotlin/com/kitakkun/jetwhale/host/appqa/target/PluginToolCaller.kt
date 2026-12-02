package com.kitakkun.jetwhale.host.appqa.target

import com.kitakkun.jetwhale.host.mcp.McpToolRegistry
import com.kitakkun.jetwhale.host.model.McpPermissionsRepository
import com.kitakkun.jetwhale.host.model.McpToolPermission
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Calls a plugin's MCP tool in a session, the way an agent's call would reach it. */
interface PluginToolCaller {
    suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult

    fun isToolOffered(sessionId: String, tool: String): Boolean
}

/**
 * Calls plugin tools through the MCP tool registry, under the same permissions an agent has: a run
 * started by an agent can do nothing through the plugins that the agent could not do itself.
 */
@Inject
@ContributesBinding(AppScope::class)
class RegistryPluginToolCaller(
    private val toolRegistry: McpToolRegistry,
    private val permissionsRepository: McpPermissionsRepository,
) : PluginToolCaller {
    override fun isToolOffered(sessionId: String, tool: String): Boolean = toolRegistry.pluginIdFor(tool, sessionId) != null

    override suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult {
        val pluginId = toolRegistry.pluginIdFor(tool, sessionId)
            ?: return TargetResult.Refused("'$tool' is not offered in session '$sessionId'; is its plugin enabled there?")
        if (!permissionsRepository.permissionsFlow.value.allows(McpToolPermission.PluginTool(tool), pluginId)) {
            return TargetResult.Refused("'$tool' is not exposed to AI agents; allow it in Settings → AI Agents → Permissions")
        }
        val answer = toolRegistry.dispatch(tool, arguments + ("sessionId" to JsonPrimitive(sessionId)))
        return toolAnswerToResult(answer)
    }
}
