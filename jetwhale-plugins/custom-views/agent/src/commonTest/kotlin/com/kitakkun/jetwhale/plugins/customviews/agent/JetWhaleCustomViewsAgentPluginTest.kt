package com.kitakkun.jetwhale.plugins.customviews.agent

import com.kitakkun.jetwhale.annotations.InternalJetWhaleApi
import com.kitakkun.jetwhale.plugins.customviews.protocol.EventTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicEvent
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicRequest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalJetWhaleApi::class)
class JetWhaleCustomViewsAgentPluginTest {
    private val plugin = JetWhaleCustomViewsAgentPlugin(namespace = "com.example.shop")

    @Test
    fun `the catalog lists requests and both kinds of events under the app's namespace`() {
        plugin.onRequest(topic = "users/list", description = "Every user") { JsonObject(emptyMap()) }
        plugin.onRequest<ResetPassword, ResetResult>(topic = "user/resetPassword", destructive = true) { ResetResult(sent = true) }
        plugin.onEvent(topic = "log/setLevel") { }
        plugin.declareEvent<UsersChanged>(topic = "users/changed", description = "A user changed")

        val catalog = plugin.catalog()

        assertEquals("com.example.shop", catalog.namespace)
        assertEquals(listOf("users/list" to false, "user/resetPassword" to true), catalog.requestTopics.map { it.topic to it.destructive })
        assertEquals("Every user", catalog.requestTopics.first().description)
        assertEquals(listOf("log/setLevel"), catalog.receivedEventTopics.map(EventTopic::topic))
        assertEquals(listOf("users/changed"), catalog.sentEventTopics.map(EventTopic::topic))
        assertNull(catalog.requestTopics.first().payloadSchema)
        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"type":"object","properties":{"userId":{"type":"string"}},"required":["userId"]}"""), catalog.requestTopics.last().payloadSchema)
        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"type":"object","properties":{"userId":{"type":"integer"}},"required":["userId"]}"""), catalog.sentEventTopics.single().payloadSchema)
    }

    @Test
    fun `a typed request decodes its payload and encodes its reply with its defaults`() = runTest {
        plugin.onRequest<ResetPassword, ResetResult>(topic = "user/resetPassword") { ResetResult(sent = it.userId == "u1") }

        val reply = plugin.answer(TopicRequest("user/resetPassword", buildJsonObject { put("userId", "u1") }, confirmedDestructive = false))

        assertEquals<JsonElement?>(Json.parseToJsonElement("""{"sent":true,"retries":0}"""), reply.payload)
        assertNull(reply.error)
    }

    @Test
    fun `a payload field the typed handler does not declare fails the request without running it`() = runTest {
        var ran = false
        plugin.onRequest<ResetPassword, ResetResult>(topic = "user/resetPassword") {
            ran = true
            ResetResult(sent = true)
        }

        val reply = plugin.answer(TopicRequest("user/resetPassword", buildJsonObject { put("userID", "u1") }, confirmedDestructive = false))

        assertNull(reply.payload)
        assertTrue(reply.error.orEmpty().startsWith("the payload does not fit 'user/resetPassword'"), reply.error)
        assertEquals(false, ran)
    }

    @Test
    fun `an untyped request receives and returns plain JSON`() = runTest {
        plugin.onRequest(topic = "echo") { it }

        assertEquals(JsonPrimitive("hi"), plugin.answer(TopicRequest("echo", JsonPrimitive("hi"), confirmedDestructive = false)).payload)
    }

    @Test
    fun `a request on a topic nobody answers is an error that names the topics the app does answer`() = runTest {
        plugin.onRequest(topic = "users/list") { it }
        plugin.onEvent(topic = "log/setLevel") { }

        assertEquals("the app answers no request on 'users/lst'; it answers: users/list", plugin.answer(TopicRequest("users/lst", JsonObject(emptyMap()), false)).error)
        assertEquals("'log/setLevel' is an event the app receives, not a request; send it as an event", plugin.answer(TopicRequest("log/setLevel", JsonObject(emptyMap()), false)).error)
    }

    @Test
    fun `a destructive request runs only when the sender confirmed it`() = runTest {
        var runs = 0
        plugin.onRequest(topic = "db/wipe", destructive = true) {
            runs++
            it
        }

        val refusedReply = plugin.answer(TopicRequest("db/wipe", JsonObject(emptyMap()), confirmedDestructive = false))
        plugin.answer(TopicRequest("db/wipe", JsonObject(emptyMap()), confirmedDestructive = true))

        assertEquals("'db/wipe' is destructive and the request was not confirmed", refusedReply.error)
        assertEquals(1, runs)
    }

    @Test
    fun `a handler that throws replies with its message`() = runTest {
        plugin.onRequest(topic = "users/list") { error("the database is closed") }

        assertEquals("the database is closed", plugin.answer(TopicRequest("users/list", JsonObject(emptyMap()), false)).error)
    }

    @Test
    fun `the later registration of a topic handles it until it is removed`() = runTest {
        plugin.onRequest(topic = "screen/state") { JsonPrimitive("first") }
        val secondRegistration = plugin.onRequest(topic = "screen/state") { JsonPrimitive("second") }

        assertEquals(JsonPrimitive("second"), plugin.answer(TopicRequest("screen/state", JsonObject(emptyMap()), false)).payload)
        assertEquals(1, plugin.catalog().requestTopics.size)

        secondRegistration.unregister()

        assertEquals(JsonPrimitive("first"), plugin.answer(TopicRequest("screen/state", JsonObject(emptyMap()), false)).payload)
    }

    @Test
    fun `a topic the app handles cannot be both a request and an event`() {
        plugin.onEvent(topic = "log/setLevel") { }

        assertFailsWith<IllegalArgumentException> { plugin.onRequest(topic = "log/setLevel") { it } }
    }

    @Test
    fun `an event reaches the handler registered for its topic decoded as its type`() = runTest {
        val levels = mutableListOf<String>()
        plugin.onEvent<LogLevel>(topic = "log/setLevel") { levels += it.level }

        plugin.receive(TopicEvent("log/setLevel", buildJsonObject { put("level", "debug") }))
        plugin.receive(TopicEvent("log/unknown", JsonObject(emptyMap())))

        assertEquals(listOf("debug"), levels)
    }

    @Test
    fun `closing a sender removes the event from the catalog`() {
        val sender = plugin.declareEvent(topic = "log/added")

        sender.close()

        assertEquals(emptyList(), plugin.catalog().sentEventTopics)
    }

    @Test
    fun `the bundle the app carries is in the catalog and only a JSON object is accepted`() {
        plugin.sendDefinitionsOnConnect("""{"format":1,"namespace":"com.example.shop","views":[],"components":[]}""")

        assertEquals("com.example.shop", (plugin.catalog().bundle?.get("namespace") as JsonPrimitive).content)
        assertFailsWith<IllegalArgumentException> { plugin.sendDefinitionsOnConnect("[]") }
        assertFailsWith<IllegalArgumentException> { plugin.sendDefinitionsOnConnect("{") }
    }

    @Test
    fun `payload schemas describe nullable types and enums as well as lists and maps and self-referencing types`() {
        plugin.onRequest<Unit, Node>(topic = "tree") { Node(name = "root", kind = Kind.FOLDER, children = emptyList(), tags = emptyMap(), parentName = null, previousKind = null) }

        val replySchema = plugin.catalog().requestTopics.single().replySchema

        assertEquals<JsonElement?>(
            Json.parseToJsonElement(
                """
                {"type":"object","properties":{
                  "name":{"type":"string"},
                  "kind":{"type":"string","enum":["FOLDER","FILE"]},
                  "children":{"type":"array","items":{"type":"object"}},
                  "tags":{"type":"object","additionalProperties":{"type":"string"}},
                  "parentName":{"type":["string","null"]},
                  "previousKind":{"type":["string","null"],"enum":["FOLDER","FILE",null]}
                },"required":["name","kind","children","tags","parentName","previousKind"]}
                """,
            ),
            replySchema,
        )
    }

    @Serializable
    private data class ResetPassword(val userId: String)

    @Serializable
    private data class ResetResult(val sent: Boolean, val retries: Int = 0)

    @Serializable
    private data class UsersChanged(val userId: Long)

    @Serializable
    private data class LogLevel(val level: String)

    @Serializable
    private enum class Kind { FOLDER, FILE }

    @Serializable
    private data class Node(val name: String, val kind: Kind, val children: List<Node>, val tags: Map<String, String>, val parentName: String?, val previousKind: Kind?)
}
