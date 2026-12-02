package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.run.ExternalServices
import com.kitakkun.jetwhale.host.appqa.run.PreflightFixes
import com.kitakkun.jetwhale.host.appqa.scenario.DEFAULT_ACTOR
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.EvidenceCollector
import com.kitakkun.jetwhale.host.appqa.target.PluginToolCaller
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.SessionTransportSecurity
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleAppMetadata
import com.kitakkun.jetwhale.protocol.negotiation.JetWhalePluginInfo
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ScenarioRunFactoryTest {
    private val projectDirectory: Path = Files.createTempDirectory("scenario-run-factory-test").also { Files.createDirectories(it.resolve(".jetwhale/app-qa")) }
    private val project = AppQaProject(projectDirectory)
    private val config = assertNotNull(
        AppQaConfigReader().read(
            Json.parseToJsonElement(
                """
                {"formatVersion": 1, "actors": {"phone": {"appName": "Demo", "deviceSerial": "emulator-5554", "androidPackage": "com.example.app"}, "admin": {"appName": "Admin"}},
                 "states": {"home": {"recipe": [{"tool": "com.example.app.reset"}]}}}
                """.trimIndent(),
            ),
        ).value,
    )
    private val toolCaller = RecordingToolCaller()
    private val sessionLocks = RunSessionLocks()
    private val factory = ScenarioRunFactory(
        debugSessionRepository = SingleDebugSessionRepository(SESSION_ID),
        toolCaller = toolCaller,
        evidenceCollector = EmptyEvidenceCollector,
        preflightFixes = PluginsOnPreflightFixes(),
        sessionLocks = sessionLocks,
    )

    @Test
    fun `a step on a session another run holds is refused`() = runTest {
        sessionLocks.tryHold(listOf(SESSION_ID), runId = "a-run")

        val result = factory.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = toolStep("com.example.app.listThings"))

        assertIs<OutsideRunResult.Refused>(result)
        assertEquals(emptyList(), toolCaller.calls)
    }

    @Test
    fun `a step calls its tool on the session and answers with the tool's output`() = runTest {
        val result = assertIs<OutsideRunResult.StepDone>(factory.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = toolStep("com.example.app.listThings")))

        assertEquals(listOf(SESSION_ID to "com.example.app.listThings"), toolCaller.appToolCalls)
        assertEquals(TOOL_OUTPUT, result.stepResult.actionOutput)
    }

    @Test
    fun `a state runs its recipe on the session`() = runTest {
        val result = factory.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = OutsideRunAction.State(StateRef(on = DEFAULT_ACTOR, state = "home", args = emptyMap())))

        assertTrue(assertIs<OutsideRunResult.StateDone>(result).outcome.record.reached)
        assertEquals(listOf(SESSION_ID to "com.example.app.reset"), toolCaller.appToolCalls)
    }

    @Test
    fun `a step turns on the Semantics plugin and the plugin of the tool it calls when they are off, and says so`() = runTest {
        val factoryWithPluginsOff = ScenarioRunFactory(SingleDebugSessionRepository(SESSION_ID), toolCaller, EmptyEvidenceCollector, PluginsOffPreflightFixes(), sessionLocks)

        val result = assertIs<OutsideRunResult.StepDone>(factoryWithPluginsOff.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = toolStep("com.example.app.listThings")))

        assertEquals(listOf("enabled com.kitakkun.jetwhale.semantics", "enabled com.example.app"), result.hostChanges)
    }

    @Test
    fun `a built-in state takes the device and package from the config's actor that matches the session`() = runTest {
        val result = factory.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = OutsideRunAction.State(StateRef(on = DEFAULT_ACTOR, state = "jetwhale.launchApp", args = emptyMap())))

        val stateRunRecord = assertIs<OutsideRunResult.StateDone>(result).outcome.record
        assertContains(stateRunRecord.detail, "Run project commands")
    }

    private fun toolStep(tool: String) = OutsideRunAction.Step(
        ScenarioStep(
            on = DEFAULT_ACTOR,
            action = StepAction.CallTool(tool = tool, arguments = JsonObject(emptyMap())),
            until = null,
            expectations = emptyList(),
            captures = emptyList(),
            timeoutMillis = null,
            note = null,
        ),
    )

    private class RecordingToolCaller : PluginToolCaller {
        val calls = mutableListOf<Pair<String, String>>()

        /** The calls to the app's own tools, leaving out the request-log reads every step makes. */
        val appToolCalls: List<Pair<String, String>> get() = calls.filter { (_, tool) -> tool.startsWith("com.example.app.") }

        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult {
            calls += sessionId to tool
            return TargetResult.Done(TOOL_OUTPUT)
        }
    }

    private class SingleDebugSessionRepository(sessionId: String) : DebugSessionRepository {
        private val session = DebugSession(
            id = sessionId,
            name = "app",
            isActive = true,
            transportSecurity = SessionTransportSecurity.LOOPBACK,
            installedPlugins = persistentListOf<JetWhalePluginInfo>(),
            appName = "Demo",
        )

        override val debugSessionsFlow: Flow<ImmutableList<DebugSession>> = flowOf(persistentListOf(session))

        override suspend fun registerDebugSession(
            sessionId: String,
            sessionName: String?,
            transportSecurity: SessionTransportSecurity,
            installedPlugins: List<JetWhalePluginInfo>,
            appMetadata: JetWhaleAppMetadata,
        ) = Unit

        override fun unregisterDebugSession(sessionId: String) = Unit

        override fun markAllSessionsInactive() = Unit
    }

    private object EmptyEvidenceCollector : EvidenceCollector {
        override suspend fun collect(sessionIds: List<String>, deviceIds: List<String>, fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = emptyList()
    }

    private open class PluginsOnPreflightFixes : PreflightFixes {
        override suspend fun addActiveRun(runId: String) = Unit

        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = null

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun restoreAdbReverse(deviceSerial: String, services: ExternalServices): String? = null
    }

    private class PluginsOffPreflightFixes : PluginsOnPreflightFixes() {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = false

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String = "enabled $pluginId"
    }
}

private const val SESSION_ID = "session-1"
private val TOOL_OUTPUT = JsonObject(mapOf("things" to JsonPrimitive(3)))
