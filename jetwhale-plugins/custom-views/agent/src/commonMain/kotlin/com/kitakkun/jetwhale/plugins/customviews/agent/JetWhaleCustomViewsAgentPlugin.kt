package com.kitakkun.jetwhale.plugins.customviews.agent

import com.kitakkun.jetwhale.agent.sdk.JetWhaleAgentPlugin
import com.kitakkun.jetwhale.agent.sdk.messaging.sendOrQueue
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.annotations.InternalJetWhaleApi
import com.kitakkun.jetwhale.plugins.customviews.protocol.CUSTOM_VIEWS_PLUGIN_ID
import com.kitakkun.jetwhale.plugins.customviews.protocol.EventTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.ListTopics
import com.kitakkun.jetwhale.plugins.customviews.protocol.RequestTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicEvent
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicRequest
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicsChanged
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessageHandlers
import com.kitakkun.jetwhale.protocol.messaging.reply
import com.kitakkun.jetwhale.protocol.messaging.trySend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.serializer
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.jvm.JvmName

/**
 * Agent plugin that lets the app answer and send the JSON topics that Custom Views in the JetWhale
 * host shows, in views an AI agent writes over MCP.
 *
 * ```kotlin
 * val customViews = JetWhaleCustomViewsAgentPlugin(namespace = "com.example.shop")
 * customViews.onRequest<Unit, List<User>>(topic = "users/list", description = "Every user, newest first") { users.all() }
 * val usersChanged = customViews.declareEvent<UsersChanged>(topic = "users/changed")
 * startJetWhale { plugins { register(customViews) } }
 * ```
 *
 * Topics can be registered at any time and from anywhere; the host sees them come and go. Each
 * registration can be removed, so a screen can offer topics only while it is shown. When the same
 * topic is registered twice, the later registration handles it until it is removed.
 *
 * Experimental: the Custom Views API may change between releases.
 *
 * @param namespace The app's own name for the definitions the host saves for it. Builds of one app
 *   that should share views, such as debug and staging, declare the same namespace.
 */
@ExperimentalJetWhaleApi
@OptIn(InternalJetWhaleApi::class)
class JetWhaleCustomViewsAgentPlugin(private val namespace: String) : JetWhaleAgentPlugin() {
    override val pluginId: String get() = CUSTOM_VIEWS_PLUGIN_ID
    override val pluginVersion: String get() = "1.0.0"

    override val offlineEventBufferCapacity: Int = OFFLINE_EVENT_BUFFER_CAPACITY

    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
    }
    private val offeredTopics = MutableStateFlow(OfferedTopics(registrations = emptyList(), bundle = null))
    private val activeScope = MutableStateFlow<CoroutineScope?>(null)

    @Volatile
    private var isDisabledByHost = false

    /**
     * Answers requests on [topic] with [answer], which takes the payload and returns the reply as
     * JSON. A [destructive] request is refused unless its sender confirmed it.
     */
    fun onRequest(topic: String, description: String? = null, destructive: Boolean = false, answer: suspend (JsonElement) -> JsonElement): TopicRegistration = register(
        RequestRegistration(topic = topic, description = description, destructive = destructive, payloadSchema = null, replySchema = null, answer = answer),
    )

    /**
     * Answers requests on [topic] with [answer]. The payload is decoded as [P] and the reply encoded
     * from [R], and the catalog the host reads carries both as JSON Schema.
     */
    @JvmName("onTypedRequest")
    inline fun <reified P, reified R> onRequest(topic: String, description: String? = null, destructive: Boolean = false, noinline answer: suspend (P) -> R): TopicRegistration = onRequest(topic, description, destructive, serializer<P>(), serializer<R>(), answer)

    /** Serializer-explicit variant of the typed [onRequest]; prefer the `reified` overload. */
    fun <P, R> onRequest(topic: String, description: String?, destructive: Boolean, payloadSerializer: KSerializer<P>, replySerializer: KSerializer<R>, answer: suspend (P) -> R): TopicRegistration = register(
        RequestRegistration(
            topic = topic,
            description = description,
            destructive = destructive,
            payloadSchema = payloadSerializer.descriptor.toJsonSchema(),
            replySchema = replySerializer.descriptor.toJsonSchema(),
            answer = { payload -> json.encodeToJsonElement(replySerializer, answer(decodePayload(topic, payloadSerializer, payload))) },
        ),
    )

    /** Handles events the host sends on [topic]. An event has no reply, so it cannot be destructive. */
    fun onEvent(topic: String, description: String? = null, receive: suspend (JsonElement) -> Unit): TopicRegistration = register(
        ReceivedEventRegistration(topic = topic, description = description, payloadSchema = null, receive = receive),
    )

    /** Handles events the host sends on [topic], decoding each payload as [P]. */
    @JvmName("onTypedEvent")
    inline fun <reified P> onEvent(topic: String, description: String? = null, noinline receive: suspend (P) -> Unit): TopicRegistration = onEvent(topic, description, serializer<P>(), receive)

    /** Serializer-explicit variant of the typed [onEvent]; prefer the `reified` overload. */
    fun <P> onEvent(topic: String, description: String?, payloadSerializer: KSerializer<P>, receive: suspend (P) -> Unit): TopicRegistration = register(
        ReceivedEventRegistration(
            topic = topic,
            description = description,
            payloadSchema = payloadSerializer.descriptor.toJsonSchema(),
            receive = { payload -> receive(decodePayload(topic, payloadSerializer, payload)) },
        ),
    )

    /**
     * Declares an event the app sends on [topic], so the host lists it before the first one is sent,
     * and returns its sender. Closing the sender removes the declaration.
     */
    fun declareEvent(topic: String, description: String? = null): TopicEventSender<JsonElement> = declareEvent(topic, description, JsonElement.serializer())

    /** Declares an event whose payloads are [P], so the host also knows their JSON Schema. */
    @JvmName("declareTypedEvent")
    inline fun <reified P> declareEvent(topic: String, description: String? = null): TopicEventSender<P> = declareEvent(topic, description, serializer<P>())

    /** Serializer-explicit variant of the typed [declareEvent]; prefer the `reified` overload. */
    fun <P> declareEvent(topic: String, description: String?, payloadSerializer: KSerializer<P>): TopicEventSender<P> {
        val schema = payloadSerializer.takeUnless { it == JsonElement.serializer() }?.descriptor?.toJsonSchema()
        val registration = register(SentEventRegistration(topic = topic, description = description, payloadSchema = schema))
        return TopicEventSender(
            registration = registration,
            sendPayload = { payload -> sendEvent(topic, json.encodeToJsonElement(payloadSerializer, payload)) },
        )
    }

    /**
     * Carries [bundleJson], a bundle as the host exports it, to the host on every connect. Checked
     * into the app's repository, it gives every teammate the same views with no setup.
     *
     * @throws IllegalArgumentException when [bundleJson] is not a JSON object.
     */
    fun sendDefinitionsOnConnect(bundleJson: String) {
        val bundle = try {
            json.parseToJsonElement(bundleJson) as? JsonObject
        } catch (e: SerializationException) {
            throw IllegalArgumentException("the bundle is not valid JSON: ${e.message}", e)
        } ?: throw IllegalArgumentException("the bundle must be a JSON object, as the host exports it")
        offeredTopics.update { it.copy(bundle = bundle) }
    }

    override fun JetWhaleMessageHandlers.configure() {
        onRequest { _: ListTopics -> reply(catalog()) }
        onRequest { request: TopicRequest -> reply(answer(request)) }
        onEvent(::receive)
    }

    override fun onActivate() {
        isDisabledByHost = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        activeScope.value = scope
        // The host reads the catalog with ListTopics when it connects, so only changes are pushed.
        // UNDISPATCHED subscribes before onActivate returns, so a topic registered right afterwards
        // counts as a change.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            offeredTopics.map { catalog() }.distinctUntilChanged().drop(1).collect { messenger.trySend(TopicsChanged(it)) }
        }
    }

    override fun onDeactivate() {
        isDisabledByHost = true
        activeScope.value?.cancel()
        activeScope.value = null
    }

    /** What the app offers right now, as the host reads it. For tests of code that registers topics. */
    @InternalJetWhaleApi
    fun catalog(): TopicCatalog {
        val effectiveRegistrations = offeredTopics.value.registrations.latestPerTopicAndKind()
        return TopicCatalog(
            namespace = namespace,
            bundle = offeredTopics.value.bundle,
            requestTopics = effectiveRegistrations.filterIsInstance<RequestRegistration>().map { RequestTopic(it.topic, it.description, it.destructive, it.payloadSchema, it.replySchema) },
            receivedEventTopics = effectiveRegistrations.filterIsInstance<ReceivedEventRegistration>().map { EventTopic(it.topic, it.description, it.payloadSchema) },
            sentEventTopics = effectiveRegistrations.filterIsInstance<SentEventRegistration>().map { EventTopic(it.topic, it.description, it.payloadSchema) },
        )
    }

    /** Answers [request] with the handler registered for its topic now. */
    @InternalJetWhaleApi
    suspend fun answer(request: TopicRequest): TopicReply {
        val registrations = offeredTopics.value.registrations
        val handler = registrations.lastOrNull { it is RequestRegistration && it.topic == request.topic } as RequestRegistration?
            ?: return TopicReply(payload = null, error = missingRequestMessage(request.topic, registrations))
        if (handler.destructive && !request.confirmedDestructive) {
            return TopicReply(payload = null, error = "'${request.topic}' is destructive and the request was not confirmed")
        }
        return try {
            TopicReply(payload = handler.answer(request.payload), error = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TopicReply(payload = null, error = e.message ?: e::class.simpleName ?: "the handler failed")
        }
    }

    /** Hands [event] to the handler registered for its topic now; an event nobody handles is dropped. */
    @InternalJetWhaleApi
    suspend fun receive(event: TopicEvent) {
        val handler = offeredTopics.value.registrations.lastOrNull { it is ReceivedEventRegistration && it.topic == event.topic } as ReceivedEventRegistration? ?: return
        handler.receive(event.payload)
    }

    private fun register(registration: RegisteredTopic): TopicRegistration {
        offeredTopics.update { current ->
            val clash = current.registrations.firstOrNull { it.topic == registration.topic && it.isHandledByApp && registration.isHandledByApp && it::class != registration::class }
            require(clash == null) { "'${registration.topic}' is already registered as ${clash?.kindPhrase}; a topic the app handles is either a request or an event" }
            current.copy(registrations = current.registrations + registration)
        }
        return TopicRegistration { offeredTopics.update { current -> current.copy(registrations = current.registrations.filterNot { it === registration }) } }
    }

    private fun sendEvent(topic: String, payload: JsonElement) {
        if (isDisabledByHost) return
        val boundMessenger = try {
            messenger
        } catch (_: IllegalStateException) {
            // messenger throws until the app registers the plugin with JetWhale; until then an
            // event has nowhere to go.
            return
        }
        boundMessenger.sendOrQueue(TopicEvent(topic = topic, payload = payload))
    }

    private fun <P> decodePayload(topic: String, serializer: KSerializer<P>, payload: JsonElement): P = try {
        json.decodeFromJsonElement(serializer, payload)
    } catch (e: SerializationException) {
        throw IllegalArgumentException("the payload does not fit '$topic': ${e.message}", e)
    }

    private fun missingRequestMessage(topic: String, registrations: List<RegisteredTopic>): String {
        if (registrations.any { it is ReceivedEventRegistration && it.topic == topic }) {
            return "'$topic' is an event the app receives, not a request; send it as an event"
        }
        val answeredTopics = registrations.filterIsInstance<RequestRegistration>().map(RequestRegistration::topic).distinct()
        return "the app answers no request on '$topic'" + if (answeredTopics.isEmpty()) "" else "; it answers: ${answeredTopics.joinToString()}"
    }

    private companion object {
        const val OFFLINE_EVENT_BUFFER_CAPACITY = 256
    }
}

/** Removes the topic one registration added. */
@ExperimentalJetWhaleApi
fun interface TopicRegistration {
    fun unregister()
}

/**
 * Sends events on one topic the app declared. Closing it removes the declaration, and events sent
 * afterwards are dropped.
 */
@ExperimentalJetWhaleApi
class TopicEventSender<P> internal constructor(
    private val registration: TopicRegistration,
    private val sendPayload: (P) -> Unit,
) {
    @Volatile
    private var closed = false

    /**
     * Sends [payload]; the host keeps it as the topic's latest value. Held, up to 256 events, until
     * the host first enables the plugin and while the host is away; dropped after the host disables
     * the plugin, until it enables it again.
     */
    fun send(payload: P) {
        if (!closed) sendPayload(payload)
    }

    fun close() {
        closed = true
        registration.unregister()
    }
}

private data class OfferedTopics(
    val registrations: List<RegisteredTopic>,
    val bundle: JsonObject?,
)

private sealed class RegisteredTopic {
    abstract val topic: String
    abstract val description: String?

    /** Whether the app answers or receives messages on this topic, rather than sending them. */
    abstract val isHandledByApp: Boolean
    abstract val kindPhrase: String
}

private class RequestRegistration(
    override val topic: String,
    override val description: String?,
    val destructive: Boolean,
    val payloadSchema: JsonObject?,
    val replySchema: JsonObject?,
    val answer: suspend (JsonElement) -> JsonElement,
) : RegisteredTopic() {
    override val isHandledByApp: Boolean get() = true
    override val kindPhrase: String get() = "a request"
}

private class ReceivedEventRegistration(
    override val topic: String,
    override val description: String?,
    val payloadSchema: JsonObject?,
    val receive: suspend (JsonElement) -> Unit,
) : RegisteredTopic() {
    override val isHandledByApp: Boolean get() = true
    override val kindPhrase: String get() = "an event the app receives"
}

private class SentEventRegistration(
    override val topic: String,
    override val description: String?,
    val payloadSchema: JsonObject?,
) : RegisteredTopic() {
    override val isHandledByApp: Boolean get() = false
    override val kindPhrase: String get() = "an event the app sends"
}

/** One registration per topic and kind: the latest, which handles the topic until it is removed. */
private fun List<RegisteredTopic>.latestPerTopicAndKind(): List<RegisteredTopic> = asReversed()
    .distinctBy { it.topic to it::class }
    .asReversed()

/**
 * The JSON Schema of the JSON that kotlinx.serialization reads and writes for this descriptor. A
 * polymorphic or contextual type is left open (`{}`), since its JSON shape is not known here.
 */
private fun SerialDescriptor.toJsonSchema(): JsonObject = toJsonSchema(enclosingClassSerialNames = mutableSetOf())

private fun SerialDescriptor.toJsonSchema(enclosingClassSerialNames: MutableSet<String>): JsonObject {
    val schema = when (kind) {
        is PrimitiveKind.STRING, is PrimitiveKind.CHAR -> typeOnlySchema("string")

        is PrimitiveKind.BYTE, is PrimitiveKind.SHORT, is PrimitiveKind.INT, is PrimitiveKind.LONG -> typeOnlySchema("integer")

        is PrimitiveKind.FLOAT, is PrimitiveKind.DOUBLE -> typeOnlySchema("number")

        is PrimitiveKind.BOOLEAN -> typeOnlySchema("boolean")

        is SerialKind.ENUM -> buildJsonObject {
            put("type", "string")
            putJsonArray("enum") { elementNames.forEach { add(it) } }
        }

        is StructureKind.LIST -> buildJsonObject {
            put("type", "array")
            put("items", getElementDescriptor(0).toJsonSchema(enclosingClassSerialNames))
        }

        // A map descriptor's element 0 is the key and element 1 the value.
        is StructureKind.MAP -> buildJsonObject {
            put("type", "object")
            put("additionalProperties", getElementDescriptor(1).toJsonSchema(enclosingClassSerialNames))
        }

        is StructureKind.CLASS, is StructureKind.OBJECT -> classSchema(enclosingClassSerialNames)

        else -> JsonObject(emptyMap())
    }
    val type = schema["type"] ?: return schema
    if (!isNullable) return schema
    val types = type as? JsonArray ?: JsonArray(listOf(type))
    if (JsonPrimitive("null") in types) return schema
    // JSON Schema checks enum apart from type, so a nullable enum lists null too.
    val nullableEnum = (schema["enum"] as? JsonArray)?.let { "enum" to JsonArray(it + JsonNull) }
    return JsonObject(schema + ("type" to JsonArray(types + JsonPrimitive("null"))) + listOfNotNull(nullableEnum))
}

private fun SerialDescriptor.classSchema(enclosingClassSerialNames: MutableSet<String>): JsonObject {
    // kotlinx.serialization appends "?" to the serialName of a nullable descriptor.
    val classSerialName = serialName.removeSuffix("?")
    if (!enclosingClassSerialNames.add(classSerialName)) return if (isInline) JsonObject(emptyMap()) else typeOnlySchema("object")
    try {
        // kotlinx.serialization writes a value class as the value it wraps.
        if (isInline) return getElementDescriptor(0).toJsonSchema(enclosingClassSerialNames)
        return buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                for (index in 0 until elementsCount) put(getElementName(index), getElementDescriptor(index).toJsonSchema(enclosingClassSerialNames))
            }
            val required = (0 until elementsCount).filterNot(::isElementOptional).map(::getElementName)
            if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(it) } }
        }
    } finally {
        enclosingClassSerialNames.remove(classSerialName)
    }
}

private fun typeOnlySchema(type: String): JsonObject = buildJsonObject { put("type", type) }
