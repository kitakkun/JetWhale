package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.OpDefinition
import com.kitakkun.jetwhale.host.appqa.config.OpImplementation
import com.kitakkun.jetwhale.host.appqa.config.ProcessCommand
import com.kitakkun.jetwhale.host.appqa.record.OpRunRecord
import com.kitakkun.jetwhale.host.appqa.scenario.HttpRequestTemplate
import com.kitakkun.jetwhale.host.appqa.scenario.OpCall
import com.kitakkun.jetwhale.host.appqa.scenario.TemplatedText
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI

/**
 * What an op, request or command gave back, and how it is written down.
 *
 * @property blockedReason Set when it could not run at all for a reason outside the app: a missing
 *   permission, a host off the allow-list, an unset secret.
 */
data class OperationOutcome(
    val succeeded: Boolean,
    val output: JsonElement,
    val record: OpRunRecord,
    val blockedReason: String?,
)

/**
 * Runs the config's named ops, plain HTTP requests and commands for a run, filling in references,
 * enforcing the environment guard on every HTTP target and masking what it records.
 *
 * @param commandsAllowed Whether the "run project commands" permission is granted; without it every
 *   command is refused and the items that need one are blocked.
 */
class OperationRunner(
    private val ops: Map<String, OpDefinition>,
    private val services: ExternalServices,
    private val resolver: TemplateResolver,
    private val masker: EvidenceMasker,
    private val guard: EnvironmentGuard,
    private val commandsAllowed: Boolean,
    private val defaultTimeoutMillis: Long,
) {
    suspend fun runOp(call: OpCall, scope: ResolutionScope, target: ScenarioTarget?): OperationOutcome {
        val definition = ops[call.op] ?: return blocked(label = "op ${call.op}", reason = "op '${call.op}' is not defined in config.json")
        return catchingUnresolvedReference(label = "op ${call.op}") {
            val opScope = ResolutionScope(args = call.args.mapValues { (_, value) -> resolver.resolve(value, scope) }, paramKinds = definition.params)
            when (val implementation = definition.implementation) {
                is OpImplementation.Http -> sendHttp(implementation.request, opScope, label = "op ${call.op}", timeoutMillis = definition.timeoutMillis ?: defaultTimeoutMillis)
                is OpImplementation.Command -> runCommand(implementation.command, opScope, label = "op ${call.op}")
                is OpImplementation.Tool -> callTool(implementation.tool, resolver.resolve(implementation.arguments, opScope) as JsonObject, target, label = "op ${call.op}")
            }
        }
    }

    suspend fun sendHttp(request: HttpRequestTemplate, scope: ResolutionScope, label: String, timeoutMillis: Long): OperationOutcome = catchingUnresolvedReference(label) {
        val url = resolver.resolve(request.url, scope)
        guard.refusalOfUrl(url)?.let { return@catchingUnresolvedReference blocked(label, reason = it) }
        val startedAt = System.currentTimeMillis()
        val body = request.body?.let { resolver.resolve(it, scope) }?.let { if (it is JsonPrimitive && it.isString) it.content else it.toString() }
        val result = services.sendHttp(
            method = request.method,
            url = url,
            headers = request.headers.mapValues { (_, value) -> resolver.resolve(value, scope) },
            body = body,
            timeoutMillis = request.timeoutMillis ?: timeoutMillis,
        )
        outcome(label, startedAt, result.succeeded, request = result.request, output = result.output)
    }

    suspend fun runCommand(command: ProcessCommand, scope: ResolutionScope, label: String): OperationOutcome = catchingUnresolvedReference(label) {
        if (!commandsAllowed) {
            return@catchingUnresolvedReference blocked(label, reason = "the \"Run project commands\" permission is not granted; allow it in Settings → AI Agents → Permissions")
        }
        val startedAt = System.currentTimeMillis()
        val result = services.runCommand(
            arguments = command.arguments.map { resolver.resolve(it, scope) },
            displayArguments = command.arguments.map(TemplatedText::template),
            workingDirectory = command.workingDirectory,
            timeoutMillis = command.timeoutMillis,
        )
        outcome(label, startedAt, result.succeeded, request = result.request, output = result.output)
    }

    suspend fun callTool(tool: String, arguments: JsonObject, target: ScenarioTarget?, label: String): OperationOutcome {
        target ?: return blocked(label, reason = "no actor to call '$tool' on")
        val startedAt = System.currentTimeMillis()
        val request = buildJsonObject {
            put("tool", tool)
            put("arguments", arguments)
        }
        return when (val result = target.callTool(tool, arguments)) {
            is TargetResult.Done -> outcome(label, startedAt, succeeded = true, request = request, output = result.output ?: JsonNull)
            is TargetResult.Refused -> outcome(label, startedAt, succeeded = false, request = request, output = buildJsonObject { put("error", result.message) })
        }
    }

    private inline fun catchingUnresolvedReference(label: String, block: () -> OperationOutcome): OperationOutcome = try {
        block()
    } catch (e: UnresolvedReferenceException) {
        blocked(label, reason = e.message.orEmpty())
    }

    private fun outcome(label: String, startedAt: Long, succeeded: Boolean, request: JsonElement, output: JsonElement) = OperationOutcome(
        succeeded = succeeded,
        output = output,
        record = OpRunRecord(
            label = label,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = System.currentTimeMillis(),
            succeeded = succeeded,
            request = masker.maskJson(request, providerId = null),
            output = masker.maskJson(output, providerId = null),
        ),
        blockedReason = null,
    )

    private fun blocked(label: String, reason: String): OperationOutcome {
        val now = System.currentTimeMillis()
        val maskedReason = masker.maskText(reason)
        return OperationOutcome(
            succeeded = false,
            output = buildJsonObject { put("error", maskedReason) },
            record = OpRunRecord(label = label, startedAtEpochMillis = now, endedAtEpochMillis = now, succeeded = false, request = null, output = JsonPrimitive(maskedReason)),
            blockedReason = maskedReason,
        )
    }
}

/**
 * Keeps a run off hosts the config does not allow: every HTTP request the run sends, and every
 * request the app is seen to make.
 *
 * @param allowedHosts Host names, or `*.example.test` for a domain and its subdomains; null when the
 *   config lists none, which leaves destinations unguarded.
 */
class EnvironmentGuard(private val allowedHosts: List<String>?, private val enabled: Boolean) {
    val description: String
        get() = when {
            !enabled -> "environment guard: off (config)"
            allowedHosts == null -> "environment guard: no allowed hosts configured, so network destinations are not guarded"
            else -> "environment guard: on, allowing ${allowedHosts.joinToString()}"
        }

    /** Why a request to [url] is refused, or null when it may go. */
    fun refusalOfUrl(url: String): String? {
        if (!enabled || allowedHosts == null) return null
        val host = runCatching { URI.create(url).host }.getOrNull() ?: return "'$url' names no host"
        return if (isAllowed(host)) null else "$host is not on the environment guard's allowed hosts"
    }

    private fun isAllowed(host: String): Boolean = allowedHosts.orEmpty().any { allowed ->
        if (allowed.startsWith("*.")) host == allowed.removePrefix("*.") || host.endsWith(allowed.removePrefix("*")) else host.equals(allowed, ignoreCase = true)
    }
}
