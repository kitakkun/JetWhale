package com.kitakkun.jetwhale.plugins.customviews.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import com.kitakkun.jetwhale.plugins.customviews.protocol.EventTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.RequestTopic
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

@OptIn(ExperimentalJetWhaleApi::class)
internal class ListTopicsCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.listTopics"
    override val description =
        "Lists what the connected app offers to Custom Views: the requests it answers (a view reads them as data sources with {\"request\": topic} and sends them with {\"send\": topic}), the events it receives (sent with {\"send\": topic}), and the events it sends (read with {\"event\": topic}), each with its description and, when declared with types, the JSON Schema of its payload and reply. Also lists event topics the app sent without declaring, and how many payloads of each were dropped or evicted. Start here before writing a view with putView."

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val catalog = browser.catalog ?: browser.loadCatalog().let { browser.catalog } ?: throw JetWhaleMcpArgumentException("the app's topics have not loaded")
        return JetWhaleMcpResult.json(
            buildJsonObject {
                put("namespace", catalog.namespace)
                putJsonArray("requests") { catalog.requestTopics.forEach { add(it.toJson()) } }
                putJsonArray("receivedEvents") { catalog.receivedEventTopics.forEach { add(it.toJson(browser)) } }
                putJsonArray("sentEvents") { catalog.sentEventTopics.forEach { add(it.toJson(browser)) } }
                putJsonArray("undeclaredEvents") { browser.undeclaredTopics.forEach(::add) }
                if (browser.keptTopics.refusedPayloadCount > 0) put("refusedUndeclaredPayloads", browser.keptTopics.refusedPayloadCount)
            },
        )
    }
}

private fun RequestTopic.toJson(): JsonObject = buildJsonObject {
    put("topic", topic)
    description?.let { put("description", it) }
    put("destructive", destructive)
    payloadSchema?.let { put("payloadSchema", it) }
    replySchema?.let { put("replySchema", it) }
}

private fun EventTopic.toJson(browser: CustomViewsBrowser): JsonObject = buildJsonObject {
    put("topic", topic)
    description?.let { put("description", it) }
    payloadSchema?.let { put("payloadSchema", it) }
    browser.keptTopics[topic]?.let { kept ->
        put("hasLatestValue", kept.latest != null)
        if (kept.droppedPayloadCount > 0) put("droppedPayloads", kept.droppedPayloadCount)
        if (kept.evictedPayloadCount > 0) put("evictedPayloads", kept.evictedPayloadCount)
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class SendMessageCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.sendMessage"
    override val description =
        "Sends a request or an event to the app, as a view's button would, and returns the request's reply; a reply the app marks as an error comes back as a failed call. Use it to try a topic before binding a view to it. A request the app marks destructive is refused unless confirmDestructive is true."

    private val topic by string("A request the app answers or an event it receives, as listTopics reports them.")
    private val payload by jsonObjectOrNull("The payload, when it is a JSON object; {} when omitted.")
    private val payloadJson by stringOrNull("The payload as JSON text, for a payload that is not an object, such as \"debug\" or 42.")
    private val confirmDestructive by booleanOrNull("Must be true to send a request listTopics marks destructive; it changes or discards something that cannot be restored.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val topicName = arguments[topic]
        val payloadValue = arguments[payloadJson]?.let { json ->
            try {
                Json.parseToJsonElement(json)
            } catch (e: SerializationException) {
                throw JetWhaleMcpArgumentException("payloadJson is not JSON: ${e.message}")
            }
        } ?: arguments[payload] ?: JsonObject(emptyMap())
        val destructive = browser.catalog?.requestTopics?.firstOrNull { it.topic == topicName }?.destructive == true
        if (destructive && arguments[confirmDestructive] != true) {
            throw JetWhaleMcpArgumentException("'$topicName' is destructive; call again with confirmDestructive: true if sending it is intended")
        }
        val reply = try {
            browser.send(topicName, payloadValue, confirmedDestructive = arguments[confirmDestructive] == true)
        } catch (e: JetWhaleMessagingException) {
            throw JetWhaleMcpArgumentException("the app did not answer: ${e.message}")
        }
        reply?.error?.let { error -> return JetWhaleMcpResult.error("the app answered '$topicName' with an error: $error") }
        return JetWhaleMcpResult.json(
            buildJsonObject {
                if (reply == null) put("sent", true) else put("reply", reply.payload ?: JsonNull)
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class ReadStateCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.readState"
    override val description =
        "Reads what the host holds, as a view sees it. With view: the view's data sources (each loading, loaded with its value, waiting for its first event, or failed), its local values, and the problems found while showing it; this opens the view if it is not open, which sends its requests. With topic: the latest payload of an event topic the app sends, its kept history, and how many payloads were dropped or evicted. Give exactly one of the two."

    private val view by stringOrNull("A saved view's id.")
    private val topic by stringOrNull("An event topic the app sends.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val viewId = arguments[view]
        val topicName = arguments[topic]
        if ((viewId == null) == (topicName == null)) throw JetWhaleMcpArgumentException("give exactly one of view and topic")
        if (topicName != null) {
            val kept = browser.keptTopics[topicName] ?: throw JetWhaleMcpArgumentException("nothing is kept for '$topicName'; the app has sent no payload on it in this session")
            return JetWhaleMcpResult.json(
                buildJsonObject {
                    put("topic", kept.topic)
                    put("declared", kept.declared)
                    put("latest", kept.latest ?: JsonNull)
                    if (kept.history.isNotEmpty()) put("history", JsonArray(kept.history))
                    put("droppedPayloads", kept.droppedPayloadCount)
                    put("evictedPayloads", kept.evictedPayloadCount)
                },
            )
        }
        val runtime = markingAiOperationOn(CustomViewsUiTarget.ViewPane) { browser.openViewRuntime(viewId.orEmpty()) }
            ?: throw JetWhaleMcpArgumentException("no view has the id '$viewId'; call listViews")
        runtime.awaitFirstLoad()
        return JetWhaleMcpResult.json(
            buildJsonObject {
                put("view", runtime.viewId)
                putJsonObject("data") {
                    (runtime.definition["data"] as? JsonObject).orEmpty().keys.forEach { name ->
                        putJsonObject(name) {
                            when (val value = runtime.dataValue(name)) {
                                is DataValue.Loading -> put("state", "loading")

                                is DataValue.Waiting -> put("state", "waiting for the first '${value.topic}' event")

                                is DataValue.Loaded -> {
                                    put("state", "loaded")
                                    put("value", value.value)
                                }

                                is DataValue.Failed -> {
                                    put("state", "failed")
                                    put("error", value.message)
                                }
                            }
                        }
                    }
                }
                put("local", JsonObject(runtime.localValues))
                putJsonArray("problems") { runtime.problems.forEach { add(it.toJson()) } }
                putJsonArray("actionErrors") { runtime.actionErrors.forEach(::add) }
            },
        )
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
internal class ListComponentsCommand(private val browser: CustomViewsBrowser) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.listComponents"
    override val description =
        "Lists every component a view can use here, with its props as JSON Schema: the built-ins and the JSON-defined components saved for this app. A prop marked x-binding also takes a path, x-condition also takes a {\"not\"} or {\"equals\"} condition, x-action takes an action, x-component takes a component, and x-perItem is evaluated per item of a repeating component, where \$. is the item. Read the rules field for paths, conditions and actions before writing a view."

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult = JetWhaleMcpResult.json(
        buildJsonObject {
            put("rules", VIEW_RULES)
            putJsonArray("builtIn") {
                BUILT_IN_COMPONENTS.forEach { spec ->
                    addJsonObject {
                        put("name", spec.name)
                        put("description", spec.description)
                        spec.itemsPropName?.let { put("repeatsOver", it) }
                        put("fillsSpace", spec.fillsSpace)
                        put("props", spec.propsSchema())
                    }
                }
            }
            putJsonArray("jsonDefined") {
                browser.definitions.components.forEach { stored ->
                    val spec = jsonComponentSpec(stored.definition)
                    addJsonObject {
                        put("name", spec.name)
                        put("description", spec.description)
                        put("origin", stored.origin.label)
                        put("props", spec.propsSchema())
                    }
                }
            }
            // Components other plugins contribute go here once the host has a registry for them; until
            // then the field stays, empty.
            putJsonArray("contributed") {}
        },
    )
}

private val VIEW_RULES = """
A view is {"id", "title"?, "data"?, "local"?, "root"}. data names what the view reads: {"request": topic, "payload"?: {…}, "refreshOn"?: [event topics]} sends a request when the view opens, again for each refreshOn event, and again when a ${"$"}local value in its payload changes; {"event": topic} is the latest payload of an event the app sends; {"event": topic, "keep": n} is its last n payloads, oldest first. local declares the view's own values with their initial values; they are saved.
A prop is a literal or a path. A path starts with ${"$"}data.<name>, ${"$"}local.<name>, ${"$"}params.<name> (inside a JSON-defined component) or ${"$"}. (the current item, in per-item props), then selects with .field and [index]. No calls or templates. Write ${"$"}${"$"} for a literal ${"$"}.
visible and enabled take a condition, and no other prop does. A condition is true, false, a path, {"not": …} or {"equals": […]}. A path is false when its value is null, false, 0, "", [] or {}, or when it resolves to nothing, and true otherwise. {"not": condition} is true when the condition is false. {"equals": [a, b]} is true when a and b, each a path or a literal, resolve to equal JSON. A condition is false, even under not, while a path in it reads ${"$"}data that is loading or failed, or a side of its equals resolves to nothing. Conditions nest: {"not": {"equals": ["${"$"}local.selected.status", "PLACED"]}}. There are no other operators.
An action is {"send": topic, "payload"?: {…paths resolved when it runs}, "replyInto"?: local} or {"set": local, "value": literal or path}, or a list of them run in order. Inputs (TextField, Checkbox, Switch, Dropdown, SegmentedButtons) write to the ${"$"}local path in their value prop.
A JSON-defined component is {"component": Name, "description"?, "params"?: {name: {"type": string|number|boolean|object|array|any|action, "required"?: bool}}, "local"?, "root"}; it sees only its ${"$"}params and its own ${"$"}local.
""".trimIndent()
