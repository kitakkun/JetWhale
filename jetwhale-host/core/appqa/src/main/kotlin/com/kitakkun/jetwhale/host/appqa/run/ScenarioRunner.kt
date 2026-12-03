package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.AppQaConfig
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.RunRecordStore
import com.kitakkun.jetwhale.host.appqa.record.VideoRecord
import com.kitakkun.jetwhale.host.appqa.scenario.PLATFORM_PREFIX
import com.kitakkun.jetwhale.host.appqa.scenario.Scenario
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.SkipReason
import com.kitakkun.jetwhale.host.appqa.target.TargetResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import java.nio.file.Path

/** A scenario as read for a run, with what the record needs to say exactly what ran. */
class LoadedScenario(
    val scenario: Scenario,
    val path: Path,
    val sha256: String,
    val itemSha256: Map<String, String>,
    val itemJson: Map<String, JsonElement>,
)

/**
 * Runs the items of one or more scenarios in order, after a preflight, and keeps the record in
 * [store] current throughout. Nothing here waits for a person: an item either reaches a verdict or
 * is blocked, stopped or skipped with its reason.
 *
 * @param itemIds Qualified (`scenario/item`) or plain item ids to run; null runs every item.
 */
class ScenarioRunner(
    private val config: AppQaConfig,
    private val store: RunRecordStore,
    private val preflight: Preflight,
    private val itemRunner: ItemRunner,
    private val runDirectory: Path,
    private val itemIds: Set<String>?,
    private val declaredCapabilities: Set<String>,
) {
    private var abortReason: String? = null
    private var runDeadlineEpochMillis = Long.MAX_VALUE
    private val runBudgetReason = "budget: the run ran past ${config.budgets.runWallMillis / 1000} s"

    /**
     * Runs [scenarios] and closes the record. A run that is cancelled or fails still undoes what
     * preflight changed and closes its record as done and aborted, before the cancellation or the
     * failure goes on.
     */
    suspend fun run(scenarios: List<LoadedScenario>): RunRecord {
        var completed = false
        var cancelled = false
        runDeadlineEpochMillis = System.currentTimeMillis() + config.budgets.runWallMillis
        try {
            store.update { it.copy(phase = RunPhase.Preflight) }
            val preflightResult = preflight.runChecks(scenarios)
            store.update { record ->
                record.copy(
                    phase = RunPhase.Running,
                    preflight = preflightResult.records,
                    environment = record.environment.copy(actors = preflightResult.actorEnvironments),
                )
            }
            scenarios.forEach { loaded -> runScenario(loaded.scenario, preflightResult) }
            completed = true
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            withContext(NonCancellable) {
                val undone = withTimeoutOrNull(HOST_RESTORE_TIMEOUT_MILLIS) { preflight.undoFixes() } ?: listOf("undoing preflight's fixes did not finish within ${HOST_RESTORE_TIMEOUT_MILLIS / 1000} s")
                val unfinishedReason = when {
                    completed -> null
                    cancelled -> "cancelled"
                    else -> "stopped on an unexpected error, which the host log has"
                }
                store.update { record ->
                    record.copy(
                        phase = if (completed && config.features.evaluator && record.items.any { it.outcome == ItemOutcome.Failed }) RunPhase.Evaluating else RunPhase.Done,
                        finishedAtEpochMillis = System.currentTimeMillis(),
                        aborted = abortReason ?: unfinishedReason,
                        hostChanges = record.hostChanges + undone,
                        features = if (record.items.any { it.blockedReason == runBudgetReason }) record.features.copy(budgetsHit = record.features.budgetsHit + "run wall time: ${config.budgets.runWallMillis / 1000} s") else record.features,
                    )
                }
            }
        }
        return store.recordFlow.value
    }

    private suspend fun runScenario(scenario: Scenario, preflightResult: PreflightResult) {
        val bindingResult = preflightResult.bindingResults[scenario.id]
        val actors = (bindingResult as? ActorBindingResult.Bound)?.actors
        val videoActors = actors?.takeIf { config.features.video }?.targets?.filter { (actor, target) -> actors.bindings[actor]?.deviceSerial != null && target.startVideo() is TargetResult.Done }.orEmpty()
        val videoStartedAt = System.currentTimeMillis()
        try {
            scenario.items.filter { it.isSelected(scenario.id) }.forEach { item ->
                val blockedReason = blockedReasonOf(scenario.id, item, bindingResult, preflightResult)
                when {
                    blockedReason != null -> finishWithoutRunning(scenario.id, item, ItemOutcome.Blocked, blockedReason, skipReason = null)
                    actors != null -> runItem(scenario.id, item, actors)
                }
            }
        } finally {
            withContext(NonCancellable) {
                val videosStoppedAndHostRestored = withTimeoutOrNull(HOST_RESTORE_TIMEOUT_MILLIS) {
                    videoActors.forEach { (actor, target) ->
                        target.stopVideo(runDirectory.resolve("videos/${scenario.id}-$actor.mp4"))?.let { path ->
                            store.update { it.copy(videos = it.videos + VideoRecord(actor = actor, path = runDirectory.relativize(path).toString(), startedAtEpochMillis = videoStartedAt)) }
                        }
                    }
                    val restored = actors?.targets?.values?.flatMap { it.restoreHostState() }.orEmpty()
                    if (restored.isNotEmpty()) store.update { it.copy(hostChanges = it.hostChanges + restored) }
                }
                if (videosStoppedAndHostRestored == null) store.update { it.copy(hostChanges = it.hostChanges + "${scenario.id}: stopping videos and restoring the host did not finish within ${HOST_RESTORE_TIMEOUT_MILLIS / 1000} s") }
            }
        }
    }

    private fun blockedReasonOf(scenarioId: String, item: ScenarioItem, bindingResult: ActorBindingResult?, preflightResult: PreflightResult): String? = when {
        abortReason != null -> "guard: the run stopped after $abortReason"
        System.currentTimeMillis() > runDeadlineEpochMillis -> runBudgetReason
        bindingResult !is ActorBindingResult.Bound -> "preflight: actors:$scenarioId"
        else -> preflightResult.blockers.firstOrNull { it.blocks(scenarioId, item) }?.let { "preflight: ${it.checkName}" }
    }

    private suspend fun runItem(scenarioId: String, item: ScenarioItem, actors: BoundActors) {
        item.preconditionIn(actors, declaredCapabilities)?.let { precondition ->
            return finishWithoutRunning(scenarioId, item, precondition.outcome, precondition.reason, precondition.skipReason)
        }
        store.updateItem(scenarioId, item.id) { it.copy(outcome = ItemOutcome.Running, platforms = platformsOf(item, actors)) }
        val evidenceDirectory = runDirectory.resolve("evidence/$scenarioId/${item.id}")
        val result = itemRunner.run(item, actors, evidenceDirectory) { attempts -> store.updateItem(scenarioId, item.id) { it.copy(attempts = attempts) } }
        result.guardViolation?.let { abortReason = it }
        store.updateItem(scenarioId, item.id) { record ->
            record.copy(
                outcome = result.outcome,
                attempts = result.attempts,
                cleanup = result.cleanup,
                blockedReason = result.blockedReason.takeIf { result.outcome == ItemOutcome.Blocked },
                skipReason = result.skipReason?.wireName.takeIf { result.outcome == ItemOutcome.Skipped },
                skipNeeds = result.blockedReason.takeIf { result.outcome == ItemOutcome.Skipped },
            )
        }
    }

    private fun finishWithoutRunning(scenarioId: String, item: ScenarioItem, outcome: ItemOutcome, reason: String, skipReason: SkipReason?) {
        store.updateItem(scenarioId, item.id) { record: ItemRecord ->
            record.copy(
                outcome = outcome,
                blockedReason = reason.takeIf { outcome == ItemOutcome.Blocked },
                skipReason = skipReason?.wireName,
                skipNeeds = reason.takeIf { outcome == ItemOutcome.Skipped },
            )
        }
    }

    private fun platformsOf(item: ScenarioItem, actors: BoundActors): List<String> = item.actorsUsed.flatMap { actors.capabilitiesOf(it, declaredCapabilities) }.ifEmpty { declaredCapabilities }
        .filter { it.startsWith(PLATFORM_PREFIX) }.map { it.removePrefix(PLATFORM_PREFIX) }.distinct().sorted()

    private fun ScenarioItem.isSelected(scenarioId: String): Boolean = itemIds == null || id in itemIds || "$scenarioId/$id" in itemIds
}

private const val HOST_RESTORE_TIMEOUT_MILLIS = 30_000L
