package com.kitakkun.jetwhale.host.mcp

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.model.PluginInstanceService
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCapablePlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

@OptIn(ExperimentalJetWhaleApi::class)
class McpToolRegistryTest {

    private val registry = McpToolRegistry(mock<PluginInstanceService>(), FakeAiOperatedUiTargetsService())

    @Test
    fun `no plugins are reported as MCP-capable before anything registers`() {
        assertEquals(emptyMap(), registry.mcpCapablePluginsFlow.value.toolsBySessionAndPlugin)
    }

    @Test
    fun `a registered plugin is reported as MCP-capable for its own session only`() {
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))

        val capable = registry.mcpCapablePluginsFlow.value
        assertEquals(setOf("com.example.a"), capable.pluginIdsFor("session-1"))
        assertEquals(emptySet(), capable.pluginIdsFor("session-2"))
        assertEquals(emptySet(), capable.pluginIdsFor(null))
    }

    @Test
    fun `plugins registered in the same session accumulate`() {
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))
        registry.register("com.example.b", "session-1", FakeTooledPlugin("b.greet"))

        assertEquals(
            setOf("com.example.a", "com.example.b"),
            registry.mcpCapablePluginsFlow.value.pluginIdsFor("session-1"),
        )
    }

    @Test
    fun `plugins registering at the same time from several threads are all reported`() {
        repeat(ROUNDS) { round ->
            val registry = McpToolRegistry(mock<PluginInstanceService>(), FakeAiOperatedUiTargetsService())
            val start = CountDownLatch(1)
            val threads = (0 until THREADS).map { index ->
                thread {
                    start.await()
                    registry.register("com.example.p$index", "session-1", FakeTooledPlugin("p$index.greet"))
                }
            }
            start.countDown()
            threads.forEach(Thread::join)

            assertEquals(THREADS, registry.mcpCapablePluginsFlow.value.pluginIdsFor("session-1").size, "round $round")
        }
    }

    @Test
    fun `unregistering a plugin drops it from the capable set`() {
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))
        registry.register("com.example.b", "session-1", FakeTooledPlugin("b.greet"))

        registry.unregister("com.example.a", "session-1")

        assertEquals(setOf("com.example.b"), registry.mcpCapablePluginsFlow.value.pluginIdsFor("session-1"))
    }

    @Test
    fun `a plugin declaring no MCP commands is not reported as capable`() {
        registry.register("com.example.empty", "session-1", FakeTooledPlugin())

        assertEquals(emptySet(), registry.mcpCapablePluginsFlow.value.pluginIdsFor("session-1"))
    }

    @Test
    fun `clear empties the capable set`() {
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))

        registry.clear()

        assertEquals(emptyMap(), registry.mcpCapablePluginsFlow.value.toolsBySessionAndPlugin)
    }

    @Test
    fun `a plugin command that throws answers with an error result naming the plugin`() = runBlocking {
        val plugin = ThrowingToolPlugin()
        val registry = McpToolRegistry(
            mock<PluginInstanceService> { every { getPluginInstanceForSession("com.example.a", "session-1") } returns plugin },
            FakeAiOperatedUiTargetsService(),
        )
        registry.register("com.example.a", "session-1", plugin)

        val result = checkNotNull(registry.dispatch("a.boom", mapOf("sessionId" to JsonPrimitive("session-1"))))

        assertEquals(true, result.isError)
        assertEquals("the tool of plugin 'com.example.a' failed: java.lang.IllegalStateException: command boom", errorOf(result))
    }

    @Test
    fun `a plugin command rejecting its arguments answers with an error result`() = runBlocking {
        val plugin = ThrowingToolPlugin()
        val registry = McpToolRegistry(
            mock<PluginInstanceService> { every { getPluginInstanceForSession("com.example.a", "session-1") } returns plugin },
            FakeAiOperatedUiTargetsService(),
        )
        registry.register("com.example.a", "session-1", plugin)

        val result = checkNotNull(registry.dispatch("a.rejects", mapOf("sessionId" to JsonPrimitive("session-1"))))

        assertEquals(true, result.isError)
        assertEquals("count must be positive", errorOf(result))
    }

    @Test
    fun `pluginIdFor resolves the owner of a tool for a session`() {
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))

        assertEquals("com.example.a", registry.pluginIdFor("a.greet", "session-1"))
        assertEquals(null, registry.pluginIdFor("a.greet", "session-2"))
        assertEquals(null, registry.pluginIdFor("nope", "session-1"))
    }

    @Test
    fun `a plugin tool called without a sessionId answers with an error naming the sessions it runs in`() = runBlocking {
        registry.register("com.example.a", "session-2", FakeTooledPlugin("a.greet"))
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))

        val error = errorOf(checkNotNull(registry.dispatch("a.greet", emptyMap())))

        assertContains(error, "'sessionId' is required")
        assertContains(error, "session-1, session-2")
    }

    @Test
    fun `a plugin tool called in a session it is not offered in answers with an error naming the sessions it runs in`() = runBlocking {
        registry.register("com.example.a", "session-1", FakeTooledPlugin("a.greet"))

        val error = errorOf(checkNotNull(registry.dispatch("a.greet", mapOf("sessionId" to JsonPrimitive("session-9")))))

        assertContains(error, "'a.greet' is not available in session 'session-9'")
        assertContains(error, "session-1")
    }

    @Test
    fun `a plugin command's marked block is reported for the plugin instance it runs in`() = runBlocking {
        val aiOperatedUiTargetsService = FakeAiOperatedUiTargetsService()
        val plugin = ScreenTappingPlugin()
        val registry = McpToolRegistry(
            pluginInstanceService = mock<PluginInstanceService> {
                every { getPluginInstanceForSession("com.example.a", "session-1") } returns plugin
            },
            aiOperatedUiTargetsService = aiOperatedUiTargetsService,
        )
        registry.register("com.example.a", "session-1", plugin)

        registry.dispatch("a.tap", mapOf("sessionId" to JsonPrimitive("session-1")))

        assertEquals(listOf("com.example.a/session-1 started [screen]", "com.example.a/session-1 ended [screen]"), aiOperatedUiTargetsService.reports)
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
private class ScreenTappingPlugin :
    JetWhaleHostPlugin(),
    JetWhaleMcpCapablePlugin {

    override val mcpCommands: List<JetWhaleMcpCommand> = listOf(
        object : JetWhaleMcpCommand() {
            override val name = "a.tap"
            override val description = "Taps the screen"
            override suspend fun execute(arguments: JetWhaleMcpArguments): String = markingAiOperationOn("screen") { "ok" }
        },
    )
}

@OptIn(ExperimentalJetWhaleApi::class)
private class FakeTooledPlugin(private vararg val toolNames: String) :
    JetWhaleHostPlugin(),
    JetWhaleMcpCapablePlugin {

    override val mcpCommands: List<JetWhaleMcpCommand> = toolNames.map { toolName ->
        object : JetWhaleMcpCommand() {
            override val name = toolName
            override val description = "Fake tool for testing"
            override suspend fun execute(arguments: JetWhaleMcpArguments): String = "ok"
        }
    }
}

@OptIn(ExperimentalJetWhaleApi::class)
private class ThrowingToolPlugin :
    JetWhaleHostPlugin(),
    JetWhaleMcpCapablePlugin {
    override val mcpCommands: List<JetWhaleMcpCommand> = listOf(
        object : JetWhaleMcpCommand() {
            override val name = "a.boom"
            override val description = "Throws"
            override suspend fun execute(arguments: JetWhaleMcpArguments): String = error("command boom")
        },
        object : JetWhaleMcpCommand() {
            override val name = "a.rejects"
            override val description = "Rejects its arguments"
            override suspend fun execute(arguments: JetWhaleMcpArguments): String = throw JetWhaleMcpArgumentException("count must be positive")
        },
    )
}

private fun errorOf(result: CallToolResult): String = Json.parseToJsonElement((result.content.single() as TextContent).text).jsonObject.getValue("error").jsonPrimitive.content

private const val ROUNDS = 200
private const val THREADS = 8
