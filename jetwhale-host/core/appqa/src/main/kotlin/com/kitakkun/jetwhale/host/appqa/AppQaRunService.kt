package com.kitakkun.jetwhale.host.appqa

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.json.DocumentProblem
import com.kitakkun.jetwhale.host.appqa.record.EnvironmentSection
import com.kitakkun.jetwhale.host.appqa.record.FeaturesSection
import com.kitakkun.jetwhale.host.appqa.record.RUN_JSON_FILE_NAME
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_JSON
import com.kitakkun.jetwhale.host.appqa.record.RUN_RECORD_SCHEMA_VERSION
import com.kitakkun.jetwhale.host.appqa.record.RevisionRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.RunRecordStore
import com.kitakkun.jetwhale.host.appqa.record.ScenarioReference
import com.kitakkun.jetwhale.host.appqa.record.UnitTestCandidateRecord
import com.kitakkun.jetwhale.host.appqa.report.ScenarioReportWriter
import com.kitakkun.jetwhale.host.appqa.report.WrittenReport
import com.kitakkun.jetwhale.host.appqa.run.EnvironmentGuard
import com.kitakkun.jetwhale.host.appqa.run.LoadedScenario
import com.kitakkun.jetwhale.host.appqa.run.pendingItemRecord
import com.kitakkun.jetwhale.host.appqa.run.sourceLabel
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioSource
import com.kitakkun.jetwhale.host.model.HostVersionInfo
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.isRegularFile

/**
 * What a caller asks to run.
 *
 * @property scenarioPaths Scenario files or directories of them, all inside one project's `.jetwhale/app-qa`.
 * @property itemIds Item ids to run, plain or `scenario/item`; null for all.
 * @property previousRunDirectory The run directory a supervisor's revision follows; the revision is checked
 *   against the scenario that run used, and stands in for the project's scenario of the same id. A run
 *   of every item closes that run as superseded; one limited by [itemIds] tries the revision and leaves
 *   it open.
 * @property declaredCapabilities Capabilities the caller adds, such as `platform:desktop` in CI. A
 *   declared platform stands only for actors whose app reports none.
 * @property commandsAllowed Whether the run may execute the config's commands.
 */
data class RunRequest(
    val scenarioPaths: List<Path>,
    val itemIds: Set<String>?,
    val previousRunDirectory: Path?,
    val declaredCapabilities: Set<String>,
    val commandsAllowed: Boolean,
)

sealed interface RunStart {
    data class Started(val runId: String, val runDirectory: Path, val recordFlow: StateFlow<RunRecord>) : RunStart

    data class Refused(val problems: List<FileProblem>) : RunStart
}

/** A run the host knows about: running, or finished in this process. */
data class TrackedRun(val runId: String, val runDirectory: Path, val recordFlow: StateFlow<RunRecord>)

/**
 * Starts app QA runs and keeps track of them, so the MCP tools, the command line and the host's
 * App QA screen all see the same runs. Sessions a run is using are not given to another run.
 */
@Inject
@SingleIn(AppScope::class)
class AppQaRunService(
    private val runFactory: ScenarioRunFactory,
    private val hostVersionInfo: HostVersionInfo,
    private val sessionLocks: RunSessionLocks,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val stores = mutableMapOf<String, RunRecordStore>()

    val runsFlow: StateFlow<List<TrackedRun>>
        field = MutableStateFlow(emptyList())

    fun startRun(request: RunRequest): RunStart {
        val firstPath = request.scenarioPaths.firstOrNull() ?: return RunStart.Refused(listOf(problem(Path.of(""), "no scenario path was given")))
        val project = AppQaProject.containing(firstPath)
            ?: return RunStart.Refused(listOf(problem(firstPath, "no .jetwhale/app-qa directory contains this path")))
        request.scenarioPaths.firstOrNull { AppQaProject.containing(it)?.projectDirectory != project.projectDirectory }?.let { other ->
            return RunStart.Refused(listOf(problem(other, "is not in the same project as $firstPath")))
        }
        val configReading = project.readConfig()
        val config = configReading.config ?: return RunStart.Refused(configReading.problems)
        val readings = project.readScenarios(request.scenarioPaths, config, request.previousRunDirectory)
        if (readings.problems.isNotEmpty()) return RunStart.Refused(readings.problems)
        val revisionProblems = request.previousRunDirectory?.let { revisionProblemsOf(readings.scenarios, it) }.orEmpty()
        if (revisionProblems.isNotEmpty()) return RunStart.Refused(revisionProblems)

        val runId = LocalDateTime.now().format(RUN_ID_FORMAT)
        val runDirectory = Files.createDirectories(project.runsDirectory.resolve(runId)).toAbsolutePath().normalize()
        readings.scenarios.forEach { Files.copy(it.path, Files.createDirectories(runDirectory.resolve("scenarios")).resolve(it.path.fileName)) }
        project.copyConfigInto(runDirectory)
        val store = RunRecordStore(runDirectory, initialRecord(runId, readings.scenarios, config, project, request))
        stores[runId] = store
        jobs[runId] = scope.launch {
            try {
                runFactory.create(config, project, store, runDirectory, request).run(readings.scenarios)
            } finally {
                sessionLocks.release(runId)
            }
        }
        runsFlow.update { it + TrackedRun(runId, runDirectory, store.recordFlow) }
        if (request.itemIds == null) request.previousRunDirectory?.let(::markRunSuperseded)
        pruneOldRuns(project, config)
        return RunStart.Started(runId, runDirectory, store.recordFlow)
    }

    /** Waits up to [waitMillis] for the run to leave its running phases, then returns where it stands. */
    suspend fun awaitRun(runId: String, waitMillis: Long): RunRecord? {
        val run = runsFlow.value.firstOrNull { it.runId == runId } ?: return null
        return withTimeoutOrNull(waitMillis) { run.recordFlow.first { it.phase == RunPhase.Evaluating || it.phase == RunPhase.Done || it.phase == RunPhase.Superseded } } ?: run.recordFlow.value
    }

    /**
     * Writes the report for a run directory, live or past. A finished run this host is tracking takes
     * the record into its live view too; a running one is left to its runner.
     */
    fun renderReport(runDirectory: Path, diffFile: Path?, diffBase: String?): WrittenReport {
        val trackedRun = runsFlow.value.firstOrNull { it.runDirectory == runDirectory.toAbsolutePath().normalize() }
        val record = trackedRun?.recordFlow?.value ?: ScenarioReportWriter.readRunRecord(runDirectory)
        val writtenReport = ScenarioReportWriter().write(runDirectory, record, diffFile?.let(Files::readString), diffBase)
        val store = stores[trackedRun?.runId]
        when {
            store == null -> Files.writeString(runDirectory.resolve(RUN_JSON_FILE_NAME), RUN_RECORD_JSON.encodeToString(writtenReport.record))
            writtenReport.record.phase == RunPhase.Done || writtenReport.record.phase == RunPhase.Superseded -> store.update { writtenReport.record }
            else -> Unit
        }
        return writtenReport
    }

    fun cancelRun(runId: String): Boolean = jobs[runId]?.let { job ->
        job.cancel()
        true
    } ?: false

    private fun initialRecord(runId: String, scenarios: List<LoadedScenario>, config: AppQaConfig, project: AppQaProject, request: RunRequest): RunRecord = RunRecord(
        schemaVersion = RUN_RECORD_SCHEMA_VERSION,
        runId = runId,
        phase = RunPhase.Preflight,
        startedAtEpochMillis = System.currentTimeMillis(),
        finishedAtEpochMillis = null,
        scenarios = scenarios.map { ScenarioReference(id = it.scenario.id, title = it.scenario.title, path = project.projectDirectory.relativize(it.path).toString(), sha256 = it.sha256) },
        environment = EnvironmentSection(
            hostVersion = hostVersionInfo.version,
            actors = emptyMap(),
            capabilities = (config.capabilities + request.declaredCapabilities).distinct(),
            guard = EnvironmentGuard(config.allowedHosts, config.features.environmentGuard).description,
        ),
        features = FeaturesSection(disabled = config.disabledFeatures + listOfNotNull("project commands: not permitted".takeUnless { request.commandsAllowed }), budgetsHit = emptyList()),
        preflight = emptyList(),
        items = scenarios.flatMap { loaded -> pendingItems(loaded, project, request) },
        actorRebinds = emptyList(),
        videos = emptyList(),
        hostChanges = emptyList(),
        aborted = null,
        revision = request.previousRunDirectory?.let { RevisionRecord(previousRunDirectory = it.toString(), changedItems = changedItemQualifiedIds(scenarios, it)) },
        coverage = null,
        unitTestCandidates = scenarios.flatMap { it.scenario.unitTestCandidates }.map { UnitTestCandidateRecord(source = sourceLabel(it.source), expectation = it.expectation) }
            .takeIf { config.features.unitTestCandidates }.orEmpty(),
    )

    private fun pendingItems(loadedScenario: LoadedScenario, project: AppQaProject, request: RunRequest) = loadedScenario.scenario.items
        .filter { request.itemIds == null || it.id in request.itemIds || "${loadedScenario.scenario.id}/${it.id}" in request.itemIds }
        .map { item ->
            val sourceFiles = item.sources.filterIsInstance<ScenarioSource.DiffHunk>().map(ScenarioSource.DiffHunk::path).distinct()
            pendingItemRecord(
                scenarioId = loadedScenario.scenario.id,
                item = item,
                plan = ScenarioPlanRenderer(includesActorNames = loadedScenario.scenario.actors.size > 1).renderItem(item),
                itemSha256 = loadedScenario.itemSha256[item.id].orEmpty(),
                sourceFileSha256 = sourceFiles.associateWith { path -> project.projectDirectory.resolve(path).takeIf { it.isRegularFile() }?.let { sha256(Files.readAllBytes(it)) }.orEmpty() },
            )
        }

    private fun revisionProblemsOf(scenarios: List<LoadedScenario>, previousRunDirectory: Path): List<FileProblem> = scenarios.flatMap { loaded ->
        val original = previousRunDirectory.resolve("scenarios").resolve(loaded.path.fileName)
        if (!original.isRegularFile()) return@flatMap emptyList()
        ScenarioRevisionCheck().problemsOf(
            original = Json.parseToJsonElement(Files.readString(original)),
            revised = Json.parseToJsonElement(Files.readString(loaded.path)),
        ).map { FileProblem(loaded.path.toString(), it) }
    }

    /** The `scenario/item` ids of the items the revisions among [scenarios] changed from the previous run's copies. */
    private fun changedItemQualifiedIds(scenarios: List<LoadedScenario>, previousRunDirectory: Path): List<String> = scenarios.flatMap { loaded ->
        val original = previousRunDirectory.resolve("scenarios").resolve(loaded.path.fileName)
        if (!original.isRegularFile()) return@flatMap emptyList()
        ScenarioRevisionCheck().changedItemIds(original = Json.parseToJsonElement(Files.readString(original)), revised = Json.parseToJsonElement(Files.readString(loaded.path)))
            .map { "${loaded.scenario.id}/$it" }
    }

    /**
     * Closes the run in [runDirectory] as superseded, as the revision run of every item starting now
     * replaces it; a run this host tracks is closed in its live record too.
     */
    private fun markRunSuperseded(runDirectory: Path) {
        val store = runsFlow.value.firstOrNull { it.runDirectory == runDirectory.toAbsolutePath().normalize() }?.let { stores[it.runId] }
        when {
            store != null -> store.update { it.copy(phase = RunPhase.Superseded) }

            runDirectory.resolve(RUN_JSON_FILE_NAME).isRegularFile() -> Files.writeString(
                runDirectory.resolve(RUN_JSON_FILE_NAME),
                RUN_RECORD_JSON.encodeToString(ScenarioReportWriter.readRunRecord(runDirectory).copy(phase = RunPhase.Superseded)),
            )

            else -> Unit
        }
    }

    private fun pruneOldRuns(project: AppQaProject, config: AppQaConfig) {
        val runDirectories = Files.list(project.runsDirectory).use { stream -> stream.filter(Files::isDirectory).sorted().toList() }
        runDirectories.dropLast(config.runsToKeep).filter { old -> runsFlow.value.none { it.runDirectory == old } }.forEach { old ->
            old.toFile().deleteRecursively()
        }
    }

    private fun problem(path: Path, message: String) = FileProblem(path.toString(), DocumentProblem("", message))
}

private val RUN_ID_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
