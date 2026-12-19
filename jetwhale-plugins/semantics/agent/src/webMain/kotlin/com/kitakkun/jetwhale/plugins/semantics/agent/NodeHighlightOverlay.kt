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
 * origin, so the bounds a capture reports place it as they are and it scrolls and scales with the
 * canvas. In the shadow root it stays out of the document the app's own code walks, and it is not
 * part of the accessibility DOM, so a capture never reports it.
 *
 * The invariant it holds is that a box on screen is in the right place. Compose moves a node by
 * rewriting the accessibility DOM, and an embedded HTML element moves with what changes or scrolls
 * in [htmlInteropContainer], so the box is placed again on each of those, and taken down once none
 * of its node can be seen.
 */
internal class NodeHighlightOverlay(
    private val accessibilityDom: AccessibilityDom,
    private val htmlInteropContainer: HtmlInteropContainer?,
) {
    private var box: HTMLElement? = null
    private var resolvePosition: (() -> HighlightedNodePosition)? = null
    private var watches: List<AutoCloseable> = emptyList()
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
            watches = listOfNotNull(
                accessibilityDom.watchChanges(::moveToCurrentPosition),
                htmlInteropContainer?.watchChangesAndScrolls(::moveToCurrentPosition),
            )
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
        watches.forEach(AutoCloseable::close)
        watches = emptyList()
        box?.remove()
        box = null
        resolvePosition = null
    }

    private fun moveToCurrentPosition() {
        resolvePosition?.invoke()?.let(::moveBoxTo)
    }

    /** Puts the box over the node at [position], or takes it down when none of the node can be seen. */
    private fun moveBoxTo(position: HighlightedNodePosition) {
        val bounds = (position as? HighlightedNodePosition.Visible)?.boundsInComposition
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
    /** The node has left the accessibility DOM, or the HTML element it stands for has left the page. */
    internal data object Gone : HighlightedNodePosition()

    /** The node is still in the page, but none of it can be seen on screen. */
    internal data object Invisible : HighlightedNodePosition()

    /**
     * Some of the node can be seen, and the box covers [boundsInComposition]. For a Compose node that
     * is the whole node, which the page clips as it clips the canvas; for an HTML element it is the
     * part that shows, since what clips an embedded element does not clip the box.
     */
    internal data class Visible(val boundsInComposition: NodeBounds) : HighlightedNodePosition()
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
