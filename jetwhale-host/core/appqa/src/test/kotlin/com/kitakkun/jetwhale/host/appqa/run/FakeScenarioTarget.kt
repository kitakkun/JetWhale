package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.NodeActionRequest
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.RequestLog
import com.kitakkun.jetwhale.host.appqa.target.RequestMark
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/** A target with an empty screen that accepts every device input; tests override what they need. */
open class FakeScenarioTarget : ScenarioTarget {
    override suspend fun capabilities(): Set<String> = emptySet()

    override suspend fun isSessionConnected(): Boolean = true

    override suspend fun isDeviceListed(): Boolean? = null

    override suspend fun describeEnvironment(): JsonObject = JsonObject(emptyMap())

    override suspend fun captureNodeTree(): NodeTreeCapture = NodeTreeCapture.Captured(roots = emptyList(), json = JsonArray(emptyList()))

    override suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult = TargetResult.Done(output = null)

    override suspend fun tap(x: Int, y: Int): TargetResult = TargetResult.Done(output = null)

    override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int?): TargetResult = TargetResult.Done(output = null)

    override suspend fun typeText(text: String): TargetResult = TargetResult.Done(output = null)

    override suspend fun pressButton(button: String): TargetResult = TargetResult.Done(output = null)

    override suspend fun callTool(tool: String, arguments: JsonObject): TargetResult = TargetResult.Refused("no such tool in this session")

    override suspend fun markRequests(): RequestMark = RequestMark(afterId = null, sinceEpochMillis = 0)

    override suspend fun requestsSince(mark: RequestMark): RequestLog = RequestLog.Observed(emptyList())

    override suspend fun startVideo(): TargetResult = TargetResult.Refused("no video")

    override suspend fun stopVideo(destination: Path): Path? = null

    override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = emptyList()

    override suspend fun restoreHostState(): List<String> = emptyList()
}

fun targetNode(id: String, testTag: String?): TargetNode = TargetNode(
    id = id,
    text = null,
    editableText = null,
    contentDescription = null,
    testTag = testTag,
    role = null,
    resourceId = null,
    enabled = true,
    selected = false,
    focused = false,
    toggleableState = null,
    visible = true,
    bounds = null,
    children = emptyList(),
)
