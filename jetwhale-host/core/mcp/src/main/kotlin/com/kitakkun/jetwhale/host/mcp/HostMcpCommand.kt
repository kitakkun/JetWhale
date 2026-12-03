package com.kitakkun.jetwhale.host.mcp

import com.kitakkun.jetwhale.host.model.McpHostToolGroup
import com.kitakkun.jetwhale.host.model.McpToolPermission
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * A built-in MCP tool scoped to the debug tool itself, written with the same parameter DSL that
 * plugins use for their own commands.
 *
 * Unlike a plugin command — which [McpToolRegistry] routes to one plugin instance and which
 * therefore carries an injected `sessionId` — a host command targets the host as a whole, so its
 * schema is exactly the parameters it declares.
 *
 * Implementations must be stateless beyond their injected dependencies: one instance serves every
 * SSE connection, concurrently.
 *
 * Contribute one with an explicit binding, because the single declared supertype of a subclass is
 * [HostMcpCommand], not [JetWhaleMcpTool]:
 * ```kotlin
 * @Inject
 * @ContributesIntoSet(AppScope::class, binding = binding<JetWhaleMcpTool>())
 * class MyHostCommand(...) : HostMcpCommand()
 * ```
 */
abstract class HostMcpCommand :
    JetWhaleMcpCommand(),
    JetWhaleMcpTool {

    // Lazy, never eager: base-class initializers run before the subclass declares its parameters,
    // and reading the descriptor seals the parameter list.
    private val descriptor by lazy(::toDescriptor)

    /**
     * Which host group this command belongs to. Abstract rather than defaulted: a new host tool has
     * to state its blast radius, and the safest group is not a sensible guess for all of them.
     */
    abstract val group: McpHostToolGroup

    final override fun register(registrar: McpToolRegistrar) {
        registrar.addTool(
            name = descriptor.name,
            description = descriptor.description,
            inputSchema = descriptor.toToolSchema(),
            permission = McpToolPermission.HostGroup(group),
        ) { request ->
            // A command failing in any way answers with the tool's error result rather than an MCP
            // protocol error.
            try {
                val unknownParameterNames = request.arguments.orEmpty().keys - descriptor.parameters.keys
                if (unknownParameterNames.isNotEmpty()) throw JetWhaleMcpArgumentException("unknown parameter ${unknownParameterNames.sorted().joinToString { "'$it'" }}")
                val result = execute(JetWhaleMcpArguments(JsonObject(request.arguments ?: emptyMap())))
                CallToolResult(content = listOf(TextContent(result)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: JetWhaleMcpArgumentException) {
                errorResult("${e.message.orEmpty()}; ${descriptor.name} takes ${descriptor.parameters.keys.sorted().joinToString().ifEmpty { "no parameters" }}")
            } catch (e: Exception) {
                errorResult("${e::class.simpleName}: ${e.message.orEmpty()}")
            }
        }
    }
}
