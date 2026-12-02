package com.kitakkun.jetwhale.plugins.customviews.host

import com.kitakkun.jetwhale.host.sdk.JetWhalePluginStorage
import com.kitakkun.jetwhale.plugins.customviews.protocol.EventTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.RequestTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.time.Clock
import kotlin.time.Instant

/** Parses a JSON object written in a test, with `$` spelled as is thanks to raw strings. */
internal fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

/** The catalog of an app with users, a destructive reset, a log level it receives and changes it sends. */
internal val shopCatalog = TopicCatalog(
    namespace = "com.example.shop",
    bundle = null,
    requestTopics = listOf(
        RequestTopic(
            topic = "users/list",
            description = "Every user",
            destructive = false,
            payloadSchema = null,
            replySchema = json("""{"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{"id":{"type":"string"},"name":{"type":"string"}},"required":["id","name"]}}},"required":["items"]}"""),
        ),
        RequestTopic(
            topic = "user/resetPassword",
            description = "Sends a reset email",
            destructive = true,
            payloadSchema = json("""{"type":"object","properties":{"userId":{"type":"string"}},"required":["userId"]}"""),
            replySchema = null,
        ),
    ),
    receivedEventTopics = listOf(EventTopic(topic = "log/setLevel", description = null, payloadSchema = null)),
    sentEventTopics = listOf(EventTopic(topic = "users/changed", description = null, payloadSchema = null)),
)

/** Answers requests from [replies] by topic, and records every request and event sent. */
internal class FakeTopicClient(
    private val catalog: TopicCatalog,
    private val replies: Map<String, TopicReply>,
) : TopicClient {
    val requests = mutableListOf<Triple<String, JsonElement, Boolean>>()
    val events = mutableListOf<Pair<String, JsonElement>>()

    override suspend fun listTopics(): TopicCatalog = catalog

    override suspend fun request(topic: String, payload: JsonElement, confirmedDestructive: Boolean): TopicReply {
        requests += Triple(topic, payload, confirmedDestructive)
        return replies[topic] ?: TopicReply(payload = null, error = "no reply for '$topic'")
    }

    override fun sendEvent(topic: String, payload: JsonElement): Boolean {
        events += topic to payload
        return true
    }
}

/** Keeps values in memory as JSON, as the host's storage keeps them on disk. */
internal class InMemoryPluginStorage : JetWhalePluginStorage {
    private val values = MutableStateFlow<Map<String, String>>(emptyMap())

    override suspend fun <T> put(key: String, value: T, serializer: KSerializer<T>) {
        values.value += key to Json.encodeToString(serializer, value)
    }

    override suspend fun <T> get(key: String, serializer: KSerializer<T>): T? = values.value[key]?.let { Json.decodeFromString(serializer, it) }

    override fun <T> getFlow(key: String, serializer: KSerializer<T>): Flow<T?> = values.map { stored -> stored[key]?.let { Json.decodeFromString(serializer, it) } }

    override suspend fun contains(key: String): Boolean = key in values.value

    override suspend fun remove(key: String) {
        values.value -= key
    }

    override suspend fun clear() {
        values.value = emptyMap()
    }

    override val keysFlow: Flow<Set<String>> = values.map { it.keys }
}

internal class FixedClock(private val epochMillis: Long) : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(epochMillis)
}
