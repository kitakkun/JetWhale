package com.kitakkun.jetwhale.plugins.semantics.agent

import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeBounds

/**
 * Where a viewport's canvas is in the browser's viewport, in CSS pixels: its corner at [left] and
 * [top], and [clipBounds], the part of the browser's viewport it can be seen in. A node scrolled out
 * of the browser's viewport or clipped by an element around the canvas cannot be seen or touched.
 */
internal data class CanvasPlacement(val left: Float, val top: Float, val clipBounds: NodeBounds) {
    /** [boundsInComposition] on screen: moved to where the canvas is and cut down to where it can be seen, so empty when none of it can. */
    fun boundsInScreenOf(boundsInComposition: NodeBounds): NodeBounds = NodeBounds(
        left = boundsInComposition.left + left,
        top = boundsInComposition.top + top,
        right = boundsInComposition.right + left,
        bottom = boundsInComposition.bottom + top,
    ).intersect(clipBounds)
}
