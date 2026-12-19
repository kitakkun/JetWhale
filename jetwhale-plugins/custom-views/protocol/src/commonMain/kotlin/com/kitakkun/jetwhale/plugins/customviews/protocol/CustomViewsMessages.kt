package com.kitakkun.jetwhale.plugins.customviews.protocol

import com.kitakkun.jetwhale.protocol.messaging.JetWhaleEvent
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleRequest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The pluginId shared by the Custom Views agent and host plugins. */
const val CUSTOM_VIEWS_PLUGIN_ID: String = "com.kitakkun.jetwhale.customviews"

/** Asks the agent for every topic the app offers right now, with its namespace and the bundle it carries. */
@SerialName("customviews/list_topics")
@Serializable
data object ListTopics : JetWhaleRequest<TopicCatalog>

/** Pushed by the agent whenever topics come or go, or the bundle it carries changes. */
@SerialName("customviews/topics_changed")
@Serializable
data class TopicsChanged(val catalog: TopicCatalog) : JetWhaleEvent

/**
 * Sends [payload] to the request handler the app registered for [topic], and replies with what it
 * returned.
 *
 * @property confirmedDestructive The caller confirmed sending a destructive request. The agent
 *   checks the handler as it is registered now, so a caller whose catalog is out of date cannot
 *   send a destructive request it took for a harmless one.
 */
@SerialName("customviews/topic_request")
@Serializable
data class TopicRequest(
    val topic: String,
    val payload: JsonElement,
    val confirmedDestructive: Boolean,
) : JetWhaleRequest<TopicReply>

/** Reply to [TopicRequest]. [error] is null exactly when [payload] is what the handler returned. */
@SerialName("customviews/topic_reply")
@Serializable
data class TopicReply(
    val payload: JsonElement?,
    val error: String?,
)

/**
 * A payload on [topic] that needs no answer. The agent sends it for an event the app declared; the
 * host sends it for an event the app handles.
 */
@SerialName("customviews/topic_event")
@Serializable
data class TopicEvent(
    val topic: String,
    val payload: JsonElement,
) : JetWhaleEvent

/**
 * What the app offers.
 *
 * @property namespace The app's own name for its definitions; the host saves them under it.
 * @property bundle The definitions the app carries, in the bundle format, or null when it carries none.
 * @property requestTopics The topics the app answers requests on.
 * @property receivedEventTopics The topics of the events the app handles when the host sends them.
 * @property sentEventTopics The topics of the events the app declared it sends.
 */
@SerialName("customviews/catalog")
@Serializable
data class TopicCatalog(
    val namespace: String,
    val bundle: JsonObject?,
    val requestTopics: List<RequestTopic>,
    val receivedEventTopics: List<EventTopic>,
    val sentEventTopics: List<EventTopic>,
)

/**
 * A request the app answers.
 *
 * @property destructive The request changes or discards something that cannot be restored; the
 *   agent refuses it unless the sender confirmed.
 * @property payloadSchema The JSON Schema of the payload, when the handler was registered with types.
 * @property replySchema The JSON Schema of the reply, when the handler was registered with types.
 */
@Serializable
data class RequestTopic(
    val topic: String,
    val description: String?,
    val destructive: Boolean,
    val payloadSchema: JsonObject?,
    val replySchema: JsonObject?,
)

/**
 * An event the app handles or sends.
 *
 * @property payloadSchema The JSON Schema of the payload, when the event was declared with a type.
 */
@Serializable
data class EventTopic(
    val topic: String,
    val description: String?,
    val payloadSchema: JsonObject?,
)
