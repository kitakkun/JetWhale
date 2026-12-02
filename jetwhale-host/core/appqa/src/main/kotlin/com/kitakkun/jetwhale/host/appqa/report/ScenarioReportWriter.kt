package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.FileProblem
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.config.MaskingRules
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * A finished report: the record it was rendered from, and the files written.
 *
 * @property agentFileProblems What is wrong in the agents' files in the run directory, for the agents
 *   to fix; the report folds in what it could read regardless.
 */
data class WrittenReport(val record: RunRecord, val markdownFile: Path, val htmlFile: Path?, val agentFileProblems: List<FileProblem>)

/**
 * Finishes a run's report from its directory: computes coverage against a diff, folds in the
 * evaluator's, judge's and orchestrator's files, and writes `report.md`, plus the HTML report when
 * the config's report outputs ask for it. Works on a live run and on a past one alike.
 */
class ScenarioReportWriter {
    /**
     * @param record The run as it stands; the caller persists the record this returns. A run still
     *   in preflight or running keeps its phase, so its report is a progress report; so does a
     *   superseded one. Any other run is done.
     */
    fun write(runDirectory: Path, record: RunRecord, diffText: String?, diffBase: String?): WrittenReport {
        val project = AppQaProject.containing(runDirectory)
        val config = readConfigCopiedInto(runDirectory) ?: project?.readConfig()?.config ?: AppQaConfigReader().read(null).value
        val coverage = if (diffText != null && config?.features?.coverage != false) {
            DiffCoverage(config?.coverageExclusions.orEmpty(), config?.platformRules.orEmpty()).coverageOf(parseUnifiedDiff(diffText), record.items, scenariosOf(runDirectory, config), diffBase)
        } else {
            record.coverage
        }
        val keepsPhase = record.phase == RunPhase.Preflight || record.phase == RunPhase.Running || record.phase == RunPhase.Superseded
        val renderedRecord = if (keepsPhase) {
            record.copy(coverage = coverage)
        } else {
            record.copy(coverage = coverage, phase = RunPhase.Done, finishedAtEpochMillis = record.finishedAtEpochMillis ?: System.currentTimeMillis())
        }
        val agentSections = AgentSectionsMasker(config?.masking ?: NO_MASKING_RULES).mask(readAgentSections(runDirectory))
        val markdown = MarkdownReport(config?.labels.orEmpty()).render(renderedRecord, agentSections.evaluation, agentSections.judgment, agentSections.disputes)
        val markdownFile = Files.writeString(runDirectory.resolve("report.md"), markdown)
        val outputs = config?.report?.outputs.orEmpty()
        val htmlBundle = if ("html" in outputs || "zip" in outputs) {
            val htmlWriter = HtmlReportWriter(config?.labels.orEmpty(), config?.masking ?: NO_MASKING_RULES)
            htmlWriter.write(runDirectory, renderedRecord, agentSections, runDirectory.resolve(HTML_REPORT_DIRECTORY_NAME)).also { bundle ->
                if ("zip" in outputs) htmlWriter.writeZip(bundle, runDirectory.resolve("report.zip"))
            }
        } else {
            null
        }
        return WrittenReport(renderedRecord, markdownFile, htmlFile = htmlBundle?.indexFile, agentFileProblems = AgentFileValidator(record.items.map(ItemRecord::qualifiedId).toSet(), record.observations().map(RunObservation::id).toSet()).problemsIn(runDirectory))
    }

    private fun scenariosOf(runDirectory: Path, config: AppQaConfig?): List<Scenario> {
        val project = AppQaProject.containing(runDirectory) ?: return emptyList()
        val scenarioCopiesDirectory = runDirectory.resolve("scenarios")
        if (config == null || !Files.isDirectory(scenarioCopiesDirectory)) return emptyList()
        return project.readScenarioCopies(scenarioCopiesDirectory, config).scenarios.map(LoadedScenario::scenario)
    }

    companion object {
        fun readRunRecord(runDirectory: Path): RunRecord = RUN_RECORD_JSON.decodeFromString(Files.readString(runDirectory.resolve(RUN_JSON_FILE_NAME)))

        fun readAgentSections(runDirectory: Path): AgentSections = AgentSections(
            evaluation = readAgentFile<Evaluation>(runDirectory.resolve(EVALUATION_FILE_NAME)),
            judgment = readAgentFile<Judgment>(runDirectory.resolve(JUDGMENT_FILE_NAME)),
            disputes = readAgentFile<Disputes>(runDirectory.resolve(DISPUTES_FILE_NAME)),
        )

        /**
         * The config the run copied when it started, or null without a readable one. It travels with
         * a run folder copied out of its project, so it is read without looking for the project.
         */
        fun readConfigCopiedInto(runDirectory: Path): AppQaConfig? = runDirectory.resolve(AppQaProject.CONFIG_FILE_NAME).takeIf { it.isRegularFile() }
            ?.let { file -> runCatching { AppQaConfigReader().read(Json.parseToJsonElement(Files.readString(file))).value }.getOrNull() }

        /** Null while the file is missing, or half-written by the agent writing it. */
        private inline fun <reified T> readAgentFile(file: Path): T? = file.takeIf { it.isRegularFile() }
            ?.let { runCatching { RUN_RECORD_JSON.decodeFromString<T>(Files.readString(it)) }.getOrNull() }
    }
}

/** The evaluator's file in a run directory; see [Evaluation]. */
const val EVALUATION_FILE_NAME = "evaluation.json"

/** The judge's file in a run directory; see [Judgment]. */
const val JUDGMENT_FILE_NAME = "judgment.json"

/** The orchestrator's file of disputed items in a run directory; see [Disputes]. */
const val DISPUTES_FILE_NAME = "disputes.json"

/** Where a run's HTML report folder goes inside its run directory. */
const val HTML_REPORT_DIRECTORY_NAME = "report"

private val NO_MASKING_RULES = MaskingRules(headers = emptySet(), jsonFields = emptySet(), jsonPointers = emptyList(), patterns = emptyList())
