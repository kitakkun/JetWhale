package com.kitakkun.jetwhale.plugins.semantics.agent

import androidx.annotation.VisibleForTesting
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeBounds
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.time.Duration

/**
 * The box the host draws over one node of a viewport, as an element over the canvas.
 *
 * It goes next to the canvas in the viewport's shadow root, positioned from the composition's
 * origin, so the bounds a capture reports place it as they are and it scrolls with the canvas. In
 * the shadow root it stays out of the document the app's own code walks, and it is not part of the
 * accessibility DOM, so a capture never reports it.
 *
 * The invariant it holds is that a box on screen is in the right place. Compose moves a node by
 * rewriting the accessibility DOM, so the box is placed again on every rewrite, and taken down once
 * none of its node can be seen.
 */
internal class NodeHighlightOverlay(private val accessibilityDom: AccessibilityDom) {
    private var box: HTMLElement? = null
    private var resolvePosition: (() -> HighlightedNodePosition)? = null
    private var watch: AutoCloseable? = null
    private var expiryTimeoutId: Int? = null

    /**
     * Draws the box over the node [resolvePosition] reports, replacing whatever was showing, and
     * schedules it to clear itself after [ttl]. Returns where the node is: the box stays up only when
     * some of it can be seen.
     */
    @OptIn(ExperimentalWasmJsInterop::class)
    fun show(ttl: Duration, resolvePosition: () -> HighlightedNodePosition): HighlightedNodePosition {
        if (box == null) {
            val created = document.createElement("div") as HTMLElement
            created.style.cssText = BOX_STYLE
            accessibilityDom.canvasContainer?.appendChild(created)
            watch = accessibilityDom.watchChanges(::moveToCurrentPosition)
            box = created
        }
        this.resolvePosition = resolvePosition

        expiryTimeoutId?.let(window::clearTimeout)
        expiryTimeoutId = window.setTimeout(
            {
                clear()
                null
            },
            ttl.inWholeMilliseconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        )
        return resolvePosition().also(::moveBoxTo)
    }

    /** Takes the box down and stops following the DOM. Doing this with nothing showing is a no-op. */
    fun clear() {
        expiryTimeoutId?.let(window::clearTimeout)
        expiryTimeoutId = null
        watch?.close()
        watch = null
        box?.remove()
        box = null
        resolvePosition = null
    }

    private fun moveToCurrentPosition() {
        resolvePosition?.invoke()?.let(::moveBoxTo)
    }

    /** Puts the box over the node at [position], or takes it down when none of the node can be seen. */
    private fun moveBoxTo(position: HighlightedNodePosition) {
        val bounds = (position as? HighlightedNodePosition.InSight)?.boundsInComposition
        val shownBox = box
        if (bounds == null || shownBox == null) {
            clear()
            return
        }
        shownBox.style.left = "${bounds.left}px"
        shownBox.style.top = "${bounds.top}px"
        shownBox.style.width = "${bounds.width}px"
        shownBox.style.height = "${bounds.height}px"
    }
}

/** Where the node a [NodeHighlightOverlay] points at is now. */
internal sealed class HighlightedNodePosition {
    /** The node has left the accessibility DOM. */
    internal data object Gone : HighlightedNodePosition()

    /** The node is in the accessibility DOM, but none of it can be seen on screen. */
    internal data object OutOfSight : HighlightedNodePosition()

    /** Some of the node can be seen; the box covers the whole of [boundsInComposition], which the page clips as it clips the canvas. */
    internal data class InSight(val boundsInComposition: NodeBounds) : HighlightedNodePosition()
}

/** The largest z-index CSS takes. */
@VisibleForTesting
internal const val HIGHLIGHT_BOX_Z_INDEX: String = "2147483647"

/**
 * The magenta the Android agent draws with, which reads against the greys, blues and whites of
 * ordinary app chrome. Positioned against the canvas's container, whose origin is the composition's,
 * and above the HTML elements Compose lays over the canvas.
 */
private const val BOX_STYLE: String = "position: absolute; box-sizing: border-box; pointer-events: none; z-index: $HIGHLIGHT_BOX_Z_INDEX; " +
    "border: 2px solid rgb(255, 61, 113); background: rgba(255, 61, 113, 0.25);"
