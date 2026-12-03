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
import com.kitakkun.jetwhale.host.appqa.scenario.ProjectVocabulary
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioReader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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
        val runParts = UnconfiguredRunParts(runDirectory)

        ScenarioRunner(
            config = config,
            store = store,
            preflight = preflightBindingEveryActorTo(FakeScenarioTarget(), config),
            itemRunner = runParts.itemRunnerWithFlakyRetry(runParts.stepExecutor(EvidenceSettings(enabled = false, disabledProviderIds = emptySet(), disabledKinds = emptySet()), uiQuietMillis = 0)),
            runDirectory = runDirectory,
            itemIds = null,
            declaredCapabilities = emptySet(),
        ).run(listOf(LoadedScenario(scenario, runDirectory.resolve("budget.json"), sha256 = "", itemSha256 = emptyMap(), itemJson = emptyMap())))

        val lastItemRecord = store.recordFlow.value.items.last()
        assertEquals(ItemOutcome.Blocked, lastItemRecord.outcome)
        assertEquals("budget: the run ran past 1 s", lastItemRecord.blockedReason)
        assertEquals(listOf("run wall time: 1 s"), store.recordFlow.value.features.budgetsHit)
    }

    private fun preflightBindingEveryActorTo(target: FakeScenarioTarget, config: AppQaConfig): Preflight {
        val resolver = TemplateResolver(environmentVariables = emptyMap(), accounts = emptyMap())
        val services = ExternalServices(runDirectory.toFile())
        val binding = ActorBinding(appName = null, sessionName = null, deviceName = null, deviceId = null, deviceSerial = null, androidPackage = null, requires = emptyList())
        return Preflight(
            config = config,
            configText = "",
            binder = { actors ->
                ActorBindingResult.Bound(
                    BoundActors(targets = actors.mapValues { target }, sessionIds = actors.mapValues { "session-1" }, bindings = actors.mapValues { binding }, unboundActors = emptySet(), capabilities = emptyMap()),
                )
            },
            operationRunner = OperationRunner(ops = emptyMap(), services = services, resolver = resolver, masker = EvidenceMasker(config.masking, resolver::resolvedSecrets), guard = EnvironmentGuard(allowedHosts = null, enabled = false), commandsAllowed = false, defaultTimeoutMillis = 1_000),
            fixes = EveryToolOfferedPreflightFixes,
            services = services,
            masker = EvidenceMasker(config.masking, resolver::resolvedSecrets),
            commandsAllowed = false,
            runDirectory = runDirectory,
            runId = "run-1",
        )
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
    }
}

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
