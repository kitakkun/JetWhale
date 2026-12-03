package com.kitakkun.jetwhale.host.appqa.target

import com.kitakkun.jetwhale.host.appqa.scenario.PLATFORM_PREFIX
import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.HostSession
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private const val SEMANTICS_PLUGIN_ID = "com.kitakkun.jetwhale.semantics"
private const val MIRROR_PLUGIN_ID = "com.kitakkun.jetwhale.mirror"
private const val NETWORK_PLUGIN_ID = "com.kitakkun.jetwhale.network"

/**
 * An app connected to the host, driven through its plugins' MCP tools: Semantics for the UI tree and
 * node actions, Mirror for device gestures and video, Network for the request log. Evidence comes
 * from every plugin that provides it, through [EvidenceCollector], not from these three by name.
 *
 * @param deviceSerial The device's id in the Mirror plugin; without it, device gestures and video
 *   are unavailable and the steps that need them are refused.
 */
class AppScenarioTarget(
    private val debugSession: DebugSession,
    private val deviceSerial: String?,
    private val toolCaller: PluginToolCaller,
    private val evidenceCollector: EvidenceCollector,
    private val debugSessionRepository: DebugSessionRepository,
) : ScenarioTarget {
    private var mockConfigBeforeRun: JsonObject? = null
    private var mockConfigSnapshotTaken = false

    override suspend fun capabilities(): Set<String> = buildSet {
        debugSession.installedPlugins.forEach { add("plugin:${it.pluginId}") }
        if (deviceSerial != null) add("device")
        debugSession.appPlatform?.let { add("$PLATFORM_PREFIX$it") }
    }

    override suspend fun isDeviceListed(): Boolean? = deviceSerial?.let { listMirrorDevices()?.any { it.hasDeviceSerial(deviceSerial) } }

    override suspend fun isSessionConnected(): Boolean = debugSessionRepository.debugSessionsFlow.first().any { it.id == debugSession.id && it.isActive }

    override suspend fun describeEnvironment(): JsonObject = buildJsonObject {
        put("sessionId", debugSession.id)
        debugSession.appName?.let { put("appName", it) }
        debugSession.name?.let { put("sessionName", it) }
        debugSession.deviceName?.let { put("deviceName", it) }
        debugSession.deviceId?.let { put("deviceId", it) }
        put("plugins", JsonArray(debugSession.installedPlugins.map { JsonPrimitive("${it.pluginId}@${it.pluginVersion}") }))
        if (deviceSerial != null) {
            listMirrorDevices()?.firstOrNull { it.hasDeviceSerial(deviceSerial) }?.let { put("device", it) }
        }
    }

    /** Asks Mirror for its devices, which also refreshes the list its gestures look devices up in; null when Mirror does not answer. */
    private suspend fun listMirrorDevices(): List<JsonElement>? {
        val listDevicesOutput = (toolCaller.call(HostSession.ID, "$MIRROR_PLUGIN_ID.listDevices", JsonObject(emptyMap())) as? TargetResult.Done)?.output ?: return null
        return (listDevicesOutput as? JsonObject)?.get("devices") as? JsonArray
    }

    private fun JsonElement.hasDeviceSerial(serial: String): Boolean = (this as? JsonObject)?.get("deviceId")?.let { id -> (id as? JsonPrimitive)?.contentOrNull } == serial

    override suspend fun captureNodeTree(): NodeTreeCapture {
        val arguments = buildJsonObject {
            put("merged", true)
            put("includeInvisible", true)
        }
        return when (val result = toolCaller.call(debugSession.id, "$SEMANTICS_PLUGIN_ID.getNodeTree", arguments)) {
            is TargetResult.Refused -> NodeTreeCapture.Unavailable(result.message)

            is TargetResult.Done -> {
                val tree = result.output as? JsonObject ?: return NodeTreeCapture.Unavailable("the Semantics plugin answered something other than a tree")
                val roots = tree["roots"]?.jsonArray.orEmpty().mapNotNull { root ->
                    val rootObject = root as? JsonObject ?: return@mapNotNull null
                    val rootId = rootObject["rootId"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: return@mapNotNull null
                    (rootObject["node"] as? JsonObject)?.toTargetNode(rootId)
                }
                NodeTreeCapture.Captured(roots, tree)
            }
        }
    }

    override suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult {
        val (rootId, nodeId) = node.id.split('/', limit = 2)
        val arguments = buildJsonObject {
            put("rootId", rootId)
            put("nodeId", nodeId.toInt())
            put("action", action.actionName)
            action.text?.let { put("text", it) }
            action.index?.let { put("index", it) }
            action.scrollX?.let { put("scrollX", it) }
            action.scrollY?.let { put("scrollY", it) }
        }
        val result = toolCaller.call(debugSession.id, "$SEMANTICS_PLUGIN_ID.performNodeAction", arguments)
        val answer = (result as? TargetResult.Done)?.output as? JsonObject ?: return result
        return when (answer.flag("performed")) {
            false -> TargetResult.Refused(answer.text("message") ?: "the node declined ${action.actionName}")
            else -> result
        }
    }

    override suspend fun tap(x: Int, y: Int): TargetResult = callMirrorTool("tap") {
        put("x", x)
        put("y", y)
    }

    override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int?): TargetResult = callMirrorTool("swipe") {
        put("fromX", fromX)
        put("fromY", fromY)
        put("toX", toX)
        put("toY", toY)
        durationMillis?.let { put("durationMillis", it) }
    }

    override suspend fun typeText(text: String): TargetResult = callMirrorTool("inputText") { put("text", text) }

    override suspend fun pressButton(button: String): TargetResult = callMirrorTool("pressButton") { put("button", button) }

    override suspend fun callTool(tool: String, arguments: JsonObject): TargetResult {
        if (tool.startsWith("$NETWORK_PLUGIN_ID.") && tool != "$NETWORK_PLUGIN_ID.listTransactions" && tool != "$NETWORK_PLUGIN_ID.getTransaction") snapshotMockConfig()
        val sessionId = if (tool.startsWith("$MIRROR_PLUGIN_ID.")) HostSession.ID else debugSession.id
        return toolCaller.call(sessionId, tool, arguments)
    }

    override suspend fun markRequests(): RequestMark {
        val latest = listTransactions(buildJsonObject { put("limit", 1) })
        val afterId = (latest as? RequestLog.Observed)?.requests?.lastOrNull()?.id
        return RequestMark(afterId = afterId, sinceEpochMillis = System.currentTimeMillis())
    }

    override suspend fun requestsSince(mark: RequestMark): RequestLog {
        val arguments = buildJsonObject {
            if (mark.afterId != null) put("afterTxId", mark.afterId) else put("sinceTimestampMs", mark.sinceEpochMillis)
        }
        return listTransactions(arguments)
    }

    private suspend fun listTransactions(arguments: JsonObject): RequestLog {
        val result = toolCaller.call(debugSession.id, "$NETWORK_PLUGIN_ID.listTransactions", arguments)
        val output = (result as? TargetResult.Done)?.output as? JsonObject
            ?: return RequestLog.Unavailable((result as? TargetResult.Refused)?.message ?: "the Network plugin did not answer")
        val requests = output["transactions"]?.jsonArray.orEmpty().mapNotNull { element ->
            val transaction = element as? JsonObject ?: return@mapNotNull null
            ObservedRequest(
                id = transaction.text("txId") ?: return@mapNotNull null,
                method = transaction.text("method").orEmpty(),
                url = transaction.text("url").orEmpty(),
                status = (transaction["statusCode"] as? JsonPrimitive)?.intOrNull,
                failed = (transaction["failed"] as? JsonPrimitive)?.booleanOrNull == true,
                epochMillis = (transaction["timestampMs"] as? JsonPrimitive)?.longOrNull ?: 0L,
            )
        }
        return RequestLog.Observed(requests)
    }

    override suspend fun startVideo(): TargetResult = callMirrorTool("startRecording") {}

    override suspend fun stopVideo(destination: Path): Path? {
        val result = callMirrorTool("stopRecording") {} as? TargetResult.Done ?: return null
        val path = ((result.output as? JsonObject)?.get("results") as? JsonArray)
            ?.firstNotNullOfOrNull { ((it as? JsonObject)?.get("path") as? JsonPrimitive)?.contentOrNull }
            ?: ((result.output as? JsonObject)?.get("path") as? JsonPrimitive)?.contentOrNull
            ?: return null
        Files.createDirectories(destination.parent)
        return Files.copy(Path.of(path), destination, StandardCopyOption.REPLACE_EXISTING)
    }

    override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = evidenceCollector.collect(
        sessionIds = listOf(debugSession.id, HostSession.ID),
        deviceIds = listOfNotNull(deviceSerial),
        fromEpochMillis = fromEpochMillis,
        toEpochMillis = toEpochMillis,
        outputDirectory = outputDirectory,
    )

    override suspend fun restoreHostState(): List<String> {
        if (!mockConfigSnapshotTaken) return emptyList()
        val before = mockConfigBeforeRun ?: return listOf("Network mock rules changed, but they could not be read before the run, so they were left as they are")
        val rules = before["rules"] ?: JsonArray(emptyList())
        val enabled = (before["enabled"] as? JsonPrimitive)?.booleanOrNull ?: false
        val rulesRestored = toolCaller.call(debugSession.id, "$NETWORK_PLUGIN_ID.setMockRules", buildJsonObject { put("rules", rules) }) is TargetResult.Done
        val enabledRestored = toolCaller.call(debugSession.id, "$NETWORK_PLUGIN_ID.setMockingEnabled", buildJsonObject { put("enabled", enabled) }) is TargetResult.Done
        return listOf(
            if (rulesRestored && enabledRestored) {
                "Network mock rules and mocking switch: changed by the run, restored to their state before it"
            } else {
                "Network mock rules and mocking switch: changed by the run; restoring them failed"
            },
        )
    }

    private suspend fun snapshotMockConfig() {
        if (mockConfigSnapshotTaken) return
        mockConfigSnapshotTaken = true
        mockConfigBeforeRun = (toolCaller.call(debugSession.id, "$NETWORK_PLUGIN_ID.getMockConfig", JsonObject(emptyMap())) as? TargetResult.Done)?.output as? JsonObject
    }

    private suspend fun callMirrorTool(unprefixedToolName: String, arguments: JsonObjectBuilder.() -> Unit): TargetResult {
        val deviceSerial = deviceSerial ?: return TargetResult.Refused("the actor names no device ('deviceSerial'), so the Mirror plugin has nothing to $unprefixedToolName on")
        return toolCaller.call(
            HostSession.ID,
            "$MIRROR_PLUGIN_ID.$unprefixedToolName",
            buildJsonObject {
                put("deviceId", deviceSerial)
                arguments()
            },
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.toTargetNode(rootId: String): TargetNode {
    val bounds = this["bounds"] as? JsonObject
    return TargetNode(
        id = "$rootId/${text("id")}",
        text = text("text"),
        editableText = text("editableText"),
        contentDescription = text("contentDescription"),
        testTag = text("testTag") ?: text("accessibilityIdentifier"),
        role = text("role"),
        resourceId = text("resourceId"),
        enabled = flag("enabled") ?: true,
        selected = flag("selected") ?: false,
        focused = flag("focused") ?: false,
        toggleableState = text("toggleableState"),
        visible = flag("visible") ?: true,
        bounds = bounds?.let {
            NodeRectangle(
                left = (it["left"] as? JsonPrimitive)?.intOrNull ?: 0,
                top = (it["top"] as? JsonPrimitive)?.intOrNull ?: 0,
                right = (it["right"] as? JsonPrimitive)?.intOrNull ?: 0,
                bottom = (it["bottom"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        },
        children = (this["children"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.toTargetNode(rootId) },
    )
}

private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

/** Parses a tool's text answer as JSON when it is JSON; an `{"error": …}` answer is a refusal. */
fun toolAnswerToResult(answerPayload: String?): TargetResult {
    if (answerPayload == null) return TargetResult.Refused("no such tool in this session")
    val json = runCatching { Json.parseToJsonElement(answerPayload) }.getOrNull()
    val error = ((json as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull
    return if (error != null) TargetResult.Refused(error) else TargetResult.Done(json ?: JsonPrimitive(answerPayload))
}
