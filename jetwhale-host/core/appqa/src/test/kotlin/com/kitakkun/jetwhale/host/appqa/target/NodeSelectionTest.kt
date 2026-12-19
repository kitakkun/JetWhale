package com.kitakkun.jetwhale.host.appqa.target

import com.kitakkun.jetwhale.host.appqa.scenario.NodeSelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class NodeSelectionTest {
    private val roots = listOf(
        node(
            id = "r/0",
            children = listOf(
                node(id = "r/1", testTag = "row-1", children = listOf(node(id = "r/2", text = "Delete", role = "Button"))),
                node(id = "r/3", testTag = "row-2", children = listOf(node(id = "r/4", text = "Delete", role = "Button"))),
                node(id = "r/5", testTag = "title", text = "Orders"),
            ),
        ),
    )

    @Test
    fun `one match is picked`() {
        val selection = selectNode(roots, selector(testTag = "title"))

        assertEquals("r/5", assertIs<NodeSelection.Unique>(selection).node.id)
    }

    @Test
    fun `several matches are ambiguous with every candidate and its ancestors, never the first`() {
        val selection = assertIs<NodeSelection.Ambiguous>(selectNode(roots, selector(text = "Delete")))

        assertEquals(listOf("r/2", "r/4"), selection.candidates.map { it.node.id })
        assertEquals(listOf("r/0", "r/1"), selection.candidates.first().ancestors.map(TargetNode::id))
    }

    @Test
    fun `within narrows the search to one ancestor`() {
        val selection = selectNode(roots, selector(text = "Delete", within = selector(testTag = "row-2")))

        assertEquals("r/4", assertIs<NodeSelection.Unique>(selection).node.id)
    }

    @Test
    fun `nth picks a match only when it is written`() {
        val selection = selectNode(roots, selector(text = "Delete", nth = 1))

        assertEquals("r/4", assertIs<NodeSelection.Unique>(selection).node.id)
    }

    @Test
    fun `an ambiguous ancestor makes the whole selector ambiguous`() {
        assertIs<NodeSelection.Ambiguous>(selectNode(roots, selector(testTag = "title", within = selector(text = "Delete"))))
    }

    @Test
    fun `no match is not found`() {
        assertEquals(NodeSelection.NotFound, selectNode(roots, selector(testTag = "missing")))
    }

    private fun selector(testTag: String? = null, text: String? = null, within: NodeSelector? = null, nth: Int? = null) = NodeSelector(
        testTag = testTag,
        text = text,
        textContains = null,
        contentDescription = null,
        role = null,
        resourceId = null,
        within = within,
        nth = nth,
    )

    private fun node(id: String, testTag: String? = null, text: String? = null, role: String? = null, children: List<TargetNode> = emptyList()) = TargetNode(
        id = id,
        text = text,
        editableText = null,
        contentDescription = null,
        testTag = testTag,
        role = role,
        resourceId = null,
        enabled = true,
        selected = false,
        focused = false,
        toggleableState = null,
        visible = true,
        bounds = null,
        children = children,
    )
}
