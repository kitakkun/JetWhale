package com.kitakkun.jetwhale.plugins.semantics.agent

import com.kitakkun.jetwhale.plugins.semantics.protocol.ComposeRoot
import com.kitakkun.jetwhale.plugins.semantics.protocol.HighlightResult
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeAction
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeActionResult
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeCaptureOptions
import com.kitakkun.jetwhale.plugins.semantics.protocol.PerformNodeAction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.w3c.dom.HTMLElement
import kotlin.time.Duration

/**
 * Reads one `ComposeViewport` as a single root, through the [AccessibilityDom] Compose keeps for it.
 *
 * The tree is the merged semantics tree, the only one Compose writes into the page, so
 * [NodeTreeCaptureOptions.merged] has no effect. Bounds are CSS pixels, the unit every browser tool
 * takes, and the root's density is `1`: a CSS pixel is what Compose for Web calls a dp. A node's
 * bounds are in the composition's own pixels, and its bounds on screen are where the page draws it
 * in the browser's viewport, so a scale transform on the viewport or around it changes the second
 * alone; [CanvasPlacement] converts between the two.
 *
 * The HTML elements the app embeds with `HtmlElementView` follow the Compose content as the root
 * node's last children, read from [htmlInteropContainer] when the viewport has one.
 *
 * Everything runs on the page's one thread, so no call hops anywhere.
 */
internal class ComposeViewportNodeSource(
    override val sourceId: String,
    private val label: String,
    private val viewportCanvas: ViewportCanvas,
    accessibilityRoot: HTMLElement,
    private val htmlInteropContainer: HtmlInteropContainer?,
) : RegistryAwareNodeSource,
    NodeHighlightSource {
    private val accessibilityDom = AccessibilityDom(accessibilityRoot)
    private val elementIds = AccessibilityElementIds(accessibilityDom)
    private val changeWatcher = AccessibilityDomChangeWatcher(accessibilityDom)
    private val highlightOverlay = NodeHighlightOverlay(accessibilityDom, htmlInteropContainer)
    private val canvasPointerInput = CanvasPointerInput(viewportCanvas, accessibilityDom, changeWatcher)
    private val fieldTextInput = FieldTextInput(viewportCanvas, accessibilityDom, changeWatcher)
    private val actionMutex = Mutex()
    private var unregistered = false

    override fun onUnregistered() {
        unregistered = true
        changeWatcher.close()
        highlightOverlay.clear()
    }

    override suspend fun capture(options: NodeTreeCaptureOptions): ComposeRoot? {
        if (!accessibilityDom.isConnected) return null
        changeWatcher.awaitSettled()
        if (!accessibilityDom.isConnected) return null

        elementIds.releaseElementsRemovedFromDom()
        val canvasPlacement = viewportCanvas.measurePlacement()
        val capture = AccessibilityDomCapture(
            options = options,
            accessibilityDom = accessibilityDom,
            elementIds = elementIds,
            canvasPlacement = canvasPlacement,
        )
        val rootNode = accessibilityDom.semanticsRootElement?.let { capture.composeNodeOf(it, depth = 0) }
        val embeddedHtmlNodes = htmlInteropContainer?.htmlNodes(options = options, depth = 1, canvasPlacement = canvasPlacement).orEmpty()
        return ComposeRoot(
            rootId = sourceId,
            label = label,
            density = 1f,
            windowOffsetX = canvasPlacement.left,
            windowOffsetY = canvasPlacement.top,
            node = rootNode?.copy(children = rootNode.children + embeddedHtmlNodes),
        )
    }

    /**
     * Runs one action at a time: the viewport has one mouse and one focused field, and an action
     * holds them across suspensions, as a long click holds the button down.
     */
    override suspend fun performAction(request: PerformNodeAction): NodeActionResult = actionMutex.withLock {
        if (request.nodeId < 0 && htmlInteropContainer != null) {
            if (!accessibilityDom.isConnected) return NodeActionResult(performed = false, message = VIEWPORT_GONE)
            val result = htmlInteropContainer.performAction(request)
            if (result.performed) changeWatcher.expectChangeFromAction()
            return result
        }
        // A node keeps its old place in the DOM until Compose writes it again, and until an earlier
        // scroll ends Compose hands every wheel event to the scrollable it moved.
        if (request.action in ACTIONS_AIMED_BY_NODE_BOUNDS) changeWatcher.awaitSettled()
        if (!accessibilityDom.isConnected) return NodeActionResult(performed = false, message = VIEWPORT_GONE)
        val element = elementIds.elementOf(request.nodeId)
            ?: return NodeActionResult(
                performed = false,
                message = "unknown nodeId: ${request.nodeId} (the node may have left this viewport; capture the tree again)",
            )
        when (request.action) {
            NodeAction.Click -> {
                val roleHidingClick = element.roleHidingClick
                if (!element.isClickableNode && roleHidingClick == null) return NodeActionResult.notSupported("the node is not clickable")
                changeWatcher.expectChangeFromAction()
                accessibilityDom.dispatchNonBubblingClick(element)
                NodeActionResult(
                    performed = true,
                    message = roleHidingClick?.let { "the page marks this node `$it`, which hides whether it takes a click: the click was sent, and does nothing if the node has no OnClick" },
                )
            }

            NodeAction.LongClick -> canvasPointerInput.longClick(element)

            NodeAction.ScrollBy -> canvasPointerInput.turnWheelAt(element, scrollX = request.scrollX, scrollY = request.scrollY)

            NodeAction.SetText -> request.text?.let { fieldTextInput.replaceText(element, it) } ?: NodeActionResult.missingArgument(NodeAction.SetText, "text")

            NodeAction.InsertText -> request.text?.let { fieldTextInput.insertTextAtCursor(element, it) } ?: NodeActionResult.missingArgument(NodeAction.InsertText, "text")

            NodeAction.BringIntoView -> NodeActionResult.notSupported(
                "BringIntoView is not available on the web: the page gives a node's bounds only as far as they show, which does not tell how far its containers " +
                    "would have to scroll. Scroll a container with ScrollBy and capture again",
            )

            NodeAction.ImeAction,
            NodeAction.ScrollToIndex,
            NodeAction.RequestFocus,
            NodeAction.Dismiss,
            NodeAction.Expand,
            NodeAction.Collapse,
            -> NodeActionResult.notSupported("${request.action} is not available on the web: the page carries a node's click alone, and no input event stands in for this action")
        }
    }

    override suspend fun highlight(nodeId: Int?, ttl: Duration): HighlightResult {
        if (nodeId == null || unregistered || !accessibilityDom.isConnected) {
            highlightOverlay.clear()
            return HighlightResult(shown = false, message = VIEWPORT_GONE.takeIf { nodeId != null })
        }
        return when (highlightOverlay.show(ttl = ttl, resolvePosition = { highlightedNodePositionOf(nodeId) })) {
            is HighlightedNodePosition.Visible -> HighlightResult(shown = true)

            is HighlightedNodePosition.Gone -> HighlightResult(
                shown = false,
                message = "node $nodeId is not in this viewport right now (it may have left the composition, or not have been captured yet)",
                retryLater = true,
            )

            is HighlightedNodePosition.Invisible -> HighlightResult(
                shown = false,
                message = "node $nodeId cannot be seen right now (it has no area, or is scrolled out of the browser's viewport, clipped away by an element around the canvas, or hidden by CSS)",
                retryLater = true,
            )
        }
    }

    /** Where node [nodeId] is now, visible exactly when a capture would report it visible. */
    private fun highlightedNodePositionOf(nodeId: Int): HighlightedNodePosition {
        val canvasPlacement = viewportCanvas.measurePlacement()
        if (nodeId < 0 && htmlInteropContainer != null) {
            val visibleBounds = htmlInteropContainer.visibleBoundsOf(nodeId, canvasPlacement) ?: return HighlightedNodePosition.Gone
            return if (visibleBounds.isEmpty) HighlightedNodePosition.Invisible else HighlightedNodePosition.Visible(visibleBounds)
        }
        val bounds = elementIds.elementOf(nodeId)?.let { accessibilityDom.boundsOf(it, canvasPlacement) } ?: return HighlightedNodePosition.Gone
        return if (canvasPlacement.boundsInScreenOf(bounds).isEmpty) HighlightedNodePosition.Invisible else HighlightedNodePosition.Visible(bounds)
    }
}

/**
 * The actions that find their target by where the DOM places the node: a pointer lands at its
 * center, and text goes to the input Compose places over it.
 */
private val ACTIONS_AIMED_BY_NODE_BOUNDS: Set<NodeAction> = setOf(NodeAction.LongClick, NodeAction.ScrollBy, NodeAction.SetText, NodeAction.InsertText)

private const val VIEWPORT_GONE: String = "the viewport is no longer in the page"
