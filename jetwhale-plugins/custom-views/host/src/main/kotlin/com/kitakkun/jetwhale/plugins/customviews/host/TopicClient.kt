package com.kitakkun.jetwhale.plugins.customviews.host

import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.serialization.json.JsonElement

/**
 * The app's topics as the views and the MCP commands reach them; the host plugin is the only real
 * implementation. A suspending call throws `JetWhaleMessagingException` when the app cannot be reached.
 */
internal interface TopicClient {
    suspend fun listTopics(): TopicCatalog

    suspend fun request(topic: String, payload: JsonElement, confirmedDestructive: Boolean): TopicReply

    /** Sends an event the app handles; false when it could not be sent. */
    fun sendEvent(topic: String, payload: JsonElement): Boolean
}
