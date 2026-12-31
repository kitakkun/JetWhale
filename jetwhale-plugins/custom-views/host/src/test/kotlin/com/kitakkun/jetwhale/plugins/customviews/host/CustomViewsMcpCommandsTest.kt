package com.kitakkun.jetwhale.plugins.customviews.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpContent
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalJetWhaleApi::class)
class CustomViewsMcpCommandsTest {
    private val client = FakeTopicClient(
        shopCatalog,
        replies = mapOf(
            "users/list" to TopicReply(json("""{"items": [{"id": "u1", "name": "Ada"}]}"""), error = null),
            "user/resetPassword" to TopicReply(json("""{"sent": true}"""), error = null),
        ),
    )
    private val browser = CustomViewsBrowser(client, InMemoryPluginStorage(), CoroutineScope(Dispatchers.Unconfined), FixedClock(0)).also { runBlocking { it.loadCatalog() } }

    @Test
    fun `putView answers every error with its pointer and saves nothing`() {
        val answer = PutViewCommand(browser).callTool(buildJsonObject { put("view", json("""{"id": "v", "root": {"type": "Text"}}""")) })

        assertEquals(false, answer.getValue("saved").jsonPrimitive.content.toBoolean())
        assertEquals(listOf("/root/text"), answer.getValue("errors").jsonArray.map { it.jsonObject.getValue("at").jsonPrimitive.content })
        assertEquals(emptyList(), browser.definitions.views)
    }

    @Test
    fun `sendMessage refuses a destructive request until it is confirmed, then returns the reply`() {
        val payload = buildJsonObject { put("userId", "u1") }

        assertFailsWith<JetWhaleMcpArgumentException> {
            SendMessageCommand(browser).callTool(
                buildJsonObject {
                    put("topic", "user/resetPassword")
                    put("payload", payload)
                },
            )
        }
        val answer = SendMessageCommand(browser).callTool(
            buildJsonObject {
                put("topic", "user/resetPassword")
                put("payload", payload)
                put("confirmDestructive", true)
            },
        )

        assertEquals(json("""{"sent": true}"""), answer.getValue("reply"))
        assertEquals(listOf(Triple("user/resetPassword", payload as JsonElement, true)), client.requests)
    }

    @Test
    fun `sendMessage takes a payload that is not an object as JSON text`() {
        SendMessageCommand(browser).callTool(
            buildJsonObject {
                put("topic", "log/setLevel")
                put("payloadJson", "\"debug\"")
            },
        )

        assertEquals(listOf("log/setLevel" to JsonPrimitive("debug") as JsonElement), client.events)
    }

    @Test
    fun `sendMessage answers a reply the app marks as an error with a failed call`() {
        val failingClient = FakeTopicClient(shopCatalog, replies = mapOf("users/list" to TopicReply(payload = null, error = "the user store is offline")))
        val failingBrowser = CustomViewsBrowser(failingClient, InMemoryPluginStorage(), CoroutineScope(Dispatchers.Unconfined), FixedClock(0)).also { runBlocking { it.loadCatalog() } }

        val result = runBlocking { SendMessageCommand(failingBrowser).run(JetWhaleMcpArguments(buildJsonObject { put("topic", "users/list") })) }

        assertTrue(result.isError)
        assertEquals("the app answered 'users/list' with an error: the user store is offline", (result.content.single() as JetWhaleMcpContent.Text).text)
    }

    @Test
    fun `readState opens a view and answers its data and local values`() {
        runBlocking { browser.putView(json("""{"id": "users", "data": {"users": {"request": "users/list"}}, "local": {"query": "ad"}, "root": {"type": "Divider"}}""")) }

        val answer = ReadStateCommand(browser).callTool(buildJsonObject { put("view", "users") })

        val users = answer.getValue("data").jsonObject.getValue("users").jsonObject
        assertEquals("loaded", users.getValue("state").jsonPrimitive.content)
        assertEquals("ad", answer.getValue("local").jsonObject.getValue("query").jsonPrimitive.content)
    }

    @Test
    fun `listComponents describes each built-in's props and marks paths and actions`() {
        val answer = ListComponentsCommand(browser).callTool(JsonObject(emptyMap()))

        val button = answer.getValue("builtIn").jsonArray.map(JsonElement::jsonObject).single { it.getValue("name").jsonPrimitive.content == "Button" }
        val props = button.getValue("props").jsonObject.getValue("properties").jsonObject
        assertEquals(JsonPrimitive(true), props.getValue("onClick").jsonObject.getValue("x-action"))
        assertEquals(JsonPrimitive(true), props.getValue("label").jsonObject.getValue("x-binding"))
        assertTrue(answer.getValue("rules").jsonPrimitive.content.contains("\$local"))
    }

    @Test
    fun `deleteComponent refuses while a view uses the component`() {
        runBlocking {
            browser.putComponent(json("""{"component": "Hint", "root": {"type": "Divider"}}"""))
            browser.putView(json("""{"id": "v", "root": {"type": "Hint"}}"""))
        }

        val refusal = assertFailsWith<JetWhaleMcpArgumentException> { DeleteComponentCommand(browser).callTool(buildJsonObject { put("name", "Hint") }) }

        assertEquals("'Hint' is used by view v; change them first", refusal.message)
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
private fun JetWhaleMcpCommand.callTool(arguments: JsonObject): JsonObject = checkNotNull(runBlocking { run(JetWhaleMcpArguments(arguments)) }.structuredContent)
