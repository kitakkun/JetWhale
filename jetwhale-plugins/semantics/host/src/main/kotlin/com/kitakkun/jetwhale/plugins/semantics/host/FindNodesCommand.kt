package com.kitakkun.jetwhale.plugins.semantics.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeCaptureOptions
import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeTreeSnapshot
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(ExperimentalJetWhaleApi::class)
internal class FindNodesCommand(
    private val capture: suspend (NodeTreeCaptureOptions) -> NodeTreeSnapshot,
) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.findNodes"
    override val description =
        "Captures the running app's UI node tree (see getNodeTree for what it holds per platform) and returns the nodes matching the given criteria as a flat " +
            "list: {\"nodes\": [...], \"totalMatches\", \"truncated\"}. Each entry carries its \"rootId\" and " +
            "\"id\", which together address the node in performNodeAction, \"actions\" with the action names performNodeAction accepts for it " +
            "(BringIntoView works on any node and is not listed), plus screen \"bounds\" in the node's \"unit\" (px, or pt on iOS) and a " +
            "\"tap\" point. Criteria are combined with AND; matching is case-insensitive and by substring " +
            "unless exact is set. Omit every criterion to list all interactive nodes on screen."

    private val text by stringOrNull("Match the node's text (or a text field's current content).")
    private val contentDescription by stringOrNull("Match the node's contentDescription.")
    private val testTag by stringOrNull(
        "Match the node's Modifier.testTag — the most reliable identifier when the app sets one. On iOS this matches accessibilityIdentifier, " +
            "where a Compose testTag and a SwiftUI .accessibilityIdentifier both land, and on an HTML element its id.",
    )
    private val resourceId by stringOrNull(
        "Match an Android View node's resource id — the entry name of its android:id, e.g. \"submit\" for @id/submit. Compared whole, not by substring.",
    )
    private val role by stringOrNull("Match the node's semantics role, e.g. Button, Checkbox, Tab, Image, or an HTML element's role attribute.")
    private val interactiveOnly by booleanOrNull(
        "Keep only nodes that expose an action, are editable, or scroll. Defaults to true when no other criterion is given, false otherwise.",
    )
    private val operableOnly by booleanOrNull(
        "Keep only nodes the user could operate right now: interactive, enabled, and reached by a gesture they accept — " +
            "not disabled, covered by another node or window, or clipped away. Off by default, so such a node still turns up, " +
            "marked \"operable\": false with \"enabled\", \"hittable\" and \"obscuredBy\" saying why.",
    )
    private val exact by booleanOrNull("Compare whole values instead of substrings. Defaults to false.")
    private val merged by booleanOrNull("Search the merged tree (default true). See getNodeTree.")
    private val includeInvisible by booleanOrNull("Include nodes that are not laid out or fully clipped away. Defaults to false.")
    private val limit by intOrNull("Maximum number of nodes to return, in tree order. Returns all matches if omitted.")
    private val format by serializableOrNull<NodeOutputFormat>(
        "\"json\" (default) returns the JSON described above. \"text\" returns one line per node for reading rather than parsing — " +
            "`- <role or class> #<id> root=<rootId> \"<text>\" key=value… [flags] actions=… tap=x,y`, without bounds — " +
            "followed by a `… N more matches` line when limit cut the list short.",
    )

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val limit = arguments[limit]
        if (limit != null && limit <= 0) throw JetWhaleMcpArgumentException("invalid limit: $limit (expected a positive integer)")

        val criteria = NodeQuery(
            text = arguments[text],
            contentDescription = arguments[contentDescription],
            testTag = arguments[testTag],
            resourceId = arguments[resourceId],
            role = arguments[role],
            operableOnly = arguments[operableOnly] ?: false,
            exact = arguments[exact] ?: false,
        )
        val query = criteria.copy(interactiveOnly = arguments[interactiveOnly] ?: criteria.isEmpty)

        val snapshot = try {
            markingAiOperationOn(SemanticsUiTarget.NodeTree) {
                capture(
                    NodeTreeCaptureOptions(
                        merged = arguments[merged] ?: true,
                        includeInvisible = arguments[includeInvisible] ?: false,
                        maxDepth = null,
                    ),
                )
            }
        } catch (e: JetWhaleMessagingException) {
            return appDidNotAnswerResult(e)
        }

        val matches = snapshot.roots.flatMap { root ->
            val nodes = root.node?.asSequence().orEmpty()
            nodes.filter { it.matches(query) }.map { root.rootId to it }.toList()
        }
        val page = if (limit == null) matches else matches.take(limit)

        if (arguments[format] == NodeOutputFormat.Text) {
            return JetWhaleMcpResult.text(
                buildList {
                    snapshot.warnings.forEach { add("! $it") }
                    if (matches.isEmpty()) add("no matches")
                    page.forEach { (rootId, node) -> add(node.toMcpTextLine(rootId = rootId)) }
                    if (page.size < matches.size) add("… ${matches.size - page.size} more matches")
                }.joinToString("\n"),
            )
        }

        return JetWhaleMcpResult.json(
            buildJsonObject {
                put("nodes", JsonArray(page.map { (rootId, node) -> node.toMcpJson(rootId = rootId, includeChildren = false) }))
                put("totalMatches", matches.size)
                put("truncated", page.size < matches.size)
                if (snapshot.warnings.isNotEmpty()) {
                    put("warnings", JsonArray(snapshot.warnings.map { JsonPrimitive(it) }))
                }
            },
        )
    }
}
