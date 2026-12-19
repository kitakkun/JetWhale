package com.kitakkun.jetwhale.plugins.semantics.agent

import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeBounds

/**
 * Where a viewport's canvas is drawn in the browser's viewport, in CSS pixels: its corner at [left]
 * and [top], [scaleX] and [scaleY] browser-viewport pixels for each pixel of the composition, which
 * a scale transform on the viewport or an element around it sets, and [clipBounds], the part of the
 * browser's viewport it can be seen in. A node scrolled out of the browser's viewport or clipped by
 * an element around the canvas cannot be seen or touched.
 *
 * The composition's pixels are the ones Compose lays out in and positions an element over the canvas
 * in; the browser viewport's are the ones the page is drawn and pointed at in. Every length that
 * crosses between the two goes through here.
 */
internal data class CanvasPlacement(val left: Float, val top: Float, val scaleX: Float, val scaleY: Float, val clipBounds: NodeBounds) {
    /** [boundsInComposition] on screen: drawn where the canvas is and cut down to where it can be seen, so empty when none of it can. */
    fun boundsInScreenOf(boundsInComposition: NodeBounds): NodeBounds = NodeBounds(
        left = screenXOf(boundsInComposition.left),
        top = screenYOf(boundsInComposition.top),
        right = screenXOf(boundsInComposition.right),
        bottom = screenYOf(boundsInComposition.bottom),
    ).intersect(clipBounds)

    /**
     * [boundsInScreen], a rectangle in the browser's viewport, measured in the composition from its
     * origin. Empty while a scale collapses the canvas to no width or height, which leaves nothing
     * drawn to measure from.
     */
    fun boundsInCompositionOf(boundsInScreen: NodeBounds): NodeBounds {
        if (scaleX == 0f || scaleY == 0f) return NodeBounds(left = 0f, top = 0f, right = 0f, bottom = 0f)
        return NodeBounds(
            left = (boundsInScreen.left - left) / scaleX,
            top = (boundsInScreen.top - top) / scaleY,
            right = (boundsInScreen.right - left) / scaleX,
            bottom = (boundsInScreen.bottom - top) / scaleY,
        )
    }

    /** Where the composition's [xInComposition] is drawn in the browser's viewport. */
    fun screenXOf(xInComposition: Float): Float = left + xInComposition * scaleX

    /** Where the composition's [yInComposition] is drawn in the browser's viewport. */
    fun screenYOf(yInComposition: Float): Float = top + yInComposition * scaleY
}
