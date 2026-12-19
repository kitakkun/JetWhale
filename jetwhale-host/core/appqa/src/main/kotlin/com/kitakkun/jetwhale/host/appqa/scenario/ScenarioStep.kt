package com.kitakkun.jetwhale.host.appqa.scenario

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * @property on The actor the step's action runs on.
 * @property action What the step does; null for a step that only waits and checks.
 * @property actionRunCount How many times [action] runs, back to back and on the node it found once:
 *   the action's `repeat`, else 1.
 * @property until What the step waits for after acting. Waiting longer than the timeout stops the
 *   item: the runner could not reach what the item checks.
 * @property expectations Checked after [until] holds. These, and nothing else, decide whether the
 *   item passes.
 * @property captures Values read once the expectations hold, for later steps as `${vars.<name>}`.
 * @property timeoutMillis Overrides the config's step timeout.
 */
data class ScenarioStep(
    val on: String,
    val action: StepAction?,
    val actionRunCount: Int,
    val until: Condition?,
    val expectations: List<Expectation>,
    val captures: List<Capture>,
    val timeoutMillis: Long?,
    val note: String?,
)

/**
 * A condition a step checks to decide the item.
 *
 * @property holdMillis How long the condition has to keep holding once the step's expectations all
 *   hold; null when holding once is enough.
 */
data class Expectation(val condition: Condition, val holdMillis: Long?)

sealed interface StepAction {
    /** A node's own semantics action, the first choice: it needs no coordinates. */
    data class NodeAction(
        val actionName: String,
        val selector: NodeSelector,
        val text: TemplatedText?,
        val index: Int?,
        val scrollX: Int?,
        val scrollY: Int?,
    ) : StepAction

    /** A device tap at a node's center, for a gesture the node's actions do not cover. */
    data class TapNode(val selector: NodeSelector) : StepAction

    /** A device tap at a fixed point. The report marks the step as judged by coordinates. */
    data class TapPoint(val x: Int, val y: Int) : StepAction

    /** A device swipe between fixed points. The report marks the step as judged by coordinates. */
    data class Swipe(val fromX: Int, val fromY: Int, val toX: Int, val toY: Int, val durationMillis: Int?) : StepAction

    data class TypeText(val text: TemplatedText) : StepAction

    data class PressButton(val button: String) : StepAction

    /** Any MCP tool a plugin offers in the session, such as a Network mock rule or an Actions action. */
    data class CallTool(val tool: String, val arguments: JsonObject) : StepAction

    /** One of the config's named operations on a server or an external service. */
    data class RunOp(val call: OpCall) : StepAction

    /** A plain HTTP request, allowed only to a host on the environment guard's list. */
    data class Http(val request: HttpRequestTemplate) : StepAction
}

/** Whether the action is input that Mirror sends through the actor's device, rather than through the app's nodes or tools. */
val StepAction.isDeviceInput: Boolean
    get() = this is StepAction.TapNode || this is StepAction.TapPoint || this is StepAction.Swipe || this is StepAction.TypeText || this is StepAction.PressButton

/** A call of a named operation from the config, with its arguments as templates. */
data class OpCall(val op: String, val args: Map<String, TemplatedText>)

/**
 * @property body A JSON body, sent with its string values filled in, or a text body.
 */
data class HttpRequestTemplate(
    val method: String,
    val url: TemplatedText,
    val headers: Map<String, TemplatedText>,
    val body: JsonElement?,
    val timeoutMillis: Long?,
)

/**
 * Text with references in one form, `${namespace.name}`: `${env.NAME}` for an environment variable,
 * `${vars.name}` for a value captured earlier, `${args.name}` for an argument inside a state or op,
 * and `${accounts.name.field}` for an account's field. References nest, innermost first. The
 * template, never a secret's value, is what run records and reports show.
 */
@JvmInline
value class TemplatedText(val template: String)

/**
 * Picks exactly one node. Every attribute given has to match exactly.
 *
 * @property within Narrows the search to the subtree of the one node this selector picks.
 * @property nth Picks the nth match, counted from 0 in tree order, when several match. Without it,
 *   several matches stop the item as ambiguous.
 */
data class NodeSelector(
    val testTag: String?,
    val text: String?,
    val textContains: String?,
    val contentDescription: String?,
    val role: String?,
    val resourceId: String?,
    val within: NodeSelector?,
    val nth: Int?,
) {
    /** Text and descriptions change with the app's language; a test tag does not. */
    val isLocaleSensitive: Boolean
        get() = text != null || textContains != null || contentDescription != null || within?.isLocaleSensitive == true
}

/** Something a step waits for or checks. */
sealed interface Condition {
    /**
     * @property on The actor whose screen is checked.
     * @property absent Holds when no node matches.
     * @property has What the one matching node must show; null to only require that it exists.
     */
    data class Node(
        val on: String,
        val selector: NodeSelector,
        val absent: Boolean,
        val has: NodeState?,
    ) : Condition

    /**
     * Requests the actor's app made during the step.
     *
     * @property count Exactly this many; without it, at least one.
     * @property absent Holds when the app made no such request.
     */
    data class Request(
        val on: String,
        val method: String?,
        val urlContains: String?,
        val status: Int?,
        val count: Int?,
        val absent: Boolean,
    ) : Condition

    /** The output of a named operation, polled until it holds. */
    data class Op(val call: OpCall, val check: OutputCheck) : Condition

    /** The output of a JetWhale MCP tool in the actor's session, polled until it holds. */
    data class Tool(val on: String, val tool: String, val arguments: JsonObject, val check: OutputCheck) : Condition

    /**
     * JSON evidence a plugin provided for the step's time window.
     *
     * @property providerId The id of the plugin that provides it.
     * @property kind The kind of entry, when the provider gives several.
     */
    data class Evidence(val on: String, val providerId: String, val kind: String?, val check: OutputCheck) : Condition
}

/** The actor a condition is checked on; null for an op, which checks a server or a service. */
val Condition.actor: String?
    get() = when (this) {
        is Condition.Node -> on
        is Condition.Request -> on
        is Condition.Tool -> on
        is Condition.Evidence -> on
        is Condition.Op -> null
    }

data class NodeState(
    val text: String?,
    val textContains: String?,
    val editableText: String?,
    val contentDescription: String?,
    val enabled: Boolean?,
    val selected: Boolean?,
    val focused: Boolean?,
    val toggleableState: String?,
)

/**
 * What an operation's output has to show. [path] is a JSON Pointer into the output: an HTTP op's
 * `{status, headers, body}`, or a command's `{exitCode, stdout, stderr}`, where a body or stdout
 * that parses as JSON is that JSON.
 *
 * @property equalTo The value at [path] has to equal this JSON value.
 * @property contains The value at [path], as text, has to contain this.
 */
data class OutputCheck(
    val path: String,
    val equalTo: JsonElement?,
    val contains: TemplatedText?,
    val exists: Boolean?,
)

/** Keeps a value for later steps as `${vars.<name>}`. */
sealed interface Capture {
    val name: String

    /** A node's text, or the first group of [regex] in it. */
    data class FromNode(override val name: String, val on: String, val selector: NodeSelector, val regex: Regex?) : Capture

    /** A value from the output of the step's op or HTTP request, at a JSON Pointer. */
    data class FromOutput(override val name: String, val path: String) : Capture
}
