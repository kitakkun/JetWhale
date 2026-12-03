package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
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
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleAppMetadata
import com.kitakkun.jetwhale.protocol.negotiation.JetWhalePluginInfo
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
        val runService = AppQaRunService(
            runFactory = ScenarioRunFactory(SingleDebugSessionRepository, OrderStatusShownToolCaller, EmptyEvidenceCollector, PluginsOnPreflightFixes, RunSessionLocks()),
            hostVersionInfo = HostVersionInfo("0"),
            sessionLocks = RunSessionLocks(),
        )
        val request = RunRequest(scenarioPaths = listOf(revisionFile, project.scenariosDirectory), itemIds = null, previousRunDirectory = previousRunDirectory, declaredCapabilities = emptySet(), commandsAllowed = false)

        val start = assertIs<RunStart.Started>(runService.startRun(request))
        val runRecord = runService.awaitRun(start.runId, waitMillis = 30_000)
        val keepingOutcome = ScenarioItemKeeper(project).keepItems(start.runDirectory, listOf("orders/status-shows"))

        assertEquals(listOf(ItemOutcome.Passed), runRecord?.items?.map(ItemRecord::outcome))
        assertEquals(listOf("orders/status-shows"), keepingOutcome.keptFiles.keys.toList())
        assertContains(Files.readString(project.scenariosDirectory.resolve("orders.json")), "order-status")
    }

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

    /** Answers the Semantics tree with one node, tagged `order-status`, and refuses every other tool. */
    private object OrderStatusShownToolCaller : PluginToolCaller {
        override fun isToolOffered(sessionId: String, tool: String): Boolean = true

        override suspend fun call(sessionId: String, tool: String, arguments: JsonObject): TargetResult = if (tool.endsWith(".getNodeTree")) {
            TargetResult.Done(Json.parseToJsonElement("""{"roots": [{"rootId": "r", "node": {"id": 1, "testTag": "order-status", "children": []}}]}"""))
        } else {
            TargetResult.Refused("no such tool in this session")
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
