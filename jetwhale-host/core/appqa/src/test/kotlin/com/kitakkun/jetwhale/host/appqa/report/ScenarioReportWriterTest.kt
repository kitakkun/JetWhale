package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScenarioReportWriterTest {
    @Test
    fun `a report written while the run is running leaves the run running`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Running), diffText = null, diffBase = null)

        assertEquals(RunPhase.Running, writtenReport.record.phase)
        assertNull(writtenReport.record.finishedAtEpochMillis)
        assertEquals(OverallVerdict.Running, writtenReport.record.overallVerdict())
    }

    @Test
    fun `a report written once the run is evaluated marks it done`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating), diffText = null, diffBase = null)

        assertEquals(RunPhase.Done, writtenReport.record.phase)
        assertNotNull(writtenReport.record.finishedAtEpochMillis)
    }

    @Test
    fun `a report written for a superseded run leaves it superseded`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Superseded), diffText = null, diffBase = null)

        assertEquals(RunPhase.Superseded, writtenReport.record.phase)
    }

    @Test
    fun `a report rendered again applies the coverage rules of the config the run copied`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-report-writer-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "coverage": {"exclude": ["docs/**"]}}""")
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))
        project.copyConfigInto(runDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "coverage": {"exclude": []}}""")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating), diffText = "--- a/docs/guide.md\n+++ b/docs/guide.md\n@@ -1 +1 @@\n-a\n+b", diffBase = null)

        assertEquals(listOf("docs/guide.md:1-1"), writtenReport.record.coverage?.excluded?.map(HunkCoverage::hunk))
    }

    @Test
    fun `the agents' files are checked against their formats and the run's items, and the report is still written`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")
        Files.writeString(runDirectory.resolve(EVALUATION_FILE_NAME), """{"items": [{"id": "orders/missing", "category": "regression", "summary": "s", "basis": [], "note": "x"}]}""")
        Files.writeString(runDirectory.resolve(JUDGMENT_FILE_NAME), """{"risks": [], "keptItems": ["orders/cancel", "orders/gone"]}""")
        Files.writeString(runDirectory.resolve(DISPUTES_FILE_NAME), """{"items": [{"id": "orders/cancel", "reason": "r", "attempt": 0}]}""")
        val record = runRecord(RunPhase.Evaluating).copy(items = listOf(itemRecord(scenarioId = "orders", id = "cancel")))

        val writtenReport = ScenarioReportWriter().write(runDirectory, record, diffText = null, diffBase = null)

        assertEquals(
            setOf(
                EVALUATION_FILE_NAME to "/items/0/note",
                EVALUATION_FILE_NAME to "/items/0/id",
                EVALUATION_FILE_NAME to "/items/0/category",
                EVALUATION_FILE_NAME to "/items/0/basis",
                JUDGMENT_FILE_NAME to "/summary",
                JUDGMENT_FILE_NAME to "/keptItems/1",
                DISPUTES_FILE_NAME to "/items/0/attempt",
            ),
            writtenReport.agentFileProblems.map { Path.of(it.file).fileName.toString() to it.problem.at }.toSet(),
        )
        assertTrue(Files.isRegularFile(writtenReport.markdownFile))
    }

    private fun itemRecord(scenarioId: String, id: String) = ItemRecord(
        scenarioId = scenarioId,
        id = id,
        title = "t",
        intent = "i",
        hypothesis = null,
        sources = emptyList(),
        actors = emptyList(),
        platforms = emptyList(),
        plan = emptyList(),
        outcome = ItemOutcome.Passed,
        attempts = emptyList(),
        cleanup = emptyList(),
        skipReason = null,
        skipNeeds = null,
        blockedReason = null,
        itemSha256 = "",
        sourceFileSha256 = emptyMap(),
    )

    private fun runRecord(phase: RunPhase) = RunRecord(
        schemaVersion = 1,
        runId = "r",
        phase = phase,
        startedAtEpochMillis = 0,
        finishedAtEpochMillis = null,
        scenarios = emptyList(),
        environment = EnvironmentSection(hostVersion = "0", actors = emptyMap(), capabilities = emptyList(), guard = ""),
        features = FeaturesSection(disabled = emptyList(), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = emptyList(),
        actorRebinds = emptyList(),
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
    )
}
