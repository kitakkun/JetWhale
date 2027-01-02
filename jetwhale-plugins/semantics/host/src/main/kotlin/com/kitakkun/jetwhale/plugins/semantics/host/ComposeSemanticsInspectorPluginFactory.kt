package com.kitakkun.jetwhale.plugins.semantics.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidence
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceProvider
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceRequest
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginFactory
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginUi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCapablePlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMessagingHostPlugin
import com.kitakkun.jetwhale.plugins.semantics.protocol.CaptureNodeTree
import com.kitakkun.jetwhale.plugins.semantics.protocol.GetViewAttributes
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeActionResult
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeCaptureOptions
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeSnapshot
import com.kitakkun.jetwhale.plugins.semantics.protocol.PerformNodeAction
import com.kitakkun.jetwhale.plugins.semantics.protocol.SetViewAttribute
import com.kitakkun.jetwhale.plugins.semantics.protocol.ViewAttributeResponse
import com.kitakkun.jetwhale.plugins.semantics.protocol.ViewAttributeResult
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import com.kitakkun.jetwhale.protocol.messaging.request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

// Instantiated by the host via the fully-qualified name declared in plugin-manifest.json.
@Suppress("UNUSED")
class ComposeSemanticsInspectorPluginFactory : JetWhaleHostPluginFactory {
    override fun createPlugin(): JetWhaleHostPlugin = ComposeSemanticsInspectorHostPlugin()
}

@OptIn(ExperimentalJetWhaleApi::class)
private class ComposeSemanticsInspectorHostPlugin :
    JetWhaleMessagingHostPlugin(),
    JetWhaleHostPluginUi,
    JetWhaleMcpCapablePlugin,
    JetWhaleEvidenceProvider {

    private var snapshot by mutableStateOf<NodeTreeSnapshot?>(null)
    private var capturing by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var actionStatus by mutableStateOf<String?>(null)

    private var roundTripMs by mutableStateOf<Long?>(null)

    private val captureLock = Mutex()

    private val viewAttributes by lazy {
        ViewAttributeStore(
            scope = pluginScope,
            read = ::loadViewAttributes,
            write = ::setViewAttribute,
        )
    }

    private suspend fun loadViewAttributes(request: GetViewAttributes): ViewAttributeResponse = messenger.request(request)

    private suspend fun setViewAttribute(request: SetViewAttribute): ViewAttributeResult = messenger.request(request)

    private val highlightController by lazy {
        NodeHighlightController(
            scope = pluginScope,
            send = { request -> messenger.request(request) },
        )
    }

    override fun onDispose() {
        highlightController.clearAsync()
    }

    @Composable
    override fun Content() {
        ComposeSemanticsInspectorScreenRoot(
            snapshot = snapshot,
            capturing = capturing,
            roundTripMs = roundTripMs,
            errorMessage = errorMessage,
            actionStatus = actionStatus,
            viewAttributes = viewAttributes.state,
            onCapture = { options ->
                try {
                    capture(options)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: JetWhaleMessagingException) {
                    errorMessage = "Capture failed: ${e.message}"
                } catch (e: Exception) {
                    errorMessage = "Capture failed unexpectedly: $e"
                }
            },
            onPerformAction = { request ->
                pluginScope.launch {
                    actionStatus = try {
                        val result = performAction(request)
                        delay(ACTION_SETTLE_MS)
                        capture(snapshot?.options ?: NodeTreeCaptureOptions())
                        when {
                            result.performed -> "${request.action} on #${request.nodeId}: done"
                            else -> "${request.action} on #${request.nodeId}: ${result.message ?: "not performed"}"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: JetWhaleMessagingException) {
                        "${request.action} on #${request.nodeId} failed: ${e.message}"
                    } catch (e: Exception) {
                        "${request.action} on #${request.nodeId} failed unexpectedly: $e"
                    }
                }
            },
            onSelectedNodeChange = { key ->
                when (val attributeKey = snapshot.viewAttributeNode(key)) {
                    null -> viewAttributes.clear()
                    else -> viewAttributes.select(rootId = attributeKey.rootId, nodeId = attributeKey.nodeId)
                }
            },
            onCommitViewAttribute = viewAttributes::commit,
            highlightStatus = highlightController.statusMessage,
            onHighlightTargetChange = highlightController::setTarget,
        )
    }

    private suspend fun capture(options: NodeTreeCaptureOptions): NodeTreeSnapshot = captureLock.withLock {
        capturing = true
        val startedAt = TimeSource.Monotonic.markNow()
        try {
            messenger.request(CaptureNodeTree(options)).also {
                snapshot = it
                roundTripMs = startedAt.elapsedNow().inWholeMilliseconds
                errorMessage = null
            }
        } finally {
            capturing = false
        }
    }

    private suspend fun performAction(request: PerformNodeAction): NodeActionResult = messenger.request(request)

    /** The UI tree as the step left it; a tree shows a state, so the time window is not used. */
    override suspend fun provideEvidence(request: JetWhaleEvidenceRequest): List<JetWhaleEvidence> {
        val tree = try {
            capture(NodeTreeCaptureOptions(merged = true, includeInvisible = false, maxDepth = null))
        } catch (_: JetWhaleMessagingException) {
            return emptyList()
        }
        return listOf(
            JetWhaleEvidence.Json(
                kind = "semantics-tree",
                title = "UI tree",
                description = "The app's merged UI node tree (Compose semantics, Android Views or iOS accessibility) when the step ended, with each node's text, tag, state and screen bounds.",
                json = tree.toMcpJson(),
            ),
        )
    }

    override val mcpCommands: List<JetWhaleMcpCommand> by lazy {
        listOf(
            GetNodeTreeCommand(capture = ::capture),
            FindNodesCommand(capture = ::capture),
            NodeAtCommand(capture = ::capture),
            PerformNodeActionCommand(
                lastSnapshot = { snapshot },
                capture = ::capture,
                perform = ::performAction,
            ),
            GetViewAttributesCommand(getAttributes = viewAttributes::readAttributes),
            SetViewAttributeCommand(
                getAttributes = viewAttributes::readAttributes,
                setAttribute = viewAttributes::writeAttribute,
            ),
        )
    }
}

/** Comfortably more than one frame at 60 Hz, and still below what a user notices. */
private const val ACTION_SETTLE_MS = 50L
