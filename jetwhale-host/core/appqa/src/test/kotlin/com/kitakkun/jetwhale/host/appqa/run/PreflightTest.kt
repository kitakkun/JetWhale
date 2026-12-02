package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.record.PreflightCheckRecord
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.NodeActionRequest
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.RequestLog
import com.kitakkun.jetwhale.host.appqa.target.RequestMark
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PreflightTest {
    private val config = assertNotNull(AppQaConfigReader().read(null).value)
    private val runDirectory: Path = Files.createTempDirectory("preflight-test")

    @Test
    fun `a plugin missing on one actor blocks only the items that use that actor`() = runTest {
        val loaded = twoActorScenario()
        val preflight = preflightWith(binder = { bindings -> bound(bindings.keys) }, offeredOnlyIn = setOf("session-alice"))

        val result = preflight.runChecks(listOf(loaded))

        val blockedItemIds = loaded.scenario.items.filter { item -> result.blockers.any { it.blocks("chat", item) } }.map(ScenarioItem::id)
        assertEquals(listOf("bob-reads"), blockedItemIds)
        assertEquals(listOf("plugin:com.kitakkun.jetwhale.semantics@bob"), result.records.filterNot(PreflightCheckRecord::passed).map(PreflightCheckRecord::name))
    }

    @Test
    fun `ambiguous actors block only that scenario's items`() = runTest {
        val loaded = twoActorScenario()
        val preflight = preflightWith(binder = { ActorBindingResult.Ambiguous("two sessions match alice") }, offeredOnlyIn = emptySet())

        val result = preflight.runChecks(listOf(loaded))

        assertEquals(listOf("actors:chat"), result.records.filterNot(PreflightCheckRecord::passed).map(PreflightCheckRecord::name))
        assertEquals(false, result.blockers.any { it.blocks("another-scenario", loaded.scenario.items.first()) })
    }

    private fun preflightWith(binder: ActorBinder, offeredOnlyIn: Set<String>): Preflight {
        val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = emptyMap())
        val services = ExternalServices(runDirectory.toFile())
        return Preflight(
            config = config,
            configText = "",
            binder = binder,
            operationRunner = OperationRunner(
                ops = emptyMap(),
                services = services,
                resolver = resolver,
                masker = EvidenceMasker(config.masking, resolver::resolvedSecrets),
                guard = EnvironmentGuard(allowedHosts = null, enabled = true),
                commandsAllowed = false,
                defaultTimeoutMillis = 1_000,
            ),
            fixes = FakePreflightFixes(offeredOnlyIn),
            services = services,
            commandsAllowed = false,
            runDirectory = runDirectory,
            runId = "run-1",
        )
    }

    private fun bound(actors: Set<String>) = ActorBindingResult.Bound(
        actors = BoundActors(
            targets = actors.associateWith { NothingTarget },
            sessionIds = actors.associateWith { "session-$it" },
            bindings = actors.associateWith { ActorBinding(appName = null, sessionName = it, deviceName = null, deviceId = null, deviceSerial = null, androidPackage = null, requires = emptyList()) },
            unboundActors = emptySet(),
            capabilities = emptyMap(),
        ),
        environment = emptyMap(),
    )

    private fun twoActorScenario(): LoadedScenario {
        val document = Json.parseToJsonElement(
            """
            {"formatVersion": 1, "id": "chat", "title": "Chat", "actors": {"alice": {"sessionName": "alice"}, "bob": {"sessionName": "bob"}},
             "items": [
               {"id": "alice-sends", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"on": "alice", "do": {"node": {"testTag": "send"}, "action": "Click"}, "expect": [{"on": "alice", "node": {"testTag": "sent"}}]}]},
               {"id": "bob-reads", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"on": "bob", "expect": [{"on": "bob", "node": {"testTag": "message"}}]}]}
             ]}
            """.trimIndent(),
        )
        val scenario = assertNotNull(ScenarioReader(ProjectVocabulary(states = emptyMap(), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)).read(document).value)
        val itemJson = ((document as JsonObject)["items"] as JsonArray).associateBy { ((it as JsonObject)["id"] as JsonPrimitive).content }
        return LoadedScenario(scenario, runDirectory.resolve("chat.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = itemJson)
    }

    private class FakePreflightFixes(private val sessionIdsOfferingTools: Set<String>) : PreflightFixes {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = sessionId in sessionIdsOfferingTools

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = null

        override suspend fun addActiveRun(runId: String) = Unit

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun restoreAdbReverse(deviceSerial: String, services: ExternalServices): String? = null
    }

    private object NothingTarget : ScenarioTarget {
        override suspend fun capabilities(): Set<String> = emptySet()
        override suspend fun describeEnvironment(): JsonObject = JsonObject(emptyMap())
        override suspend fun captureNodeTree(): NodeTreeCapture = NodeTreeCapture.Unavailable("none")
        override suspend fun performNodeAction(node: TargetNode, action: NodeActionRequest): TargetResult = TargetResult.Refused("none")
        override suspend fun tap(x: Int, y: Int): TargetResult = TargetResult.Refused("none")
        override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int?): TargetResult = TargetResult.Refused("none")
        override suspend fun typeText(text: String): TargetResult = TargetResult.Refused("none")
        override suspend fun pressButton(button: String): TargetResult = TargetResult.Refused("none")
        override suspend fun callTool(tool: String, arguments: JsonObject): TargetResult = TargetResult.Refused("none")
        override suspend fun markRequests(): RequestMark = RequestMark(afterId = null, sinceEpochMillis = 0)
        override suspend fun requestsSince(mark: RequestMark): RequestLog = RequestLog.Unavailable("none")
        override suspend fun startVideo(): TargetResult = TargetResult.Refused("none")
        override suspend fun stopVideo(destination: Path): Path? = null
        override suspend fun collectEvidence(fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = emptyList()
        override suspend fun restoreHostState(): List<String> = emptyList()
    }
}
