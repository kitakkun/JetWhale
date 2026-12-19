package com.kitakkun.jetwhale.plugins.semantics.agent

import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import kotlin.math.roundToInt

/** The `<canvas>` one `ComposeViewport` draws its composition into. */
internal class ViewportCanvas(private val canvasElement: HTMLElement) {
    /**
     * Where the canvas is drawn now. Its scale is its drawn size over its laid-out one, which is the
     * composition's size: a scale transform on the canvas or any element around it changes the
     * first alone. A size has no direction, so a mirroring scale reads as an unmirrored one, and a
     * rotation or a skew leaves no such ratio: none of them is accounted for.
     */
    fun measurePlacement(): CanvasPlacement {
        val canvasRect = canvasElement.getBoundingClientRect()
        return CanvasPlacement(
            left = canvasRect.left.toFloat(),
            top = canvasRect.top.toFloat(),
            scaleX = canvasElement.renderedScaleX(canvasRect).toFloat(),
            scaleY = canvasElement.renderedScaleY(canvasRect).toFloat(),
            clipBounds = canvasElement.clipBounds(),
        )
    }

    /**
     * Dispatches to the canvas the event [createEvent] builds for the point ([xInComposition],
     * [yInComposition]), in the browser viewport's coordinates as of now, so the event lands at the
     * same point in the composition however the page has scrolled or scaled since an earlier one.
     * Compose maps an event's coordinates back into the composition through the canvas's scale.
     */
    fun dispatchEventAt(xInComposition: Float, yInComposition: Float, createEvent: (clientX: Int, clientY: Int) -> Event) {
        val placement = measurePlacement()
        canvasElement.dispatchEvent(createEvent(placement.screenXOf(xInComposition).roundToInt(), placement.screenYOf(yInComposition).roundToInt()))
    }
}
