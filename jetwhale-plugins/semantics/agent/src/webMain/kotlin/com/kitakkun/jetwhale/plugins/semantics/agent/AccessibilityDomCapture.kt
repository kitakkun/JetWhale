package com.kitakkun.jetwhale.plugins.semantics.agent

import com.kitakkun.jetwhale.plugins.semantics.protocol.ComposeNode
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeAction
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeCaptureOptions
import com.kitakkun.jetwhale.plugins.semantics.protocol.advertisedAs
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.Node
import org.w3c.dom.asList

/**
 * Converts one viewport's accessibility DOM into the transport model.
 *
 * Compose writes into each element only what a screen reader needs: the node's text as the
 * element's own text, its content description as `aria-label`, its test tag as `id`, an ARIA `role`,
 * `contenteditable` on an editable node, and its bounds. A click listener runs the node's `OnClick`.
 * That is the whole of what a capture can report. The page says nothing of a node's enabled,
 * focused, selected, toggled or scrollable state, or of any other action, so those read as their
 * defaults. A field lists `SetText` and `InsertTextAtCursor` besides its click, as an editable
 * Compose field does. The page does not say which fields are read-only or disabled, so those list
 * them too, and typing into one comes back not performed.
 *
 * @param canvasPlacement where the canvas is drawn now, which turns a node's bounds in the
 *   composition into its bounds on screen.
 */
internal class AccessibilityDomCapture(
    private val options: NodeTreeCaptureOptions,
    private val accessibilityDom: AccessibilityDom,
    private val elementIds: AccessibilityElementIds,
    private val canvasPlacement: CanvasPlacement,
) {
    /**
     * The node [element] stands for, with its subtree, or `null` when it is filtered out: it has no
     * area on screen and [NodeTreeCaptureOptions.includeInvisible] is off, or it sits past
     * [NodeTreeCaptureOptions.maxDepth]. An element kept only because a descendant survived stays
     * in the tree, as on every other platform.
     */
    fun composeNodeOf(element: HTMLElement, depth: Int): ComposeNode? {
        val id = elementIds.idOf(element)
        val maxDepth = options.maxDepth
        val children = if (maxDepth != null && depth >= maxDepth) {
            emptyList()
        } else {
            element.childSemanticsNodeElements().mapNotNull { composeNodeOf(it, depth + 1) }
        }

        val bounds = accessibilityDom.boundsOf(element, canvasPlacement) ?: return null
        val boundsInScreen = canvasPlacement.boundsInScreenOf(bounds)
        val visible = !boundsInScreen.isEmpty
        if (!options.keepsNode(isVisible = visible, hasKeptChildren = children.isNotEmpty())) return null

        return ComposeNode(
            id = id,
            role = composeRoleOf(element.getAttribute("role")),
            // Compose writes an editable node's content as the element's text, a password field's
            // in plain text and unmarked, so no field's content is read. A node that became editable
            // after Compose created its element carries only the `textbox` role, not `contenteditable`.
            text = if (element.isEditableNode || element.getAttribute("role") == "textbox") null else element.ownText(),
            contentDescription = element.getAttribute("aria-label")?.takeIf(String::isNotEmpty),
            testTag = element.id.takeIf(String::isNotEmpty),
            bounds = bounds,
            boundsInScreen = boundsInScreen,
            actions = listOfNotNull(
                NodeAction.Click.advertisedAs.takeIf { element.isClickableNode },
                NodeAction.SetText.advertisedAs.takeIf { element.isEditableNode },
                NodeAction.InsertText.advertisedAs.takeIf { element.isEditableNode },
            ),
            isClickable = element.isClickableNode,
            isEditable = element.isEditableNode,
            isVisible = visible,
            children = children,
        )
    }
}

/**
 * Whether a capture keeps a node: it is visible, the options keep invisible nodes, or a node below
 * it was kept, which leaves it in the tree so the descendant is not reparented.
 */
internal fun NodeTreeCaptureOptions.keepsNode(isVisible: Boolean, hasKeptChildren: Boolean): Boolean = isVisible || includeInvisible || hasKeptChildren

/**
 * Whether the page shows that Compose wired a click listener into this element. It does for every
 * node with `OnClick`, and marks such a node `button` unless its role says it is a field, a heading
 * or a collection. A field always takes a click, which focuses it; a heading or a collection may or
 * may not, which the page does not say: [roleHidingClick] names those.
 */
internal val HTMLElement.isClickableNode: Boolean
    get() = getAttribute("role") == "button" || isEditableNode

/**
 * The role Compose wrote on this element in place of `button`, if it has one: Compose marks a
 * heading `heading` and a collection `list` or `grid` whether or not the node has `OnClick`, so the
 * page does not say whether the element takes a click. `null` for every other role.
 */
internal val HTMLElement.roleHidingClick: String?
    get() = getAttribute("role")?.takeIf { it in setOf("heading", "list", "grid") }

internal val HTMLElement.isEditableNode: Boolean
    get() = getAttribute("contenteditable") == "true"

/** The child elements that are nodes; the others are the `<br>`s Compose writes into a text with line breaks. */
private fun HTMLElement.childSemanticsNodeElements(): List<HTMLElement> = children.asList().mapNotNull { child -> (child as? HTMLElement)?.takeIf { it.tagName == "DIV" } }

/**
 * The node's text: the element's own text nodes, without the child elements' text that
 * `textContent` would add, and with the `<br>`s Compose writes for line breaks read back as `\n`.
 */
private fun HTMLElement.ownText(): String? = buildString {
    childNodes.asList().forEach { child ->
        when {
            child.nodeType == Node.TEXT_NODE -> append(child.nodeValue.orEmpty())
            (child as? Element)?.tagName == "BR" -> append('\n')
        }
    }
}.takeIf(String::isNotEmpty)

/**
 * The Compose role behind an ARIA role, inverting the mapping Compose writes. `OnClick` outranks a
 * node's `Role` there, so `Button` stands for any clickable node, a toggleable `Checkbox` included,
 * and `checkbox`, `switch`, `radio` and `tab` mark a node that sets that role without a click. The
 * other roles Compose writes are its own, with no Compose role behind them.
 */
private fun composeRoleOf(ariaRole: String?): String? = when (ariaRole) {
    "button" -> "Button"
    "checkbox" -> "Checkbox"
    "switch" -> "Switch"
    "radio" -> "RadioButton"
    "tab" -> "Tab"
    "img" -> "Image"
    "menu" -> "DropdownList"
    else -> null
}
