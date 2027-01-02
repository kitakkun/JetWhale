package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.RunRecordStore
import com.kitakkun.jetwhale.host.appqa.run.AdbReverse
import com.kitakkun.jetwhale.host.appqa.run.ExternalServices
import com.kitakkun.jetwhale.host.appqa.run.PreflightFixes
import com.kitakkun.jetwhale.host.appqa.run.pendingItemRecord
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.DEFAULT_ACTOR
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.SkipReason
import com.kitakkun.jetwhale.host.appqa.scenario.StateRef
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.target.AppScenarioTarget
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
import kotlinx.serialization.json.JsonArray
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
                 "states": {"home": {"recipe": [{"tool": "com.example.app.reset"}]}}, "steps": {"uiQuietMillis": 0}}
                """.trimIndent(),
            ),
        ).value,
    )
    private val toolCaller = RecordingToolCaller()
    private val sessionLocks = RunSessionLocks()
    private val factory = ScenarioRunFactory(
        debugSessionRepository = SingleDebugSessionRepository(SESSION_ID, appPlatform = null),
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
        val factoryWithPluginsOff = ScenarioRunFactory(SingleDebugSessionRepository(SESSION_ID, appPlatform = null), toolCaller, EmptyEvidenceCollector, PluginsOffPreflightFixes(), sessionLocks)

        val result = assertIs<OutsideRunResult.StepDone>(factoryWithPluginsOff.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = toolStep("com.example.app.listThings")))

        assertEquals(listOf("enabled com.kitakkun.jetwhale.semantics", "enabled com.example.app"), result.hostChanges)
    }

    @Test
    fun `a device gesture has Mirror list its devices before it taps`() = runTest {
        val result = factory.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = OutsideRunAction.Step(tapStep()))

        assertIs<OutsideRunResult.StepDone>(result)
        val mirrorToolCalls = toolCaller.calls.map { it.second }.filter { it.startsWith("com.kitakkun.jetwhale.mirror.") }
        assertEquals(listOf("com.kitakkun.jetwhale.mirror.listDevices", "com.kitakkun.jetwhale.mirror.tap"), mirrorToolCalls)
    }

    @Test
    fun `a device gesture on a device Mirror does not list is refused`() = runTest {
        val factoryListingAnotherDevice = ScenarioRunFactory(SingleDebugSessionRepository(SESSION_ID, appPlatform = null), MirrorListingToolCaller(listedDeviceSerial = "emulator-5556"), EmptyEvidenceCollector, PluginsOnPreflightFixes(), sessionLocks)

        val result = factoryListingAnotherDevice.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = OutsideRunAction.Step(tapStep()))

        assertContains(assertIs<OutsideRunResult.Refused>(result).reason, "Mirror lists no device 'emulator-5554'")
    }

    @Test
    fun `a built-in state takes the device and package from the config's actor that matches the session`() = runTest {
        val result = factory.runOutsideRunAction(project, config, SESSION_ID, commandsAllowed = false, action = OutsideRunAction.State(StateRef(on = DEFAULT_ACTOR, state = "jetwhale.launchApp", args = emptyMap())))

        val stateRunRecord = assertIs<OutsideRunResult.StateDone>(result).outcome.record
        assertContains(stateRunRecord.detail, "Run project commands")
    }

    @Test
    fun `a binding that requires a platform matches only a session whose app reports it, or reports none`() {
        val binding = ActorBinding(appName = "Demo", sessionName = null, deviceName = null, deviceId = null, deviceSerial = "emulator-5554", androidPackage = null, requires = listOf("platform:android"))

        assertEquals(
            listOf(false, true, true),
            listOf("desktop", "android", null).map { appPlatform -> binding.matchesSession(debugSessionOn(appPlatform)) },
        )
    }

    @Test
    fun `the items of an actor whose platform no session reports are skipped, not blocked`() = runTest {
        val itemRecord = runOnlyItemOf(PHONE_SCENARIO_JSON, appPlatform = "desktop", declaredCapabilities = setOf("platform:android"), toolCaller = toolCaller)

        assertEquals(ItemOutcome.Skipped to SkipReason.PlatformUnavailable.wireName, itemRecord.outcome to itemRecord.skipReason)
    }

    @Test
    fun `an item runs on the platform its actor's app reports, not on a declared one`() = runTest {
        val itemRecord = runOnlyItemOf(DESK_SCENARIO_JSON, appPlatform = "desktop", declaredCapabilities = setOf("platform:android"), toolCaller = toolCaller)

        assertEquals(listOf("desktop"), itemRecord.platforms)
    }

    @Test
    fun `an item that taps a device Mirror does not list is blocked by preflight`() = runTest {
        val unlistedDeviceItemRecord = runOnlyItemOf(PHONE_SCENARIO_JSON, appPlatform = "android", declaredCapabilities = emptySet(), toolCaller = MirrorListingToolCaller(listedDeviceSerial = "emulator-5556"))
        val listedDeviceItemRecord = runOnlyItemOf(PHONE_SCENARIO_JSON, appPlatform = "android", declaredCapabilities = emptySet(), toolCaller = MirrorListingToolCaller(listedDeviceSerial = "emulator-5554"))

        assertEquals(listOf(true, false), listOf(unlistedDeviceItemRecord, listedDeviceItemRecord).map { it.blockedReason == "preflight: device:emulator-5554@phone" })
    }

    /** Runs a scenario of one item against the one session, whose app reports [appPlatform], and returns that item's record. */
    private suspend fun runOnlyItemOf(scenarioJson: String, appPlatform: String?, declaredCapabilities: Set<String>, toolCaller: PluginToolCaller): ItemRecord {
        val scenarioFile = Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("scenario.json"), scenarioJson)
        val loadedScenario = assertNotNull(project.readScenarios(listOf(scenarioFile), config, previousRunDirectory = null).scenarios.singleOrNull())
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))
        val store = RunRecordStore(runDirectory, runRecordOf(loadedScenario.scenario.items.map { pendingItemRecord(loadedScenario.scenario.id, it, plan = emptyList(), itemSha256 = "", sourceFileSha256 = emptyMap()) }))
        val factory = ScenarioRunFactory(SingleDebugSessionRepository(SESSION_ID, appPlatform = appPlatform), toolCaller, EmptyEvidenceCollector, PluginsOnPreflightFixes(), sessionLocks)
        val request = RunRequest(scenarioPaths = listOf(scenarioFile), itemIds = null, previousRunDirectory = null, declaredCapabilities = declaredCapabilities, commandsAllowed = false)

        factory.create(config, project, store, runDirectory, request).run(listOf(loadedScenario))

        return store.recordFlow.value.items.single()
    }

    @Test
    fun `an app's target offers the platform its app reports as a capability`() = runTest {
        val target = AppScenarioTarget(debugSessionOn("android"), deviceSerial = null, toolCaller = toolCaller, evidenceCollector = EmptyEvidenceCollector, debugSessionRepository = SingleDebugSessionRepository(SESSION_ID, appPlatform = "android"))

        assertTrue("platform:android" in target.capabilities())
    }

    private fun debugSessionOn(appPlatform: String?) = DebugSession(
        id = SESSION_ID,
        name = "app",
        isActive = true,
        transportSecurity = SessionTransportSecurity.LOOPBACK,
        installedPlugins = persistentListOf(),
        appName = "Demo",
        appPlatform = appPlatform,
    )

    private fun runRecordOf(items: List<ItemRecord>) = RunRecord(
        schemaVersion = 1,
        runId = "run-1",
        phase = RunPhase.Preflight,
        startedAtEpochMillis = 0,
        finishedAtEpochMillis = null,
        scenarios = emptyList(),
        environment = EnvironmentSection(hostVersion = "0", actors = emptyMap(), capabilities = emptyList(), guard = ""),
        features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = items,
        actorRebinds = emptyList(),
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
    )

    private fun toolStep(tool: String) = OutsideRunAction.Step(
        ScenarioStep(
            on = DEFAULT_ACTOR,
            action = StepAction.CallTool(tool = tool, arguments = JsonObject(emptyMap())),
            actionRunCount = 1,
            until = null,
            expectations = emptyList(),
            captures = emptyList(),
            timeoutMillis = null,
            note = null,
        ),
    )

    private fun tapStep() = ScenarioStep(
        on = DEFAULT_ACTOR,
        action = StepAction.TapPoint(x = 10, y = 10),
        actionRunCount = 1,
        until = null,
        expectations = emptyList(),
        captures = emptyList(),
        timeoutMillis = null,
        note = null,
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

    /** Answers Mirror's device list with one device, and any other tool with [TOOL_OUTPUT]. */
    private class MirrorListingToolCaller(private val listedDeviceSerial: String) : PluginToolCaller {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult = TargetResult.Done(
            if (tool.endsWith(".listDevices")) JsonObject(mapOf("devices" to JsonArray(listOf(JsonObject(mapOf("deviceId" to JsonPrimitive(listedDeviceSerial))))))) else TOOL_OUTPUT,
        )
    }

    private class SingleDebugSessionRepository(sessionId: String, appPlatform: String?) : DebugSessionRepository {
        private val session = DebugSession(
            id = sessionId,
            name = "app",
            isActive = true,
            transportSecurity = SessionTransportSecurity.LOOPBACK,
            installedPlugins = persistentListOf<JetWhalePluginInfo>(),
            appName = "Demo",
            appPlatform = appPlatform,
        )

        override val debugSessionsFlow: Flow<ImmutableList<DebugSession>> = flowOf(persistentListOf(session))

        override suspend fun registerDebugSession(
            sessionId: String,
            sessionName: String?,
            transportSecurity: SessionTransportSecurity,
            installedPlugins: List<JetWhalePluginInfo>,
            appMetadata: JetWhaleAppMetadata,
            appPlatform: String?,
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

        override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse? = null

        override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = false

        override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean? = null
    }

    private class PluginsOffPreflightFixes : PluginsOnPreflightFixes() {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = false

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String = "enabled $pluginId"
    }
}

private const val SESSION_ID = "session-1"
private val TOOL_OUTPUT = JsonObject(mapOf("things" to JsonPrimitive(3)))

/** One Android item: a tap through Mirror on the emulator. */
private val PHONE_SCENARIO_JSON = """
    {"formatVersion": 1, "id": "phone", "title": "Phone",
     "actors": {"phone": {"appName": "Demo", "deviceSerial": "emulator-5554", "requires": ["platform:android"]}},
     "items": [{"id": "tap-counts", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"do": {"tap": {"node": {"testTag": "increment"}}}, "expect": [{"node": {"testTag": "count"}}]}]}]}
""".trimIndent()

/** One item on a session matched by its app's name alone: a click through Semantics. */
private val DESK_SCENARIO_JSON = """
    {"formatVersion": 1, "id": "desk", "title": "Desk",
     "actors": {"desk": {"appName": "Demo"}},
     "items": [{"id": "click-goes", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                "steps": [{"do": {"node": {"testTag": "go"}, "action": "Click"}, "expect": [{"node": {"testTag": "gone"}}]}]}]}
""".trimIndent()
