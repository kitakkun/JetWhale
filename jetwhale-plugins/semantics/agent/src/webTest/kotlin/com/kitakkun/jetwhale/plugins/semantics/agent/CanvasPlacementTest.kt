package com.kitakkun.jetwhale.plugins.semantics.agent

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.HtmlElementView
import androidx.compose.ui.window.ComposeViewport
import com.kitakkun.jetwhale.plugins.semantics.protocol.ComposeRoot
import com.kitakkun.jetwhale.plugins.semantics.protocol.HtmlNode
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeAction
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeActionResult
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeBounds
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeCaptureOptions
import com.kitakkun.jetwhale.plugins.semantics.protocol.PerformNodeAction
import kotlinx.browser.document
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.w3c.dom.HTMLElement
import org.w3c.dom.ShadowRoot
import org.w3c.dom.asList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A viewport inside a container a CSS transform scales from its corner: the composition keeps its
 * own pixels, and everything that reaches the page goes through the canvas's scale.
 */
class CanvasPlacementTest {
    private var scaledContainer: HTMLElement? = null
    private var probe: AutoCloseable? = null

    @AfterTest
    fun removeViewportAndProbe() {
        probe?.close()
        ComposeNodeSourceRegistry.clear()
        scaledContainer?.remove()
    }

    @Test
    fun `bounds stay in the composition while screen bounds are where the scaled page draws the node`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(2, 1.5)") {
            Column {
                Box(Modifier.size(20.dp))
                Box(Modifier.size(40.dp, 30.dp).testTag("second"))
            }
        }

        val root = captureOnceTaggedNodeWritten(testTag = "second")

        assertEquals(VIEWPORT_LEFT, root.windowOffsetX)
        assertEquals(VIEWPORT_TOP, root.windowOffsetY)
        val second = root.nodeWithTag("second")
        assertEquals(NodeBounds(left = 0f, top = 20f, right = 40f, bottom = 50f), second.bounds)
        assertEquals(NodeBounds(left = VIEWPORT_LEFT, top = VIEWPORT_TOP + 30f, right = VIEWPORT_LEFT + 80f, bottom = VIEWPORT_TOP + 75f), second.boundsInScreen)
    }

    @Test
    fun `a node of a viewport a scale collapses to no width is captured not visible with empty bounds`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(0, 1)") {
            Column {
                Box(Modifier.size(20.dp))
                Box(Modifier.size(40.dp, 30.dp).testTag("second"))
            }
        }
        captureOnceTaggedNodeWritten(testTag = "second")

        val second = viewportSource().capture(NodeTreeCaptureOptions(includeInvisible = true)).nodeWithTag("second")

        assertFalse(second.isVisible)
        assertTrue(second.bounds.isEmpty, "bounds ${second.bounds}")
        assertTrue(second.boundsInScreen.isEmpty, "screen bounds ${second.boundsInScreen}")
    }

    @Test
    fun `the highlight box covers a node where the scaled page draws it`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(2)") {
            Column {
                Box(Modifier.size(20.dp))
                Box(Modifier.size(40.dp, 30.dp).testTag("target"))
            }
        }
        val target = captureOnceTaggedNodeWritten(testTag = "target").nodeWithTag("target")

        val highlightResult = highlightSource().highlight(nodeId = target.id, ttl = 30.seconds)
        val boxRect = highlightBoxRect()
        highlightSource().highlight(nodeId = null, ttl = Duration.ZERO)

        assertTrue(highlightResult.shown, highlightResult.message)
        assertEquals(target.boundsInScreen, boxRect)
    }

    @Test
    fun `LongClick presses the node it names and not the one drawn where its unscaled center would be`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(2)") {
            var longClickedTag by remember { mutableStateOf("none") }
            Column {
                listOf("first", "second", "third").forEach { tag ->
                    BasicText(tag, Modifier.size(60.dp, 30.dp).testTag(tag).combinedClickable(onLongClick = { longClickedTag = tag }, onClick = {}))
                }
                BasicText("long=$longClickedTag", Modifier.testTag("long-clicked"))
            }
        }
        val second = captureOnceTaggedNodeWritten(testTag = "long-clicked").nodeWithTag("second")

        val result = performNodeAction(PerformNodeAction(rootId = viewportSource().sourceId, nodeId = second.id, action = NodeAction.LongClick))

        assertTrue(result.performed, result.message)
        assertEquals("long=second", viewportSource().capture(NodeTreeCaptureOptions()).nodeWithTag("long-clicked").text)
    }

    @Test
    fun `ScrollBy turns the wheel over the node it names and not the one drawn where its unscaled center would be`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(2)") {
            val scrollStates = List(3) { rememberScrollState() }
            Column {
                scrollStates.forEachIndexed { index, scrollState ->
                    Box(Modifier.size(100.dp, 30.dp).testTag("scroller-$index").verticalScroll(scrollState)) { Box(Modifier.size(100.dp, 400.dp)) }
                }
                BasicText("scrolled=${scrollStates.map { it.value > 0 }}", Modifier.testTag("scrolled"))
            }
        }
        val middle = captureOnceTaggedNodeWritten(testTag = "scrolled").nodeWithTag("scroller-1")

        val result = performNodeAction(PerformNodeAction(rootId = viewportSource().sourceId, nodeId = middle.id, action = NodeAction.ScrollBy, scrollX = 0f, scrollY = 40f))

        assertTrue(result.performed, result.message)
        assertEquals("scrolled=[false, true, false]", viewportSource().capture(NodeTreeCaptureOptions()).nodeWithTag("scrolled").text)
    }

    @Test
    fun `SetText finds the input Compose places over the field in the scaled page`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(2)") {
            val fieldState = rememberTextFieldState("")
            Column {
                Box(Modifier.size(20.dp))
                BasicTextField(fieldState, Modifier.size(100.dp, 40.dp).testTag("field"))
                BasicText("value=${fieldState.text}", Modifier.testTag("value"))
            }
        }
        val field = captureOnceTaggedNodeWritten(testTag = "value").nodeWithTag("field")

        val result = performNodeAction(PerformNodeAction(rootId = viewportSource().sourceId, nodeId = field.id, action = NodeAction.SetText, text = "new"))

        assertTrue(result.performed, result.message)
        assertEquals("value=new", viewportSource().capture(NodeTreeCaptureOptions()).nodeWithTag("value").text)
    }

    @Test
    fun `InsertText reaches an empty field whose caret sits on its left edge under a fractional scale`() = runTestInRealTime {
        renderScaledViewport(scaleTransform = "scale(0.7)") {
            val fieldState = rememberTextFieldState("")
            Column {
                Box(Modifier.size(17.dp, 7.dp))
                Row {
                    Box(Modifier.size(7.dp, 7.dp))
                    BasicTextField(fieldState, Modifier.size(100.dp, 40.dp).testTag("field"))
                }
                BasicText("value=${fieldState.text}", Modifier.testTag("value"))
            }
        }
        val field = captureOnceTaggedNodeWritten(testTag = "value").nodeWithTag("field")

        val result = performNodeAction(PerformNodeAction(rootId = viewportSource().sourceId, nodeId = field.id, action = NodeAction.InsertText, text = "new"))

        assertTrue(result.performed, result.message)
        assertEquals("value=new", viewportSource().capture(NodeTreeCaptureOptions()).nodeWithTag("value").text)
    }

    @Test
    fun `an embedded element Compose clips keeps its bounds in the composition and shows on screen as far as the scaled clip`() = runTestInRealTime {
        val banner = (document.createElement("div") as HTMLElement).apply { id = "banner" }
        renderScaledViewport(scaleTransform = "scale(2)") { ClippedEmbeddedElement(banner) }

        val node = captureOnceEmbeddedElementClipped(banner).htmlNodeWithElementId("banner")

        assertEquals(NodeBounds(left = 0f, top = 20f, right = 120f, bottom = 50f), node.bounds)
        assertEquals(NodeBounds(left = VIEWPORT_LEFT, top = VIEWPORT_TOP + 40f, right = VIEWPORT_LEFT + 240f, bottom = VIEWPORT_TOP + 60f), node.boundsInScreen)
    }

    @Test
    fun `the highlight box covers what Compose shows of an embedded element in the scaled page`() = runTestInRealTime {
        val banner = (document.createElement("div") as HTMLElement).apply { id = "banner" }
        renderScaledViewport(scaleTransform = "scale(2)") { ClippedEmbeddedElement(banner) }
        val node = captureOnceEmbeddedElementClipped(banner).htmlNodeWithElementId("banner")

        val highlightResult = highlightSource().highlight(nodeId = node.id, ttl = 30.seconds)
        val boxRect = highlightBoxRect()
        highlightSource().highlight(nodeId = null, ttl = Duration.ZERO)

        assertTrue(highlightResult.shown, highlightResult.message)
        assertEquals(node.boundsInScreen, boxRect)
    }

    private fun runTestInRealTime(block: suspend CoroutineScope.() -> Unit): TestResult = runTest(timeout = 30.seconds) {
        // runTest's virtual clock skips past the real-time waits for Compose to write its
        // accessibility DOM.
        withContext(Dispatchers.Default, block)
    }

    /**
     * Renders a 300 by 200 viewport, with the probe installed, inside a container at
     * ([VIEWPORT_LEFT], [VIEWPORT_TOP]) that [scaleTransform] scales from its corner.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderScaledViewport(scaleTransform: String, content: @Composable () -> Unit) {
        val container = document.createElement("div") as HTMLElement
        container.style.cssText = "position: absolute; left: ${VIEWPORT_LEFT}px; top: ${VIEWPORT_TOP}px; transform: $scaleTransform; transform-origin: 0 0;"
        val viewportContainer = document.createElement("div") as HTMLElement
        viewportContainer.style.cssText = "width: 300px; height: 200px;"
        container.appendChild(viewportContainer)
        requireNotNull(document.body).appendChild(container)
        scaledContainer = container
        probe = installJetWhaleSemanticsProbe()
        ComposeViewport(viewportContainer, configure = {}, content = content)
    }

    /** Captures the viewport once Compose has written the node tagged [testTag] into its accessibility DOM. */
    private suspend fun captureOnceTaggedNodeWritten(testTag: String): ComposeRoot {
        val shadowRoot = awaitShadowRoot()
        withTimeoutOrNull(STEP_TIMEOUT) { awaitCondition(shadowRoot) { shadowRoot.querySelector("#$testTag") != null } }
            ?: fail("Compose did not write the node tagged $testTag")
        return viewportSource().capture(NodeTreeCaptureOptions()) ?: fail("the viewport reported no root")
    }

    /**
     * Captures the viewport once Compose has written its accessibility DOM, shown the wrapper it keeps
     * [element] in, which it hides until it has positioned it, and written the wrapper's clip, which
     * may come in a later frame than the position.
     */
    private suspend fun captureOnceEmbeddedElementClipped(element: HTMLElement): ComposeRoot {
        val shadowRoot = awaitShadowRoot()
        withTimeoutOrNull(STEP_TIMEOUT) { awaitCondition(shadowRoot) { shadowRoot.querySelector("#cmp_a11y_root")?.firstElementChild != null } }
            ?: fail("Compose wrote no accessibility DOM")
        val container = scaledContainer ?: fail("no viewport is rendered")
        withTimeoutOrNull(STEP_TIMEOUT) {
            awaitCondition(container) {
                val wrapperStyle = (element.parentElement as? HTMLElement)?.style
                wrapperStyle?.visibility == "visible" && wrapperStyle.getPropertyValue("clip-path").startsWith("inset(")
            }
        } ?: fail("Compose did not place and clip the embedded element: ${(element.parentElement as? HTMLElement)?.style?.cssText}")
        return viewportSource().capture(NodeTreeCaptureOptions()) ?: fail("the viewport reported no root")
    }

    /** The viewport's shadow root, once `ComposeViewport` has built it after Skia loads. */
    private suspend fun awaitShadowRoot(): ShadowRoot {
        val container = scaledContainer ?: fail("no viewport is rendered")
        withTimeoutOrNull(STEP_TIMEOUT) { awaitCondition(container) { container.viewportShadowRoot() != null } }
            ?: fail("ComposeViewport built no shadow root")
        return container.viewportShadowRoot() ?: fail("the viewport has no shadow root")
    }

    private fun viewportSource(): ComposeNodeSource = ComposeNodeSourceRegistry.sources.single()

    private fun highlightSource(): NodeHighlightSource = viewportSource() as NodeHighlightSource

    private suspend fun performNodeAction(request: PerformNodeAction): NodeActionResult = viewportSource().performAction(request)

    /** Where the one highlight box over the viewport is drawn, told from Compose's own elements by the z-index it is drawn above everything with. */
    private fun highlightBoxRect(): NodeBounds {
        val box = scaledContainer?.viewportShadowRoot()
            ?.querySelectorAll("div")?.asList().orEmpty()
            .mapNotNull { it as? HTMLElement }
            .singleOrNull { it.style.zIndex == HIGHLIGHT_BOX_Z_INDEX }
            ?: fail("no highlight box is showing")
        val rect = box.getBoundingClientRect()
        return NodeBounds(left = rect.left.toFloat(), top = rect.top.toFloat(), right = rect.right.toFloat(), bottom = rect.bottom.toFloat())
    }
}

/** [element], 120 by 30, below a 20 tall box and clipped by Compose to its top 10. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ClippedEmbeddedElement(element: HTMLElement) {
    Column {
        Box(Modifier.size(20.dp))
        Box(Modifier.size(120.dp, 10.dp).clipToBounds()) {
            Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)) {
                HtmlElementView(factory = { element }, modifier = Modifier.size(120.dp, 30.dp))
            }
        }
    }
}

private val STEP_TIMEOUT: Duration = 20.seconds

private fun ComposeRoot?.htmlNodeWithElementId(elementId: String): HtmlNode = this?.allNodes().orEmpty().filterIsInstance<HtmlNode>().firstOrNull { it.elementId == elementId } ?: fail("no HTML node with id $elementId in $this")
