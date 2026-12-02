package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** A finished report: the record it was rendered from, and the files written. */
data class WrittenReport(val record: RunRecord, val markdownFile: Path, val htmlFile: Path?)

/**
 * Finishes a run's report from its directory: computes coverage against a diff, folds in the
 * evaluator's, judge's and orchestrator's files, and writes `report.md`. Works on a live run and on a past one alike.
 */
class ScenarioReportWriter {
    /**
     * @param record The run as it stands; the caller persists the record this returns. A run still
     *   in preflight or running keeps its phase, so its report is a progress report.
     */
    fun write(runDirectory: Path, record: RunRecord, diffText: String?, diffBase: String?): WrittenReport {
        val config = AppQaProject.containing(runDirectory)?.readConfig()?.config ?: AppQaConfigReader().read(null).value
        val coverage = if (diffText != null && config?.features?.coverage != false) {
            DiffCoverage(config?.coverageExclusions.orEmpty(), config?.platformRules.orEmpty()).coverageOf(parseUnifiedDiff(diffText), record.items, scenariosOf(runDirectory, config), diffBase)
        } else {
            record.coverage
        }
        val isRunning = record.phase == RunPhase.Preflight || record.phase == RunPhase.Running
        val renderedRecord = if (isRunning) {
            record.copy(coverage = coverage)
        } else {
            record.copy(coverage = coverage, phase = RunPhase.Done, finishedAtEpochMillis = record.finishedAtEpochMillis ?: System.currentTimeMillis())
        }
        val markdown = MarkdownReport(config?.labels.orEmpty()).render(
            renderedRecord,
            readAgentFile<Evaluation>(runDirectory, "evaluation.json"),
            readAgentFile<Judgment>(runDirectory, "judgment.json"),
            readAgentFile<Disputes>(runDirectory, "disputes.json"),
        )
        val markdownFile = Files.writeString(runDirectory.resolve("report.md"), markdown)
        return WrittenReport(renderedRecord, markdownFile, htmlFile = null)
    }

    private fun scenariosOf(runDirectory: Path, config: AppQaConfig?): List<Scenario> {
        val project = AppQaProject.containing(runDirectory) ?: return emptyList()
        val scenarioCopiesDirectory = runDirectory.resolve("scenarios")
        if (config == null || !Files.isDirectory(scenarioCopiesDirectory)) return emptyList()
        val configTheRunUsed = project.readConfigCopiedInto(runDirectory)?.config ?: config
        return project.readScenarioCopies(scenarioCopiesDirectory, configTheRunUsed).scenarios.map(LoadedScenario::scenario)
    }

    private inline fun <reified T> readAgentFile(runDirectory: Path, fileName: String): T? {
        val file = runDirectory.resolve(fileName).takeIf { it.isRegularFile() } ?: return null
        return runCatching { RUN_RECORD_JSON.decodeFromString<T>(Files.readString(file)) }.getOrNull()
    }

    companion object {
        fun readRunRecord(runDirectory: Path): RunRecord = RUN_RECORD_JSON.decodeFromString(Files.readString(runDirectory.resolve(RUN_JSON_FILE_NAME)))
    }
}
