package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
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
