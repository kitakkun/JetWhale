package com.kitakkun.jetwhale.host.appqa.runs

import com.kitakkun.jetwhale.host.appqa.AppQaRunService
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.ScenarioReference
import com.kitakkun.jetwhale.host.appqa.report.OverallVerdict
import com.kitakkun.jetwhale.host.appqa.report.ScenarioReportWriter
import com.kitakkun.jetwhale.host.appqa.report.overallVerdict
import com.kitakkun.jetwhale.host.model.AppQaPreferencesRepository
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import soil.query.SubscriptionId
import soil.query.SubscriptionKey
import soil.query.buildSubscriptionKey
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * A run the App QA screen lists.
 *
 * @property live The run is going on in this host.
 */
data class AppQaRunSummary(
    val runId: String,
    val runDirectory: Path,
    val scenarioTitles: List<String>,
    val startedAtEpochMillis: Long,
    val phase: RunPhase,
    val verdict: OverallVerdict,
    val live: Boolean,
)

/** The runs the App QA screen lists, newest first. */
typealias AppQaRunsSubscriptionKey = SubscriptionKey<List<AppQaRunSummary>>

/**
 * Lists the runs this host is running and the ones on disk in every runs directory it knows: those
 * of its runs and those the user opened. The directories are listed again every few seconds, so a
 * run another host or an agent writes shows up without a restart.
 */
@Inject
@ContributesBinding(AppScope::class)
class DefaultAppQaRunsSubscriptionKey(
    runService: AppQaRunService,
    appQaPreferencesRepository: AppQaPreferencesRepository,
) : AppQaRunsSubscriptionKey by buildSubscriptionKey(
    id = SubscriptionId("app_qa_runs"),
    subscribe = {
        val pastRuns = PastRunsOnDisk()
        combine(runService.runsFlow, appQaPreferencesRepository.runsDirectoriesFlow, ticks()) { trackedRuns, rememberedRunsDirectories, _ ->
            val trackedSummaries = trackedRuns.map { run -> run.recordFlow.value.let { it.toSummary(run.runDirectory, live = it.phase != RunPhase.Done && it.phase != RunPhase.Superseded) } }
            val runsDirectories = (trackedRuns.map { it.runDirectory.parent } + rememberedRunsDirectories.map(Path::of)).distinct()
            val pastSummaries = pastRuns.list(runsDirectories).filter { pastSummary -> trackedSummaries.none { it.runDirectory == pastSummary.runDirectory } }
            (trackedSummaries + pastSummaries).sortedByDescending(AppQaRunSummary::startedAtEpochMillis).take(MAX_RUNS_LISTED)
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    },
)

private const val MAX_RUNS_LISTED = 100

private const val RESCAN_INTERVAL_MILLIS = 3_000L

private fun ticks(): Flow<Unit> = flow {
    while (true) {
        emit(Unit)
        delay(RESCAN_INTERVAL_MILLIS)
    }
}

private fun RunRecord.toSummary(runDirectory: Path, live: Boolean) = AppQaRunSummary(
    runId = runId,
    runDirectory = runDirectory,
    scenarioTitles = scenarios.map(ScenarioReference::title),
    startedAtEpochMillis = startedAtEpochMillis,
    phase = phase,
    verdict = overallVerdict(),
    live = live,
)

/** The runs on disk, re-reading a `run.json` only when it changed since the last listing. */
private class PastRunsOnDisk {
    private val summaries = mutableMapOf<Path, Pair<FileTime, AppQaRunSummary>>()

    fun list(runsDirectories: List<Path>): List<AppQaRunSummary> = runsDirectories
        .filter { it.isDirectory() }
        .flatMap { runsDirectory -> Files.list(runsDirectory).use { stream -> stream.filter { it.resolve(RUN_JSON_FILE_NAME).isRegularFile() }.toList() } }
        .mapNotNull(::summaryOf)

    private fun summaryOf(runDirectory: Path): AppQaRunSummary? {
        val lastModifiedTime = Files.getLastModifiedTime(runDirectory.resolve(RUN_JSON_FILE_NAME))
        summaries[runDirectory]?.takeIf { it.first == lastModifiedTime }?.let { return it.second }
        val record = runCatching { ScenarioReportWriter.readRunRecord(runDirectory) }.getOrNull() ?: return null
        return record.toSummary(runDirectory, live = false).also { summaries[runDirectory] = lastModifiedTime to it }
    }
}
