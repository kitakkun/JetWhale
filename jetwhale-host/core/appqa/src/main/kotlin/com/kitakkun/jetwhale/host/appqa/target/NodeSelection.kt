package com.kitakkun.jetwhale.host.appqa.target

import com.kitakkun.jetwhale.host.appqa.scenario.NodeSelector

/** The outcome of picking one node with a selector. */
sealed interface NodeSelection {
    data class Unique(val node: TargetNode) : NodeSelection

    data object NotFound : NodeSelection

    /** @property candidates Every match, with the path of ancestors that leads to it. */
    data class Ambiguous(val candidates: List<NodeCandidate>) : NodeSelection
}

data class NodeCandidate(val node: TargetNode, val ancestors: List<TargetNode>)

/**
 * Picks the one node [selector] names in [roots]. Several matches are never resolved by taking the
 * first: without an explicit `nth`, they are reported as ambiguous with every candidate.
 */
fun selectNode(roots: List<TargetNode>, selector: NodeSelector): NodeSelection {
    val scopes: List<NodeCandidate> = when (val within = selector.within) {
        null -> roots.map { NodeCandidate(it, emptyList()) }

        else -> when (val ancestorSelection = selectNode(roots, within)) {
            is NodeSelection.Unique -> listOf(NodeCandidate(ancestorSelection.node, emptyList()))
            is NodeSelection.NotFound -> return NodeSelection.NotFound
            is NodeSelection.Ambiguous -> return ancestorSelection
        }
    }
    val matches = scopes.flatMap { scope -> scope.node.matchingDescendants(selector, scope.ancestors) }
    val nth = selector.nth
    return when {
        nth != null -> matches.getOrNull(nth)?.let { NodeSelection.Unique(it.node) } ?: NodeSelection.NotFound
        matches.isEmpty() -> NodeSelection.NotFound
        matches.size == 1 -> NodeSelection.Unique(matches.single().node)
        else -> NodeSelection.Ambiguous(matches)
    }
}

private fun TargetNode.matchingDescendants(selector: NodeSelector, ancestors: List<TargetNode>): List<NodeCandidate> = buildList {
    if (matches(selector)) add(NodeCandidate(this@matchingDescendants, ancestors))
    val path = ancestors + this@matchingDescendants
    children.forEach { child -> addAll(child.matchingDescendants(selector, path)) }
}

private fun TargetNode.matches(selector: NodeSelector): Boolean = (selector.testTag == null || testTag == selector.testTag) &&
    (selector.text == null || text == selector.text) &&
    (selector.textContains == null || text?.contains(selector.textContains) == true) &&
    (selector.contentDescription == null || contentDescription == selector.contentDescription) &&
    (selector.role == null || role == selector.role) &&
    (selector.resourceId == null || resourceId == selector.resourceId)
