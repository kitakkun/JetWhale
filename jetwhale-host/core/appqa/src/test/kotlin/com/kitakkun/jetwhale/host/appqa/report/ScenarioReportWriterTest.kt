package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.HunkCoverage
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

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
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = null,
        coverage = null,
        unitTestCandidates = emptyList(),
    )
}
