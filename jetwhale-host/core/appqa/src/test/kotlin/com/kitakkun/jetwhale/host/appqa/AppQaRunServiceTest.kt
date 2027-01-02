package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.mcp.GetScenarioRunCommand
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.report.ScenarioReportWriter
import com.kitakkun.jetwhale.host.appqa.run.AdbReverse
import com.kitakkun.jetwhale.host.appqa.run.ExternalServices
import com.kitakkun.jetwhale.host.appqa.run.PreflightFixes
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.EvidenceCollector
import com.kitakkun.jetwhale.host.appqa.target.PluginToolCaller
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import com.kitakkun.jetwhale.host.model.DebugSession
import com.kitakkun.jetwhale.host.model.DebugSessionRepository
import com.kitakkun.jetwhale.host.model.HostVersionInfo
import com.kitakkun.jetwhale.host.model.SessionTransportSecurity
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleAppMetadata
import com.kitakkun.jetwhale.protocol.negotiation.JetWhalePluginInfo
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AppQaRunServiceTest {
    @Test
    fun `a run of a revision keeps it as its copy of the scenario it revises, so keeping the passed item takes the revised one`() = runBlocking<Unit> {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-run-service-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "steps": {"uiQuietMillis": 0}}""")
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(statusTestTag = "status"))
        val previousRunDirectory = Files.createDirectories(project.runsDirectory.resolve("20000101-000000-000"))
        Files.writeString(Files.createDirectories(previousRunDirectory.resolve("scenarios")).resolve("orders.json"), scenarioJson(statusTestTag = "status"))
        val revisionFile = Files.writeString(Files.createDirectories(project.appQaDirectory.resolve("work/revisions")).resolve("orders.json"), scenarioJson(statusTestTag = "order-status"))
        val runService = appQaRunService()
        val request = RunRequest(scenarioPaths = listOf(revisionFile, project.scenariosDirectory), itemIds = null, previousRunDirectory = previousRunDirectory, declaredCapabilities = emptySet(), commandsAllowed = false)

        val start = assertIs<RunStart.Started>(runService.startRun(request))
        val runRecord = runService.awaitRun(start.runId, waitMillis = 30_000)
        val keepingOutcome = ScenarioItemKeeper(project).keepItems(start.runDirectory, listOf("orders/status-shows"), writesRevisions = false)

        assertEquals(listOf(ItemOutcome.Passed), runRecord?.items?.map(ItemRecord::outcome))
        assertEquals(listOf("orders/status-shows"), runRecord?.revision?.changedItems)
        assertEquals(listOf("orders/status-shows"), keepingOutcome.keptFiles.keys.toList())
        assertContains(Files.readString(project.scenariosDirectory.resolve("orders.json")), "order-status")
    }

    @Test
    fun `a run a revision replaces is closed as superseded, so waiting for it returns at once, and its report rendered later keeps it so`() = runBlocking<Unit> {
        val project = projectWithFailingOrdersScenario()
        val runService = appQaRunService()
        val firstRun = assertIs<RunStart.Started>(runService.startRun(ordersRunRequest(project, previousRunDirectory = null)))
        runService.awaitRun(firstRun.runId, waitMillis = 30_000)
        val revisionRun = assertIs<RunStart.Started>(runService.startRun(ordersRevisionRunRequest(project, firstRun.runDirectory)))
        runService.awaitRun(revisionRun.runId, waitMillis = 30_000)
        val diffFile = Files.writeString(project.projectDirectory.resolve("change.diff"), "--- a/docs/guide.md\n+++ b/docs/guide.md\n@@ -1 +1 @@\n-a\n+b\n")

        val firstRunRecord = withTimeout(5_000) { runService.awaitRun(firstRun.runId, waitMillis = 30_000) }
        runService.renderReport(firstRun.runDirectory, diffFile, diffBase = "main")

        assertEquals(RunPhase.Superseded, firstRunRecord?.phase)
        assertEquals(RunPhase.Superseded to true, ScenarioReportWriter.readRunRecord(firstRun.runDirectory).let { it.phase to it.coverage?.checked })
    }

    @Test
    fun `a revision tried on some items leaves the run it revises open, in the host and in its run json`() = runBlocking<Unit> {
        val project = projectWithFailingOrdersScenario()
        val runService = appQaRunService()
        val firstRun = assertIs<RunStart.Started>(runService.startRun(ordersRunRequest(project, previousRunDirectory = null)))
        runService.awaitRun(firstRun.runId, waitMillis = 30_000)

        val partialRevisionRun = assertIs<RunStart.Started>(runService.startRun(ordersRevisionRunRequest(project, firstRun.runDirectory).copy(itemIds = setOf("orders/status-shows"))))
        runService.awaitRun(partialRevisionRun.runId, waitMillis = 30_000)

        assertEquals(RunPhase.Evaluating, runService.awaitRun(firstRun.runId, waitMillis = 0)?.phase)
        assertEquals(RunPhase.Evaluating, ScenarioReportWriter.readRunRecord(firstRun.runDirectory).phase)
    }

    @Test
    fun `a run an earlier host process ran is closed as superseded in its run json when a revision replaces it`() = runBlocking<Unit> {
        val project = projectWithFailingOrdersScenario()
        val earlierHostRunService = appQaRunService()
        val firstRun = assertIs<RunStart.Started>(earlierHostRunService.startRun(ordersRunRequest(project, previousRunDirectory = null)))
        earlierHostRunService.awaitRun(firstRun.runId, waitMillis = 30_000)
        val runService = appQaRunService()

        val revisionRun = assertIs<RunStart.Started>(runService.startRun(ordersRevisionRunRequest(project, firstRun.runDirectory)))
        runService.awaitRun(revisionRun.runId, waitMillis = 30_000)

        assertEquals(RunPhase.Superseded, ScenarioReportWriter.readRunRecord(firstRun.runDirectory).phase)
    }

    @Test
    fun `a click that changes nothing on the app's screen is among the observations getScenarioRun gives, though its item passed`() = runBlocking<Unit> {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-run-service-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "steps": {"uiQuietMillis": 0, "feedbackMillis": 100}}""")
        Files.writeString(
            Files.createDirectories(project.scenariosDirectory).resolve("orders.json"),
            scenarioJson(statusTestTag = "order-status").replace("\"steps\": [{\"expect\"", "\"steps\": [{\"do\": {\"node\": {\"testTag\": \"order-status\"}, \"action\": \"Click\"}, \"expect\""),
        )
        val runService = appQaRunService()
        val start = assertIs<RunStart.Started>(runService.startRun(ordersRunRequest(project, previousRunDirectory = null)))
        runService.awaitRun(start.runId, waitMillis = 30_000)

        val summary = Json.parseToJsonElement(GetScenarioRunCommand(runService).execute(JetWhaleMcpArguments(JsonObject(mapOf("runId" to JsonPrimitive(start.runId)))))).jsonObject

        assertEquals("passed", summary.getValue("items").jsonArray.single().jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals(
            Json.parseToJsonElement(
                """
                [{"id": "obs-1", "scenario": "orders", "action": "app clicks [tag=order-status]",
                  "observed": "no visible response; app's UI tree did not change within 100 ms", "count": 1, "items": ["orders/status-shows"]}]
                """.trimIndent(),
            ),
            summary.getValue("observations"),
        )
    }

    @Test
    fun `a committed item that cites code covers the hunks of the change its lines overlap, in the report of a run it ran in`() = runBlocking<Unit> {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-run-service-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "steps": {"uiQuietMillis": 0}}""")
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(statusTestTag = "order-status").replace("{\"pr\": \"x\"}", "{\"code\": \"app/OrderScreen.kt:10-20\"}"))
        val runService = appQaRunService()
        val start = assertIs<RunStart.Started>(runService.startRun(ordersRunRequest(project, previousRunDirectory = null)))
        runService.awaitRun(start.runId, waitMillis = 30_000)
        val diffFile = Files.writeString(project.projectDirectory.resolve("change.diff"), "--- a/app/OrderScreen.kt\n+++ b/app/OrderScreen.kt\n@@ -15 +15 @@\n-a\n+b\n@@ -40 +40 @@\n-c\n+d\n")

        val coverage = runService.renderReport(start.runDirectory, diffFile, diffBase = "main").record.coverage

        assertEquals(listOf("app/OrderScreen.kt:15-15"), coverage?.covered?.map(HunkCoverage::hunk))
        assertEquals(listOf("app/OrderScreen.kt:40-40"), coverage?.uncovered?.map(HunkCoverage::hunk))
    }

    /** A project whose committed orders scenario expects a tag the app does not show, so a run of it waits for evaluation. */
    private fun projectWithFailingOrdersScenario(): AppQaProject {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-app-qa-run-service-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "steps": {"uiQuietMillis": 0, "timeoutMillis": 200}}""")
        Files.writeString(Files.createDirectories(project.scenariosDirectory).resolve("orders.json"), scenarioJson(statusTestTag = "status"))
        return project
    }

    private fun ordersRunRequest(project: AppQaProject, previousRunDirectory: Path?) = RunRequest(
        scenarioPaths = listOf(project.scenariosDirectory),
        itemIds = null,
        previousRunDirectory = previousRunDirectory,
        declaredCapabilities = emptySet(),
        commandsAllowed = false,
    )

    /** A run of a revision of the orders scenario that expects the tag the app shows. */
    private fun ordersRevisionRunRequest(project: AppQaProject, previousRunDirectory: Path): RunRequest {
        val revisionFile = Files.writeString(Files.createDirectories(project.appQaDirectory.resolve("work/revisions")).resolve("orders.json"), scenarioJson(statusTestTag = "order-status"))
        return ordersRunRequest(project, previousRunDirectory).copy(scenarioPaths = listOf(revisionFile, project.scenariosDirectory))
    }

    private fun appQaRunService() = AppQaRunService(
        runFactory = ScenarioRunFactory(SingleDebugSessionRepository, OrderStatusShownToolCaller, EmptyEvidenceCollector, PluginsOnPreflightFixes, RunSessionLocks()),
        hostVersionInfo = HostVersionInfo("0"),
        sessionLocks = RunSessionLocks(),
    )

    private fun scenarioJson(statusTestTag: String) = """
        {"formatVersion": 1, "id": "orders", "title": "Orders", "items": [
          {"id": "status-shows", "title": "t", "intent": "i", "source": [{"pr": "x"}], "steps": [{"expect": [{"node": {"testTag": "$statusTestTag"}}]}]}
        ]}
    """.trimIndent()

    private object SingleDebugSessionRepository : DebugSessionRepository {
        override val debugSessionsFlow: Flow<ImmutableList<DebugSession>> = flowOf(
            persistentListOf(DebugSession(id = "session-1", name = "app", isActive = true, transportSecurity = SessionTransportSecurity.LOOPBACK, installedPlugins = persistentListOf(), appName = "Demo", appPlatform = null)),
        )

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

    /** Answers the Semantics tree with one node, tagged `order-status`, which takes a node action without changing; refuses every other tool. */
    private object OrderStatusShownToolCaller : PluginToolCaller {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult = when {
            tool.endsWith(".getNodeTree") -> TargetResult.Done(Json.parseToJsonElement("""{"roots": [{"rootId": "r", "node": {"id": 1, "testTag": "order-status", "children": []}}]}"""))
            tool.endsWith(".performNodeAction") -> TargetResult.Done(JsonObject(mapOf("performed" to JsonPrimitive(true))))
            else -> TargetResult.Refused("no such tool in this session")
        }
    }

    private object EmptyEvidenceCollector : EvidenceCollector {
        override suspend fun collect(sessionIds: List<String>, deviceIds: List<String>, fromEpochMillis: Long, toEpochMillis: Long, outputDirectory: Path): List<CollectedEvidence> = emptyList()
    }

    private object PluginsOnPreflightFixes : PreflightFixes {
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
