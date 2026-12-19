package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.record.OpRunRecord
import com.kitakkun.jetwhale.host.appqa.record.UiSettleRecord
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.NodeState
import com.kitakkun.jetwhale.host.appqa.scenario.OutputCheck
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.target.NodeSelection
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.ObservedRequest
import com.kitakkun.jetwhale.host.appqa.target.RequestLog
import com.kitakkun.jetwhale.host.appqa.target.RequestMark
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.selectNode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Path

/** Where a condition stands at one look. */
sealed interface ConditionVerdict {
    data object Holds : ConditionVerdict

    /** @property nodeMissing Nothing matched the condition's selector. */
    data class Pending(val detail: String, val nodeMissing: Boolean) : ConditionVerdict

    data class Ambiguous(val detail: String, val candidates: List<String>) : ConditionVerdict

    /** The condition cannot be checked here: the plugin it needs is missing, say. */
    data class Unavailable(val reason: String) : ConditionVerdict
}

/**
 * What a step's conditions are checked against: the actors' screens (each read at most once per
 * look), the requests since the step began, and the step's own output.
 *
 * @property operationRecords Every op a condition ran, recorded for the step.
 */
class StepTimeWindow(
    val startedAtEpochMillis: Long,
    val requestMarks: Map<String, RequestMark>,
    val evidenceDirectory: Path,
    val scope: ResolutionScope,
) {
    private val screens = mutableMapOf<String, NodeTreeCapture>()

    val operationRecords: List<OpRunRecord>
        field = mutableListOf()

    /** The step's op or HTTP output, for a capture by path. */
    var actionOutput: JsonElement? = null

    /** How the step waited after its action for the UI to settle. */
    var uiSettle: UiSettleRecord? = null

    /**
     * The step's actor's UI tree just before its action, to tell whether the action changed anything;
     * null when the action is not on the actor's UI, or the tree could not be read.
     */
    var nodeTreeRootsBeforeAction: List<TargetNode>? = null

    /** Set when the step's action changed nothing in its actor's UI tree within this many ms. */
    var noVisibleResponseWithinMillis: Long? = null

    fun recordOperation(record: OpRunRecord) {
        operationRecords += record
    }

    suspend fun screenOf(actor: String, target: ScenarioTarget): NodeTreeCapture = screens.getOrPut(actor) { target.captureNodeTree() }

    /** Forgets the screens read so far, so the next look reads them again. */
    fun clearCachedScreens() {
        screens.clear()
    }
}

/**
 * Checks one condition: a node on an actor's screen, a request the actor's app made, an op's or a
 * tool's output, or a plugin's evidence.
 *
 * @param stepActor The actor the step runs on, where an op that calls a tool runs.
 */
class ConditionEvaluator(
    private val binding: StepBinding,
    private val stepActor: String,
    private val operationRunner: OperationRunner,
    private val resolver: TemplateResolver,
    private val plan: ScenarioPlanRenderer,
) {
    suspend fun evaluate(condition: Condition, timeWindow: StepTimeWindow): ConditionVerdict = when (condition) {
        is Condition.Node -> onTarget(condition.on) { target -> nodeVerdict(condition, timeWindow.screenOf(binding.actorOf(condition.on), target)) }

        is Condition.Request -> onTarget(condition.on) { target ->
            val mark = timeWindow.requestMarks[binding.actorOf(condition.on)]
            if (mark == null) ConditionVerdict.Unavailable("no request log for '${condition.on}'") else requestVerdict(condition, target.requestsSince(mark))
        }

        is Condition.Op -> {
            val outcome = operationRunner.runOp(condition.call, timeWindow.scope, target = binding.targetOf(stepActor))
            timeWindow.recordOperation(outcome.record)
            outcome.blockedReason?.let { ConditionVerdict.Unavailable(it) } ?: condition.check.verdictOn(outcome.output, timeWindow.scope)
        }

        is Condition.Tool -> onTarget(condition.on) { target ->
            val outcome = operationRunner.callTool(condition.tool, resolver.resolve(condition.arguments, timeWindow.scope) as JsonObject, target, label = "tool ${condition.tool}")
            timeWindow.recordOperation(outcome.record)
            condition.check.verdictOn(outcome.output, timeWindow.scope)
        }

        is Condition.Evidence -> onTarget(condition.on) { target -> evidenceVerdict(condition, target, timeWindow) }
    }

    private inline fun onTarget(actor: String, verdict: (ScenarioTarget) -> ConditionVerdict): ConditionVerdict {
        val target = binding.targetOf(actor) ?: return ConditionVerdict.Unavailable("actor '${binding.actorOf(actor)}' is bound to no session")
        return verdict(target)
    }

    private fun nodeVerdict(condition: Condition.Node, capture: NodeTreeCapture): ConditionVerdict {
        val roots = when (capture) {
            is NodeTreeCapture.Unavailable -> return ConditionVerdict.Unavailable("the UI tree could not be read: ${capture.reason}")
            is NodeTreeCapture.Captured -> capture.roots
        }
        val selectorText = plan.selectorText(condition.selector)
        return when (val selection = selectNode(roots, condition.selector)) {
            is NodeSelection.NotFound -> if (condition.absent) ConditionVerdict.Holds else ConditionVerdict.Pending("no node matches $selectorText", nodeMissing = true)

            is NodeSelection.Ambiguous -> if (condition.absent) {
                ConditionVerdict.Pending("$selectorText is still shown", nodeMissing = false)
            } else {
                ConditionVerdict.Ambiguous("${selection.candidates.size} nodes match $selectorText", selection.candidates.map { candidate -> (candidate.ancestors + candidate.node).joinToString(" › ", transform = TargetNode::label) })
            }

            is NodeSelection.Unique -> when {
                condition.absent && !selection.node.visible -> ConditionVerdict.Holds
                condition.absent -> ConditionVerdict.Pending("$selectorText is still shown", nodeMissing = false)
                !selection.node.visible -> ConditionVerdict.Pending("$selectorText exists but is out of view; bring it into view first", nodeMissing = false)
                else -> condition.has?.mismatchWith(selection.node)?.let { ConditionVerdict.Pending("$selectorText $it", nodeMissing = false) } ?: ConditionVerdict.Holds
            }
        }
    }

    private fun requestVerdict(condition: Condition.Request, log: RequestLog): ConditionVerdict {
        val requests = when (log) {
            is RequestLog.Unavailable -> return ConditionVerdict.Unavailable("the request log could not be read: ${log.reason}")
            is RequestLog.Observed -> log.requests
        }
        val matching = requests.filter { request -> request.matches(condition) }
        val subject = plan.conditionText(condition)
        return when {
            condition.absent -> if (matching.isEmpty()) ConditionVerdict.Holds else ConditionVerdict.Pending("wanted: $subject; saw ${matching.describe()}", nodeMissing = false)
            matching.isEmpty() -> ConditionVerdict.Pending("wanted: $subject; the app sent no such request", nodeMissing = false)
            matching.any { !it.isSettled } -> ConditionVerdict.Pending("wanted: $subject; a request is still in flight", nodeMissing = false)
            condition.count != null && matching.size != condition.count -> ConditionVerdict.Pending("wanted: $subject; saw ${matching.size}: ${matching.describe()}", nodeMissing = false)
            condition.status != null && matching.none { it.status == condition.status } -> ConditionVerdict.Pending("wanted: $subject; saw ${matching.describe()}", nodeMissing = false)
            else -> ConditionVerdict.Holds
        }
    }

    /**
     * Checks the JSON evidence a provider gives now. Whatever the providers write to answer is deleted
     * at once, since only that JSON decides; the step's own evidence is collected once it ends.
     */
    private suspend fun evidenceVerdict(condition: Condition.Evidence, target: ScenarioTarget, timeWindow: StepTimeWindow): ConditionVerdict {
        val conditionEvidenceDirectory = timeWindow.evidenceDirectory.resolve("conditions")
        val entries = try {
            target.collectEvidence(timeWindow.startedAtEpochMillis, System.currentTimeMillis(), conditionEvidenceDirectory)
        } finally {
            conditionEvidenceDirectory.toFile().deleteRecursively()
        }
        val json = entries.firstNotNullOfOrNull { entry -> entry.json?.takeIf { entry.providerId == condition.providerId && (condition.kind == null || entry.kind == condition.kind) } }
            ?: return ConditionVerdict.Pending("no JSON evidence from ${condition.providerId}${condition.kind?.let { " of kind $it" }.orEmpty()}", nodeMissing = false)
        return condition.check.verdictOn(json, timeWindow.scope)
    }

    private fun OutputCheck.verdictOn(output: JsonElement, scope: ResolutionScope): ConditionVerdict {
        val value = output.atPointer(path)
        val wanted = when {
            equalTo != null -> resolver.resolve(equalTo, scope).takeIf { value?.sameValueAs(it) != true }?.let { "= $it" }
            contains != null -> resolver.resolve(contains, scope).takeIf { value?.textValue()?.contains(it) != true }?.let { "containing \"$it\"" }
            else -> "${if (exists == false) "nothing" else "a value"} at $path".takeIf { (value != null) != (exists ?: true) }
        }
        return wanted?.let { ConditionVerdict.Pending("wanted ${path.ifEmpty { "/" }} $it; saw ${value ?: "nothing"}", nodeMissing = false) } ?: ConditionVerdict.Holds
    }
}

private fun NodeState.mismatchWith(node: TargetNode): String? {
    val mismatches = listOfNotNull(
        text?.takeIf { it != node.text }?.let { "shows \"${node.text}\", wanted \"$it\"" },
        textContains?.takeIf { node.text?.contains(it) != true }?.let { "shows \"${node.text}\", wanted text containing \"$it\"" },
        editableText?.takeIf { it != node.editableText }?.let { "holds \"${node.editableText}\", wanted \"$it\"" },
        contentDescription?.takeIf { it != node.contentDescription }?.let { "is described \"${node.contentDescription}\", wanted \"$it\"" },
        enabled?.takeIf { it != node.enabled }?.let { if (it) "is disabled" else "is enabled" },
        selected?.takeIf { it != node.selected }?.let { if (it) "is not selected" else "is selected" },
        focused?.takeIf { it != node.focused }?.let { if (it) "is not focused" else "is focused" },
        toggleableState?.takeIf { it != node.toggleableState }?.let { "is ${node.toggleableState}, wanted $it" },
    )
    return mismatches.takeIf { it.isNotEmpty() }?.joinToString("; ")
}

private fun ObservedRequest.matches(condition: Condition.Request): Boolean = (condition.method == null || method.equals(condition.method, ignoreCase = true)) && (condition.urlContains == null || url.contains(condition.urlContains))

private fun List<ObservedRequest>.describe(): String = joinToString { "${it.method} ${it.url} → ${it.status ?: if (it.failed) "failed" else "pending"}" }

/** The value at a JSON Pointer, or null when nothing is there. */
fun JsonElement.atPointer(pointer: String): JsonElement? {
    if (pointer.isEmpty()) return this
    // RFC 6901 decodes ~1 before ~0; the other order turns "~01" into "/" instead of "~1".
    return pointer.removePrefix("/").split('/').map { it.replace("~1", "/").replace("~0", "~") }.fold(this as JsonElement?) { current, token ->
        when (current) {
            is JsonObject -> current[token]
            is JsonArray -> token.toIntOrNull()?.let(current::getOrNull)
            else -> null
        }
    }
}

private fun JsonElement.sameValueAs(other: JsonElement): Boolean = when {
    this is JsonPrimitive && other is JsonPrimitive && !isString && !other.isString -> content.toDoubleOrNull()?.let { it == other.content.toDoubleOrNull() } ?: (content == other.content)
    else -> this == other
}

private fun JsonElement.textValue(): String = if (this is JsonPrimitive && isString) content else toString()
