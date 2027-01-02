package com.kitakkun.jetwhale.host.appqa.target

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * What a scenario drives: one actor's app, through whatever plugins reach it. The runner knows
 * nothing about the plugins behind it; it reads nodes, acts, checks requests and collects
 * evidence only through this interface.
 */
interface ScenarioTarget {
    /** Capabilities this target offers, such as `plugin:<id>` or `device`, for `requires`. */
    suspend fun capabilities(): Set<String>

    /**
     * Whether Mirror lists the device the actor names in `deviceSerial`; null when it names none, or
     * when Mirror does not answer.
     */
    suspend fun isDeviceListed(): Boolean?

    /** Whether the app's session is still connected: false once the app crashed or disconnected. */
    suspend fun isSessionConnected(): Boolean

    /** What the run manifest records about the environment: device, OS, app and the like. */
    suspend fun describeEnvironment(): JsonObject

    suspend fun captureNodeTree(): NodeTreeCapture

    suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult

    suspend fun tap(x: Int, y: Int): TargetResult

    suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int?): TargetResult

    suspend fun typeText(text: String): TargetResult

    suspend fun pressButton(button: String): TargetResult

    suspend fun callTool(tool: String, arguments: JsonObject): TargetResult

    /** A position in the app's request log, so a step looks only at what came after it. */
    suspend fun markRequests(): RequestMark

    suspend fun requestsSince(mark: RequestMark): RequestLog

    suspend fun startVideo(): TargetResult

    /** Stops the video [startVideo] started and moves it to [destination]; null when there is none. */
    suspend fun stopVideo(destination: Path): Path?

    /** Evidence from every plugin that provides it, for the time window, written under [outputDirectory]. */
    suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence>

    /** Puts back what the run changed in the host on this target's behalf, and says what it was. */
    suspend fun restoreHostState(): List<String>
}

data class NodeActionRequest(
    val actionName: String,
    val text: String?,
    val index: Int?,
    val scrollX: Int?,
    val scrollY: Int?,
)

sealed interface TargetResult {
    /** @property output What the plugin answered, as JSON when it answered JSON. */
    data class Done(val output: JsonElement?) : TargetResult

    data class Refused(val message: String) : TargetResult
}

sealed interface NodeTreeCapture {
    /** @property json The tree as the plugin reported it, for the evidence record. */
    data class Captured(val roots: List<TargetNode>, val json: JsonElement) : NodeTreeCapture

    data class Unavailable(val reason: String) : NodeTreeCapture
}

data class RequestMark(val afterId: String?, val sinceEpochMillis: Long)

sealed interface RequestLog {
    data class Observed(val requests: List<ObservedRequest>) : RequestLog

    data class Unavailable(val reason: String) : RequestLog
}

/**
 * @property status Null while the request is still in flight.
 */
data class ObservedRequest(
    val id: String,
    val method: String,
    val url: String,
    val status: Int?,
    val failed: Boolean,
    val epochMillis: Long,
) {
    val isSettled: Boolean get() = status != null || failed
}

/**
 * @property providerId The plugin that provided it.
 * @property providerVersion That plugin's version, so a later reader knows what produced the entry.
 * @property json Set for a JSON entry, which a step's expectation can check.
 * @property file Set for an entry written to a file: where it is, under the output directory the target was given.
 */
data class CollectedEvidence(
    val providerId: String,
    val providerVersion: String?,
    val kind: String,
    val title: String,
    val description: String,
    val mediaType: String,
    val json: JsonElement?,
    val text: String?,
    val file: Path?,
)

/**
 * A node of the target's UI tree, in the target's own coordinates.
 *
 * @property id What [ScenarioTarget.performNodeAction] uses to address the node.
 * @property visible False for a node that is laid out but scrolled or clipped out of view: it can
 *   still be acted on (`BringIntoView` shows it), but it does not count as shown.
 */
data class TargetNode(
    val id: String,
    val text: String?,
    val editableText: String?,
    val contentDescription: String?,
    val testTag: String?,
    val role: String?,
    val resourceId: String?,
    val enabled: Boolean,
    val selected: Boolean,
    val focused: Boolean,
    val toggleableState: String?,
    val visible: Boolean,
    val bounds: NodeRectangle?,
    val children: List<TargetNode>,
) {
    /** How the report names the node to a reader: its tag, else its role and text. */
    val label: String
        get() = buildString {
            append(role ?: "node")
            append(" #").append(id)
            testTag?.let { append(" [tag=").append(it).append(']') }
            text?.let { append(" \"").append(it.take(40)).append('"') }
            contentDescription?.let { append(" (").append(it.take(40)).append(')') }
        }
}

data class NodeRectangle(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}
