package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    @Test
    fun `evaluation json's observations are checked against the run's observation ids, finding categories and severities`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")
        Files.writeString(
            runDirectory.resolve(EVALUATION_FILE_NAME),
            """
            {"observations": [
              {"id": "obs-1", "category": "ux-concern", "severity": "minor", "summary": "No feedback.", "basis": ["cart.md#add"]},
              {"id": "obs-1", "summary": "No finding: the next step waits for it.", "basis": ["cart.md#add"]},
              {"id": "obs-2", "category": "slow", "summary": "s", "basis": ["b"]},
              {"id": "obs-1", "severity": "major", "summary": "s", "basis": []}
            ]}
            """.trimIndent(),
        )
        val item = itemRecord(scenarioId = "orders", id = "cancel").copy(attempts = listOf(attemptRecord(stepRecord(noVisibleResponseWithinMillis = 500))))

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating).copy(items = listOf(item)), diffText = null, diffBase = null)

        assertEquals(
            setOf("/observations/2/id", "/observations/2/category", "/observations/3/severity", "/observations/3/basis"),
            writtenReport.agentFileProblems.map { it.problem.at }.toSet(),
        )
    }

    @Test
    fun `the HTML report is written beside report md by default`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating), diffText = null, diffBase = null)

        assertEquals(runDirectory.resolve("report/index.html"), writtenReport.htmlFile)
        assertTrue(Files.isRegularFile(runDirectory.resolve("report/data.js")))
    }

    @Test
    fun `no HTML report is written when the config's outputs leave it out`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-report-writer-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "report": {"outputs": ["markdown"]}}""")
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating), diffText = null, diffBase = null)

        assertNull(writtenReport.htmlFile)
        assertFalse(Files.exists(runDirectory.resolve("report")))
    }

    @Test
    fun `report md masks the agents' text with the config's rules`() {
        val project = AppQaProject(Files.createTempDirectory("jetwhale-report-writer-test"))
        Files.createDirectories(project.appQaDirectory)
        Files.writeString(project.configFile, """{"formatVersion": 1, "masking": {"patterns": ["sk-[a-z0-9]+"]}}""")
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve("run-1"))
        Files.writeString(runDirectory.resolve(JUDGMENT_FILE_NAME), """{"summary": "the token sk-abc123 was sent"}""")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating), diffText = null, diffBase = null)

        val markdown = Files.readString(writtenReport.markdownFile)
        assertFalse("sk-abc123" in markdown, markdown)
        assertTrue("the token *** was sent" in markdown, markdown)
    }

    @Test
    fun `a run folder copied out of its project keeps the masking of the config it copied`() {
        val runDirectory = Files.createTempDirectory("jetwhale-report-writer-test")
        Files.writeString(runDirectory.resolve("config.json"), """{"formatVersion": 1, "masking": {"patterns": ["sk-[a-z0-9]+"]}}""")
        Files.writeString(runDirectory.resolve(JUDGMENT_FILE_NAME), """{"summary": "the token sk-abc123 was sent"}""")

        val writtenReport = ScenarioReportWriter().write(runDirectory, runRecord(RunPhase.Evaluating), diffText = null, diffBase = null)

        assertTrue("the token *** was sent" in Files.readString(writtenReport.markdownFile))
        assertEquals(listOf("sk-[a-z0-9]+"), ScenarioReportWriter.readConfigCopiedInto(runDirectory)?.masking?.patterns?.map(Regex::pattern))
    }

    private fun attemptRecord(vararg steps: StepRecord) = AttemptRecord(attempt = 1, startedAtEpochMillis = 0, endedAtEpochMillis = 1, states = emptyList(), steps = steps.toList())

    private fun stepRecord(noVisibleResponseWithinMillis: Long?) = StepRecord(
        index = 0,
        on = "app",
        sentence = "clicks [tag=add]",
        actionSentence = "clicks [tag=add]",
        startedAtEpochMillis = 0,
        endedAtEpochMillis = 1,
        outcome = StepOutcome.Passed,
        failures = emptyList(),
        stop = null,
        captured = emptyMap(),
        operations = emptyList(),
        evidence = emptyList(),
        judgedByCoordinates = false,
        localeSensitive = false,
        uiSettle = null,
        noVisibleResponseWithinMillis = noVisibleResponseWithinMillis,
    )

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
