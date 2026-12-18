package com.kitakkun.jetwhale.plugins.semantics.agent

import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeActionResult
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeBounds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.WheelEvent
import org.w3c.dom.events.WheelEventInit
import org.w3c.dom.pointerevents.PointerEvent
import org.w3c.dom.pointerevents.PointerEventInit
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Pointer input for one viewport, synthesized on its canvas at a node's position: the route to the
 * actions the accessibility DOM has no listener for.
 *
 * Compose reads the canvas's `pointer*` and `wheel` events and finds what they hit from their offset
 * into the canvas, so an event dispatched to the canvas reaches the composition whatever the page
 * lays over it. The point is the center of the node's bounds, which Compose has clipped to the
 * node's ancestors. What takes the event is whatever Compose draws at that point: the node, a child
 * of it that handles the input itself, or a container around it that handles what the node does not.
 */
internal class CanvasPointerInput(
    private val canvas: HTMLElement,
    private val accessibilityDom: AccessibilityDom,
    private val changeWatcher: AccessibilityDomChangeWatcher,
) {
    /**
     * Turns the mouse wheel at the node's center by [scrollX] and [scrollY] CSS pixels, which
     * Compose for Web scrolls by as many dp, the same length. Each axis takes an event of its own,
     * because Compose reads a wheel event along its larger delta only.
     *
     * The horizontal turn waits for Compose to write the DOM after the vertical one, and goes to the
     * node's center as that write left it. Until the vertical scroll ends, Compose would hand the
     * horizontal turn to whatever it moved, and the vertical scroll may have moved the node itself,
     * as it does a row of a list.
     */
    suspend fun turnWheelAt(element: HTMLElement, scrollX: Float, scrollY: Float): NodeActionResult {
        if (scrollX == 0f && scrollY == 0f) return NodeActionResult(performed = false, message = "ScrollBy needs a scrollX or scrollY other than 0")
        val bounds = accessibilityDom.boundsOf(element)?.takeUnless(NodeBounds::isEmpty) ?: return NODE_WITHOUT_AREA
        if (scrollY != 0f) {
            changeWatcher.expectChangeFromAction()
            dispatchAtCenterOf(bounds) { clientX, clientY -> pixelWheelEvent(clientX, clientY, deltaX = 0.0, deltaY = scrollY.toDouble()) }
        }
        if (scrollX != 0f) {
            val boundsForHorizontalTurn = if (scrollY == 0f) {
                bounds
            } else {
                changeWatcher.awaitSettled()
                accessibilityDom.boundsOf(element)?.takeIf { accessibilityDom.contains(element) && !it.isEmpty }
                    ?: return NodeActionResult(performed = true, message = "the vertical turn took the node out of reach, so the wheel did not turn horizontally")
            }
            changeWatcher.expectChangeFromAction()
            dispatchAtCenterOf(boundsForHorizontalTurn) { clientX, clientY -> pixelWheelEvent(clientX, clientY, deltaX = scrollX.toDouble(), deltaY = 0.0) }
        }
        return NodeActionResult(
            performed = true,
            message = "the page does not say what scrolls: the wheel turned at this node's center and moved whatever scrolls there, the node or a container around it, if anything does",
        )
    }

    /**
     * Presses the primary mouse button at the node's center, holds it for [LONG_PRESS_HOLD], and
     * releases it. Once pressed, the hold and the release run to the end even if the caller is
     * cancelled: a release sent early is a click, a `pointercancel` leaves Compose for Web 1.11 taking
     * the next long press as a click as well, and a press never released makes Compose drop every
     * move of the real mouse, whose button is up. The next capture waits for a write after the
     * release, not the press: a node with `OnClick` alone takes the click only on the release, and a
     * write during the hold may show no more than the node being pressed.
     */
    suspend fun longClick(element: HTMLElement): NodeActionResult {
        val bounds = accessibilityDom.boundsOf(element)?.takeUnless(NodeBounds::isEmpty) ?: return NODE_WITHOUT_AREA
        dispatchAtCenterOf(bounds) { clientX, clientY -> primaryMousePointerEvent("pointerdown", clientX, clientY, buttons = 1) }
        withContext(NonCancellable) {
            delay(LONG_PRESS_HOLD)
            changeWatcher.expectChangeFromAction()
            dispatchAtCenterOf(bounds) { clientX, clientY -> primaryMousePointerEvent("pointerup", clientX, clientY, buttons = 0) }
        }
        return NodeActionResult(
            performed = true,
            message = "the page does not say whether this node takes a long click: a press was held at its center, which a node with only OnClick takes as a click",
        )
    }

    /**
     * Dispatches to the canvas the event [createEvent] builds for the center of [bounds], in the
     * browser viewport's coordinates as of now, so the event lands at the same point in the
     * composition however the page has scrolled since an earlier one.
     */
    private fun dispatchAtCenterOf(bounds: NodeBounds, createEvent: (clientX: Int, clientY: Int) -> Event) {
        val canvasRect = canvas.getBoundingClientRect()
        canvas.dispatchEvent(createEvent((canvasRect.left + bounds.centerX).roundToInt(), (canvasRect.top + bounds.centerY).roundToInt()))
    }
}

private val NODE_WITHOUT_AREA: NodeActionResult = NodeActionResult(
    performed = false,
    message = "the node has no area in its viewport to put a pointer on (it is invisible, unmeasured, or clipped away)",
)

/** Compose for Web takes a press for a long one after 500 ms; the rest is margin for the timers of a busy page. */
private val LONG_PRESS_HOLD: Duration = 750.milliseconds

private fun pixelWheelEvent(clientX: Int, clientY: Int, deltaX: Double, deltaY: Double): Event = WheelEvent(
    "wheel",
    WheelEventInit(deltaX = deltaX, deltaY = deltaY, deltaMode = WheelEvent.DOM_DELTA_PIXEL, clientX = clientX, clientY = clientY, cancelable = true),
)

/** A mouse's primary button: a touch pointer would switch the whole app to Compose's touch input mode. */
private fun primaryMousePointerEvent(type: String, clientX: Int, clientY: Int, buttons: Short): Event = PointerEvent(
    type,
    PointerEventInit(pointerId = 1, pointerType = "mouse", isPrimary = true, clientX = clientX, clientY = clientY, button = 0, buttons = buttons, cancelable = true),
)
