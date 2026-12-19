package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.RunRecordStore
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.DEFAULT_ACTOR
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ScenarioRunnerTest {
    private val runDirectory: Path = Files.createTempDirectory("jetwhale-scenario-runner-test")

    @Test
    fun `items left when the run's wall budget runs out are blocked, naming the budget`() = runBlocking<Unit> {
        val config = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "budgets": {"runWallMillis": 1000}}""")).value)
        val scenario = assertNotNull(ScenarioReader(VOCABULARY).read(Json.parseToJsonElement(SCENARIO_JSON)).value)
        val store = RunRecordStore(runDirectory, runRecord(scenario.items.map { pendingItemRecord("budget", it, plan = emptyList(), itemSha256 = "", sourceFileSha256 = emptyMap()) }))
        val launcher = RecordingActorLauncher(actorsWithLaunch = emptySet(), launchSucceeds = true)
        val binder = ActorBinder { actors -> boundTo(FakeScenarioTarget(), "session-1", actors) }

        scenarioRunner(config, store, binder, launcher).run(listOf(LoadedScenario(scenario, runDirectory.resolve("budget.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = emptyMap())))

        val lastItemRecord = store.recordFlow.value.items.last()
        assertEquals(ItemOutcome.Blocked, lastItemRecord.outcome)
        assertEquals("budget: the run ran past 1 s", lastItemRecord.blockedReason)
        assertEquals(listOf("run wall time: 1 s"), store.recordFlow.value.features.budgetsHit)
    }

    @Test
    fun `an actor whose app crashed is launched again before its next item, which then runs on the new session`() = runBlocking<Unit> {
        val launcher = RecordingActorLauncher(actorsWithLaunch = setOf(DEFAULT_ACTOR), launchSucceeds = true)
        val crashingTarget = CrashingOnTapTarget()
        val relaunchedTarget = HomeShownTarget()
        val binder = ActorBinder { actors ->
            when {
                launcher.launchedActors.isNotEmpty() -> boundTo(relaunchedTarget, "session-2", actors)
                crashingTarget.isSessionConnected() -> boundTo(crashingTarget, "session-1", actors)
                else -> unbound(actors)
            }
        }

        val runRecord = runCrashScenario(binder, launcher, laterItemCount = 1)

        assertEquals(listOf(ItemOutcome.Failed, ItemOutcome.Passed), runRecord.items.map(ItemRecord::outcome))
        val actorRebind = runRecord.actorRebinds.single()
        assertEquals(listOf("session-1", "session-2", "started app-app"), listOf(actorRebind.endedSessionId, actorRebind.sessionId, actorRebind.launchSummary))
    }

    @Test
    fun `an actor whose app crashed and that has no launch blocks every later item that uses it, saying why`() = runBlocking<Unit> {
        val launcher = RecordingActorLauncher(actorsWithLaunch = emptySet(), launchSucceeds = true)
        val crashingTarget = CrashingOnTapTarget()
        val binder = ActorBinder { actors -> if (crashingTarget.isSessionConnected()) boundTo(crashingTarget, "session-1", actors) else unbound(actors) }

        val runRecord = runCrashScenario(binder, launcher, laterItemCount = 2)

        assertEquals(listOf(ItemOutcome.Failed, ItemOutcome.Blocked, ItemOutcome.Blocked), runRecord.items.map(ItemRecord::outcome))
        assertEquals("session: app's session ended; no other session matches app, and the config gives app no launch to start its app again", runRecord.items.last().blockedReason)
        assertEquals(null, runRecord.actorRebinds.single().sessionId)
    }

    /** Runs an item whose tap crashes the app, then [laterItemCount] items that check the home screen. */
    private suspend fun runCrashScenario(binder: ActorBinder, launcher: ActorLauncher, laterItemCount: Int): RunRecord {
        val config = assertNotNull(AppQaConfigReader().read(Json.parseToJsonElement("""{"formatVersion": 1, "budgets": {"rebindMillis": 5000}}""")).value)
        val laterItemsJson = (1..laterItemCount).joinToString { index ->
            """{"id": "home-shows-$index", "title": "t", "intent": "i", "source": [{"pr": "x"}], "steps": [{"expect": [{"node": {"testTag": "home"}}], "timeoutMillis": 300}]}"""
        }
        val scenario = assertNotNull(
            ScenarioReader(VOCABULARY).read(
                Json.parseToJsonElement(
                    """
                    {"formatVersion": 1, "id": "crash", "title": "Crash", "items": [
                      {"id": "tap-crashes", "title": "t", "intent": "i", "source": [{"pr": "x"}],
                       "steps": [{"do": {"tap": {"x": 1, "y": 1}}, "expect": [{"node": {"testTag": "home"}}], "timeoutMillis": 300}]},
                      $laterItemsJson
                    ]}
                    """.trimIndent(),
                ),
            ).value,
        )
        val store = RunRecordStore(runDirectory, runRecord(scenario.items.map { pendingItemRecord("crash", it, plan = emptyList(), itemSha256 = "", sourceFileSha256 = emptyMap()) }))

        scenarioRunner(config, store, binder, launcher).run(listOf(LoadedScenario(scenario, runDirectory.resolve("crash.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = emptyMap())))

        return store.recordFlow.value
    }

    private fun scenarioRunner(config: AppQaConfig, store: RunRecordStore, binder: ActorBinder, launcher: ActorLauncher): ScenarioRunner {
        val runParts = UnconfiguredRunParts(runDirectory)
        return ScenarioRunner(
            config = config,
            store = store,
            preflight = preflightWith(binder, launcher, config),
            itemRunner = runParts.itemRunnerWithFlakyRetry(runParts.stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0, feedbackMillis = 1)),
            actorRebinder = ActorRebinder(binder = binder, actorLauncher = launcher, preflightFixes = EveryToolOfferedPreflightFixes, states = emptyMap(), rebindMillis = config.budgets.rebindMillis),
            runDirectory = runDirectory,
            itemIds = null,
            declaredCapabilities = emptySet(),
        )
    }

    private fun preflightWith(binder: ActorBinder, launcher: ActorLauncher, config: AppQaConfig): Preflight {
        val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = emptyMap())
        val services = ExternalServices(runDirectory.toFile())
        return Preflight(
            config = config,
            configText = "",
            binder = binder,
            operationRunner = OperationRunner(ops = emptyMap(), services = services, resolver = resolver, masker = EvidenceMasker(config.masking, resolver::resolvedSecrets), guard = EnvironmentGuard(allowedHosts = null, enabled = false), commandsAllowed = false, defaultTimeoutMillis = 1_000),
            fixes = EveryToolOfferedPreflightFixes,
            actorLauncher = launcher,
            services = services,
            resolver = resolver,
            masker = EvidenceMasker(config.masking, resolver::resolvedSecrets),
            commandsAllowed = false,
            runDirectory = runDirectory,
            runId = "run-1",
        )
    }

    private fun boundTo(target: ScenarioTarget, sessionId: String, actors: Map<String, ActorBinding>) = ActorBindingResult.Bound(
        BoundActors(targets = actors.mapValues { target }, sessionIds = actors.mapValues { sessionId }, bindings = actors, unboundActors = emptySet(), capabilities = emptyMap()),
    )

    private fun unbound(actors: Map<String, ActorBinding>) = ActorBindingResult.Bound(
        BoundActors(targets = emptyMap(), sessionIds = emptyMap(), bindings = actors, unboundActors = actors.keys, capabilities = emptyMap()),
    )

    /** An app that shows its home screen until it is tapped, which crashes it: its session ends and its tree can no longer be read. */
    private class CrashingOnTapTarget : FakeScenarioTarget() {
        private var isConnected = true

        override suspend fun isSessionConnected(): Boolean = isConnected

        override suspend fun tap(x: Int, y: Int): TargetResult {
            isConnected = false
            return super.tap(x, y)
        }

        override suspend fun captureNodeTree(): NodeTreeCapture = if (isConnected) HOME_TREE else NodeTreeCapture.Unavailable("'getNodeTree' is not offered in session 'session-1'")
    }

    private class HomeShownTarget : FakeScenarioTarget() {
        override suspend fun captureNodeTree(): NodeTreeCapture = HOME_TREE
    }

    private fun runRecord(items: List<ItemRecord>) = RunRecord(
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

    private object EveryToolOfferedPreflightFixes : PreflightFixes {
        override suspend fun addActiveRun(runId: String) = Unit

        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun enablePluginForRun(pluginId: String, sessionId: String, probeTool: String, runId: String): String? = null

        override suspend fun enablePlugin(pluginId: String, sessionId: String, probeTool: String): String? = null

        override suspend fun restorePlugins(runId: String): List<String> = emptyList()

        override suspend fun addAdbReverse(deviceSerial: String, services: ExternalServices): AdbReverse? = null

        override suspend fun removeAdbReverse(reverse: AdbReverse, services: ExternalServices): Boolean = false

        override suspend fun isAndroidPackageInstalled(deviceSerial: String, androidPackage: String, services: ExternalServices): Boolean? = null
    }
}

private val HOME_TREE = NodeTreeCapture.Captured(roots = listOf(targetNode(id = "r/1", testTag = "home")), json = JsonArray(emptyList()))

private val VOCABULARY = ProjectVocabulary(states = emptyMap(), ops = emptyMap(), accounts = emptyMap(), nodeActions = ScenarioReader.APP_NODE_ACTIONS)

/** The first item waits out its step timeout on a node that never appears, twice with the flaky retry. */
private val SCENARIO_JSON = """
    {"formatVersion": 1, "id": "budget", "title": "Budget", "items": [
      {"id": "slow", "title": "t", "intent": "i", "source": [{"pr": "x"}],
       "steps": [{"expect": [{"node": {"testTag": "never"}}], "timeoutMillis": 1200}]},
      {"id": "next", "title": "t", "intent": "i", "source": [{"pr": "x"}],
       "steps": [{"expect": [{"node": {"testTag": "never"}}]}]}
    ]}
""".trimIndent()
