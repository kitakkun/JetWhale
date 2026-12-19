package com.kitakkun.jetwhale.plugins.network.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.AiOperatedUiTargetsReporter
import com.kitakkun.jetwhale.host.sdk.InternalJetWhaleHostApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpContent
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpTextCommand
import com.kitakkun.jetwhale.plugins.network.protocol.CapturedHttpRequest
import com.kitakkun.jetwhale.plugins.network.protocol.MockMatchType
import com.kitakkun.jetwhale.plugins.network.protocol.MockMatcher
import com.kitakkun.jetwhale.plugins.network.protocol.MockResponseSpec
import com.kitakkun.jetwhale.plugins.network.protocol.MockRule
import com.kitakkun.jetwhale.plugins.network.protocol.RedactionRule
import com.kitakkun.jetwhale.plugins.network.protocol.RedactionScope
import com.kitakkun.jetwhale.plugins.network.protocol.RedactionStrategy
import com.kitakkun.jetwhale.plugins.network.protocol.RedactionTarget
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalJetWhaleApi::class)
class NetworkMcpCommandsTest {
    private val transactions = listOf(tx("a", 100), tx("b", 200), tx("c", 300), tx("d", 400))

    private fun tx(txId: String, timestampMs: Long, url: String = "https://api.example.com/$txId", method: String = "GET") = HttpTransaction(
        request = CapturedHttpRequest(txId = txId, method = method, url = url, timestampMs = timestampMs),
    )

    @Test
    fun `listTransactions without arguments returns all oldest first`() {
        val result = execute(listCommand())
        assertEquals(listOf("a", "b", "c", "d"), txIdsOf(result))
        assertNull(nextCursorOf(result))
    }

    private fun listCommand(data: List<HttpTransaction> = transactions) = ListTransactionsCommand(transactions = { data }, mcpRedactionRules = { emptyList() })

    private fun execute(command: JetWhaleMcpCommand, vararg args: Pair<String, String>): JetWhaleMcpResult = executeJson(command, *args.map { (key, value) -> key to JsonPrimitive(value) }.toTypedArray())

    private fun executeJson(command: JetWhaleMcpCommand, vararg args: Pair<String, JsonElement>): JetWhaleMcpResult = runBlocking { command.run(JetWhaleMcpArguments(JsonObject(args.toMap()))) }

    private val JetWhaleMcpResult.text: String get() = (content.single() as JetWhaleMcpContent.Text).text

    private fun txIdsOf(result: JetWhaleMcpResult): List<String> = assertNotNull(result.structuredContent)
        .getValue("transactions").jsonArray
        .map { it.jsonObject.getValue("txId").jsonPrimitive.content }

    private fun nextCursorOf(result: JetWhaleMcpResult): String? = assertNotNull(result.structuredContent)["nextCursor"]?.jsonPrimitive?.content

    @Test
    fun `limit without cursor keeps latest-N meaning`() {
        val result = execute(listCommand(), "limit" to "2")
        assertEquals(listOf("c", "d"), txIdsOf(result))
        assertNull(nextCursorOf(result))
    }

    @Test
    fun `afterTxId pages forward and returns nextCursor until exhausted`() {
        val firstPage = execute(listCommand(), "afterTxId" to "a", "limit" to "2")
        assertEquals(listOf("b", "c"), txIdsOf(firstPage))
        assertEquals("c", nextCursorOf(firstPage))

        val secondPage = execute(listCommand(), "afterTxId" to "c", "limit" to "2")
        assertEquals(listOf("d"), txIdsOf(secondPage))
        assertNull(nextCursorOf(secondPage), "The final page must not return a cursor")
    }

    @Test
    fun `timestamp range filters on the request timestamp`() {
        val result = execute(listCommand(), "sinceTimestampMs" to "200", "untilTimestampMs" to "300")
        assertEquals(listOf("b", "c"), txIdsOf(result))
    }

    @Test
    fun `cursor resolves against the unfiltered list so filters can change between pages`() {
        val result = execute(listCommand(), "afterTxId" to "b", "urlContains" to "/d")
        assertEquals(listOf("d"), txIdsOf(result))
    }

    @Test
    fun `urlContains cannot probe a query value hidden from MCP`() {
        val mcpOnlyRules = listOf(RedactionRule(RedactionTarget.URL_QUERY_PARAM, "token", RedactionScope.MCP_ONLY, RedactionStrategy.PLACEHOLDER))
        val command = ListTransactionsCommand(
            transactions = { listOf(tx("a", 100, url = "https://api.example.com/a?token=secret&page=2")) },
            mcpRedactionRules = { mcpOnlyRules },
        )
        assertEquals(emptyList(), txIdsOf(execute(command, "urlContains" to "token=s")))
        assertEquals(listOf("a"), txIdsOf(execute(command, "urlContains" to "page=2")))
    }

    @Test
    fun `unknown afterTxId throws a caller-facing argument exception`() {
        val exception = assertFailsWith<JetWhaleMcpArgumentException> {
            execute(listCommand(), "afterTxId" to "ghost")
        }
        val message = assertNotNull(exception.message)
        assertTrue("ghost" in message, "The message should name the unknown cursor: $message")
    }

    @Test
    fun `invalid argument types throw caller-facing argument exceptions`() {
        val badLimit = assertFailsWith<JetWhaleMcpArgumentException> {
            execute(listCommand(), "limit" to "many")
        }
        assertTrue("invalid limit" in assertNotNull(badLimit.message), badLimit.message)

        val badEnabled = assertFailsWith<JetWhaleMcpArgumentException> {
            execute(SetMockingEnabledCommand { null }, "enabled" to "yes")
        }
        assertTrue("invalid enabled" in assertNotNull(badEnabled.message), badEnabled.message)

        val addMockRule = AddMockRuleCommand(mockRules = { emptyList() }, syncMockRules = { null })
        val missingPattern = assertFailsWith<JetWhaleMcpArgumentException> {
            execute(addMockRule)
        }
        assertTrue("missing required argument: urlPattern" in assertNotNull(missingPattern.message), missingPattern.message)

        val badMatchType = assertFailsWith<JetWhaleMcpArgumentException> {
            execute(addMockRule, "urlPattern" to "/x", "matchType" to "GLOB")
        }
        assertTrue("invalid matchType" in assertNotNull(badMatchType.message), badMatchType.message)
    }

    @Test
    fun `addMockRule carries response headers through to the host`() {
        var synced: List<MockRule>? = null
        val command = AddMockRuleCommand(mockRules = { emptyList() }, syncMockRules = {
            synced = it
            null
        })
        val result = executeJson(
            command,
            "urlPattern" to JsonPrimitive("/x"),
            "headers" to buildJsonObject {
                put("Content-Type", "application/json")
                put("X-Trace", "abc")
            },
        )
        val rule = assertNotNull(synced).single()
        assertEquals(mapOf("Content-Type" to "application/json", "X-Trace" to "abc"), rule.response.headers)
        assertTrue("application/json" in result.text, result.text)
    }

    @Test
    fun `addMockRule contentType convenience fills in the Content-Type header`() {
        var synced: List<MockRule>? = null
        val command = AddMockRuleCommand(mockRules = { emptyList() }, syncMockRules = {
            synced = it
            null
        })
        executeJson(
            command,
            "urlPattern" to JsonPrimitive("/x"),
            "contentType" to JsonPrimitive("application/json"),
        )
        assertEquals(mapOf("Content-Type" to "application/json"), assertNotNull(synced).single().response.headers)
    }

    @Test
    fun `addMockRule explicit headers win over the contentType convenience`() {
        var synced: List<MockRule>? = null
        val command = AddMockRuleCommand(mockRules = { emptyList() }, syncMockRules = {
            synced = it
            null
        })
        executeJson(
            command,
            "urlPattern" to JsonPrimitive("/x"),
            "contentType" to JsonPrimitive("text/plain"),
            "headers" to buildJsonObject { put("Content-Type", "application/json") },
        )
        assertEquals(mapOf("Content-Type" to "application/json"), assertNotNull(synced).single().response.headers)
    }

    @Test
    fun `setMockRules replaces the entire rule set`() {
        var synced: List<MockRule>? = null
        val command = SetMockRulesCommand(syncMockRules = {
            synced = it
            null
        })
        val edited = listOf(
            MockRule(
                id = "r1",
                name = "edited",
                enabled = false,
                matcher = MockMatcher(urlPattern = "/a", matchType = MockMatchType.EXACT),
                response = MockResponseSpec(statusCode = 201, headers = mapOf("Content-Type" to "application/json")),
            ),
        )
        val result = executeJson(command, "rules" to Json.encodeToJsonElement(edited))
        assertEquals(edited, synced)
        assertTrue("edited" in result.text, result.text)
    }

    @Test
    fun `a change the debuggee did not accept is a failed call`() {
        val failure = JetWhaleMessagingException("connection closed")

        val setEnabled = execute(SetMockingEnabledCommand { failure }, "enabled" to "true")
        assertTrue(setEnabled.isError, setEnabled.text)
        assertTrue("connection closed" in setEnabled.text, setEnabled.text)

        val addRule = execute(AddMockRuleCommand(mockRules = { emptyList() }, syncMockRules = { failure }), "urlPattern" to "/x")
        assertTrue(addRule.isError, addRule.text)

        val setRules = executeJson(SetMockRulesCommand { failure }, "rules" to Json.parseToJsonElement("[]"))
        assertTrue(setRules.isError, setRules.text)

        val removeRule = execute(
            RemoveMockRuleCommand(
                mockRules = { listOf(MockRule(id = "r1", matcher = MockMatcher(urlPattern = "/a"), response = MockResponseSpec())) },
                syncMockRules = { failure },
            ),
            "id" to "r1",
        )
        assertTrue(removeRule.isError, removeRule.text)
    }

    @Test
    fun `a change the debuggee accepted answers with its declared payload`() {
        val result = execute(SetMockingEnabledCommand { null }, "enabled" to "true")

        assertFalse(result.isError)
        assertEquals(buildJsonObject { put("enabled", true) }, result.structuredContent)
    }

    @Test
    fun `the mock configuration tools advertise the shape they answer with`() {
        val schema = assertNotNull(GetMockConfigCommand(mockingEnabled = { true }, mockRules = { emptyList() }).toDescriptor().outputSchema)

        assertEquals(setOf("enabled", "rules"), schema.getValue("properties").jsonObject.keys)
    }

    @Test
    fun `setMockRules with a malformed rule throws a caller-facing argument exception`() {
        val command = SetMockRulesCommand(syncMockRules = { null })
        val exception = assertFailsWith<JetWhaleMcpArgumentException> {
            executeJson(
                command,
                "rules" to Json.parseToJsonElement("""[{"name":"missing id and matcher"}]"""),
            )
        }
        assertTrue("invalid rules" in assertNotNull(exception.message), exception.message)
    }

    @Test
    fun `each command marks the control or pane a user would read or use for the same thing`() {
        val succeedingSyncMockRules = { _: List<MockRule> -> null }
        val rule = MockRule(id = "r1", name = "", enabled = true, matcher = MockMatcher(urlPattern = "/a", matchType = MockMatchType.EXACT), response = MockResponseSpec(statusCode = 200, headers = emptyMap()))
        mapOf(
            listCommand() to NetworkUiTarget.TrafficList,
            GetTransactionCommand(transactions = { transactions }, mcpRedactionRules = { emptyList() }) to NetworkUiTarget.TransactionDetail,
            ClearTransactionsCommand(clearTransactions = { 0 }) to NetworkUiTarget.ClearButton,
            GetMockConfigCommand(mockingEnabled = { true }, mockRules = { emptyList() }) to NetworkUiTarget.MocksTab,
            SetMockingEnabledCommand(syncMockingEnabled = { null }) to NetworkUiTarget.MockingSwitch,
            AddMockRuleCommand(mockRules = { emptyList() }, syncMockRules = succeedingSyncMockRules) to NetworkUiTarget.MockRuleList,
            RemoveMockRuleCommand(mockRules = { listOf(rule) }, syncMockRules = succeedingSyncMockRules) to NetworkUiTarget.MockRuleList,
            SetMockRulesCommand(syncMockRules = succeedingSyncMockRules) to NetworkUiTarget.MockRuleList,
        ).forEach { (command, target) ->
            val arguments = mapOf("txId" to JsonPrimitive("a"), "enabled" to JsonPrimitive(true), "urlPattern" to JsonPrimitive("/x"), "id" to JsonPrimitive("r1"), "rules" to Json.encodeToJsonElement(emptyList<MockRule>()))
            assertEquals(listOf<Any>(target), command.markedTargets(JsonObject(arguments)), command.name)
        }
    }

    @Test
    fun `declaring a parameter after the schema was read fails fast`() {
        val command = object : JetWhaleMcpTextCommand() {
            override val name = "test.late"
            override val description = "declares a parameter inside execute"

            override suspend fun executeText(arguments: JetWhaleMcpArguments): String {
                val late by stringOrNull("declared too late")
                return late.name
            }
        }
        command.toDescriptor()
        val exception = assertFailsWith<IllegalStateException> { execute(command) }
        assertTrue("late" in assertNotNull(exception.message), exception.message)
    }

    @Test
    fun `declaring the same parameter name twice fails fast`() {
        val exception = assertFailsWith<IllegalStateException> {
            object : JetWhaleMcpTextCommand() {
                override val name = "test.dup"
                override val description = "declares the same name twice"

                private val first by stringOrNull("first declaration", name = "x")
                private val second by stringOrNull("second declaration", name = "x")

                override suspend fun executeText(arguments: JetWhaleMcpArguments): String = "unused"
            }
        }
        assertTrue("declared twice" in assertNotNull(exception.message), exception.message)
    }
}

/** The UI targets the command marks while it runs. */
@OptIn(ExperimentalJetWhaleApi::class, InternalJetWhaleHostApi::class)
private fun JetWhaleMcpCommand.markedTargets(arguments: JsonObject): List<Any> {
    val marked = mutableListOf<Any>()
    val reporter = object : AiOperatedUiTargetsReporter() {
        override fun reportOperationStarted(targets: Set<Any>) {
            marked.addAll(targets)
        }

        override fun reportOperationEnded(targets: Set<Any>) = Unit
    }
    runBlocking(reporter) { execute(JetWhaleMcpArguments(arguments)) }
    return marked
}
