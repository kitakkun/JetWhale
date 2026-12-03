package com.kitakkun.jetwhale.host.appqa.runs

import com.kitakkun.jetwhale.host.appqa.AppQaProject
import com.kitakkun.jetwhale.host.appqa.AppQaRunService
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.config.AppQaConfigReader
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.report.AgentSections
import com.kitakkun.jetwhale.host.appqa.report.AgentSectionsMasker
import com.kitakkun.jetwhale.host.appqa.report.ScenarioReportWriter
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

/**
 * A run as the App QA screen shows it: the runner's record with the agents' files beside it, masked
 * with the config the run ran with, and that config for its labels. A run without a copy of its
 * config takes the project's, and one outside a project, or whose config does not read, the defaults.
 *
 * @property live This host is running it and it is not done yet, so [record] keeps changing.
 */
data class AppQaRunSnapshot(
    val runDirectory: Path,
    val record: RunRecord,
    val agentSections: AgentSections,
    val config: AppQaConfig,
    val live: Boolean,
)

/**
 * Reads runs from their directories for the App QA screen. A run this host is running is read from
 * its live record rather than from `run.json`, which can be a write behind.
 */
@Inject
class AppQaRunReader(private val runService: AppQaRunService) {
    private val defaultConfig: AppQaConfig by lazy { checkNotNull(AppQaConfigReader().read(null).value) { "the default config reads" } }

    /** The live record of the run in [runDirectory], when this host is running it. */
    fun liveRecordFlowOf(runDirectory: Path): StateFlow<RunRecord>? = runService.runsFlow.value
        .firstOrNull { it.runDirectory == runDirectory.toAbsolutePath().normalize() }
        ?.recordFlow

    /** The run in [runDirectory], or null when it has no readable `run.json` and is not live. */
    fun readSnapshot(runDirectory: Path): AppQaRunSnapshot? {
        val liveRecordFlow = liveRecordFlowOf(runDirectory)
        val record = liveRecordFlow?.value ?: readRecordFile(runDirectory) ?: return null
        val config = ScenarioReportWriter.readConfigCopiedInto(runDirectory) ?: AppQaProject.containing(runDirectory)?.readConfig()?.config ?: defaultConfig
        return AppQaRunSnapshot(
            runDirectory = runDirectory,
            record = record,
            agentSections = AgentSectionsMasker(config.masking).mask(ScenarioReportWriter.readAgentSections(runDirectory)),
            config = config,
            live = liveRecordFlow != null && record.phase != RunPhase.Done && record.phase != RunPhase.Superseded,
        )
    }

    /** `run.json`, or null while it is missing or half-written by another process. */
    fun readRecordFile(runDirectory: Path): RunRecord? = runCatching { ScenarioReportWriter.readRunRecord(runDirectory) }.getOrNull()
}
