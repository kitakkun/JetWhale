package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.OpRunRecord
import com.kitakkun.jetwhale.host.appqa.record.StateRunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.scenario.ActorBinding
import com.kitakkun.jetwhale.host.appqa.scenario.PLATFORM_PREFIX
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioItem
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioSource
import com.kitakkun.jetwhale.host.appqa.scenario.SkipReason
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import java.nio.file.Path

/**
 * The actors a scenario's items run on, once bound to sessions.
 *
 * @property sessionIds Per bound actor, the session it drives.
 * @property unboundActors Actors no session matched; items that use them are skipped.
 * @property capabilities Per bound actor, what its environment offers.
 */
class BoundActors(
    val targets: Map<String, ScenarioTarget>,
    val sessionIds: Map<String, String>,
    val bindings: Map<String, ActorBinding>,
    val unboundActors: Set<String>,
    val capabilities: Map<String, Set<String>>,
) {
    /**
     * What [actor] offers: its own capabilities and [declaredCapabilities], except that the platform
     * its app reports replaces any declared one.
     */
    fun capabilitiesOf(actor: String, declaredCapabilities: Set<String>): Set<String> {
        val own = capabilities[actor].orEmpty()
        val declared = if (own.any { it.startsWith(PLATFORM_PREFIX) }) declaredCapabilities.filterNot { it.startsWith(PLATFORM_PREFIX) } else declaredCapabilities
        return own + declared
    }

    /** These actors, with [actor]'s target, session and capabilities taken from [other], where it is bound. */
    fun withActorTakenFrom(actor: String, other: BoundActors): BoundActors = BoundActors(
        targets = targets + (actor to other.targets.getValue(actor)),
        sessionIds = sessionIds + (actor to other.sessionIds.getValue(actor)),
        bindings = bindings,
        unboundActors = unboundActors - actor,
        capabilities = capabilities + (actor to other.capabilities[actor].orEmpty()),
    )
}

/**
 * Why an item cannot run before it starts, decided from the item, the bound actors and the run so
 * far; null when it can run.
 *
 * @property reason What the item would need, worded to follow "needs".
 */
data class ItemPrecondition(val outcome: ItemOutcome, val reason: String, val skipReason: SkipReason?)

/**
 * Runs one item: reaches its states, runs its steps, retries a failure once when flaky retry is on
 * and the app's session is still there, then runs its cleanup. Each change is handed to [onAttemptChanged] as it happens, so a live view
 * fills in while the item runs.
 */
class ItemRunner(
    private val stepExecutor: StepExecutor,
    private val stateReacher: StateReacher,
    private val operationRunner: OperationRunner,
    private val flakyRetry: Boolean,
    private val supervisorEnabled: Boolean,
    private val itemWallMillis: Long,
) {
    /** @property guardViolation Set when the app called a host the guard does not allow; the run stops. */
    data class ItemRun(val outcome: ItemOutcome, val attempts: List<AttemptRecord>, val cleanup: List<OpRunRecord>, val blockedReason: String?, val skipReason: SkipReason?, val guardViolation: String?)

    suspend fun run(item: ScenarioItem, actors: BoundActors, evidenceDirectory: Path, onAttemptChanged: (List<AttemptRecord>) -> Unit): ItemRun {
        val attempts = mutableListOf<AttemptRecord>()
        var attemptResult = runAttempt(item, actors, evidenceDirectory.resolve("attempt-1"), attemptNumber = 1) { attempts.upsertAttemptAndNotify(it, onAttemptChanged) }
        var outcome = attemptResult.outcome
        if (outcome == ItemOutcome.Failed && flakyRetry && !attemptResult.sessionEnded) {
            attempts.upsertAttemptAndNotify(attemptResult.record, onAttemptChanged)
            attemptResult = runAttempt(item, actors, evidenceDirectory.resolve("attempt-2"), attemptNumber = 2) { attempts.upsertAttemptAndNotify(it, onAttemptChanged) }
            outcome = if (attemptResult.outcome == ItemOutcome.Passed) ItemOutcome.Flaky else ItemOutcome.Failed
        }
        attempts.upsertAttemptAndNotify(attemptResult.record, onAttemptChanged)
        val cleanup = item.cleanup.map { operationRunner.runOp(it, ResolutionScope.Scenario, actors.targets.values.firstOrNull()).record }
        val finalOutcome = if (outcome == ItemOutcome.Stopped && !supervisorEnabled) ItemOutcome.Blocked else outcome
        val blockedReason = attemptResult.blockedReason ?: "stopped, and the supervisor is off (config)".takeIf { finalOutcome == ItemOutcome.Blocked && outcome == ItemOutcome.Stopped }
        return ItemRun(finalOutcome, attempts.toList(), cleanup, blockedReason, attemptResult.skipReason, attemptResult.guardViolation)
    }

    private fun MutableList<AttemptRecord>.upsertAttemptAndNotify(record: AttemptRecord, onAttemptChanged: (List<AttemptRecord>) -> Unit) {
        val index = indexOfFirst { it.attempt == record.attempt }
        if (index >= 0) set(index, record) else add(record)
        onAttemptChanged(toList())
    }

    /** @property sessionEnded The attempt failed because an app's session ended during it. */
    private class AttemptResult(val record: AttemptRecord, val outcome: ItemOutcome, val blockedReason: String?, val skipReason: SkipReason?, val guardViolation: String?, val sessionEnded: Boolean)

    /**
     * One attempt's records as they grow, and how it ended.
     *
     * @property actorsConnectedAtStart The actors whose session was connected when the attempt began.
     */
    private class Attempt(val number: Int, val actorsConnectedAtStart: List<String>, private val onChanged: (AttemptRecord) -> Unit) {
        private val startedAt = System.currentTimeMillis()
        private val stateRecords = mutableListOf<StateRunRecord>()
        private val stepRecords = mutableListOf<StepRecord>()

        val elapsedMillis: Long get() = System.currentTimeMillis() - startedAt

        fun addState(record: StateRunRecord) {
            stateRecords += record
            onChanged(snapshot(ended = false))
        }

        fun addStep(record: StepRecord) {
            stepRecords += record
            onChanged(snapshot(ended = false))
        }

        fun endedResult(outcome: ItemOutcome, blockedReason: String?, skipReason: SkipReason?, guardViolation: String?) = AttemptResult(snapshot(ended = true), outcome, blockedReason, skipReason, guardViolation, sessionEnded = false)

        fun sessionEndedResult() = AttemptResult(snapshot(ended = true), ItemOutcome.Failed, blockedReason = null, skipReason = null, guardViolation = null, sessionEnded = true)

        private fun snapshot(ended: Boolean) = AttemptRecord(
            attempt = number,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = System.currentTimeMillis().takeIf { ended },
            states = stateRecords.toList(),
            steps = stepRecords.toList(),
        )
    }

    /**
     * Runs one attempt. An app whose session was connected when the attempt began and ends during it
     * crashed or disconnected, which fails the attempt rather than stopping or blocking it.
     */
    private suspend fun runAttempt(item: ScenarioItem, actors: BoundActors, evidenceDirectory: Path, attemptNumber: Int, onChanged: (AttemptRecord) -> Unit): AttemptResult {
        val attempt = Attempt(attemptNumber, actorsConnectedAtStart = item.actorsUsed.filter { actors.targets[it]?.isSessionConnected() == true }, onChanged)
        return reachStates(item, actors, evidenceDirectory, attempt) ?: runSteps(item, actors, evidenceDirectory, attempt)
    }

    /** Reaches the item's states; returns how the attempt ended when one could not be reached. */
    private suspend fun reachStates(item: ScenarioItem, actors: BoundActors, evidenceDirectory: Path, attempt: Attempt): AttemptResult? {
        for (ref in item.given) {
            val stateOutcome = stateReacher.reach(ref, actors.targets, actors.bindings, evidenceDirectory)
            val sessionEndedFailure = if (stateOutcome.record.reached) null else sessionEndedFailureOf(attempt, actors)
            if (sessionEndedFailure != null) {
                attempt.addState(stateOutcome.record.copy(detail = "$sessionEndedFailure; ${stateOutcome.record.detail}"))
                return attempt.sessionEndedResult()
            }
            attempt.addState(stateOutcome.record)
            stateOutcome.guardViolation?.let { return attempt.endedResult(ItemOutcome.Blocked, blockedReason = "guard: $it", skipReason = null, guardViolation = it) }
            stateOutcome.unsupportedPlatformReason?.let { return attempt.endedResult(ItemOutcome.Skipped, blockedReason = it, skipReason = SkipReason.PlatformUnavailable, guardViolation = null) }
            if (!stateOutcome.record.reached) return attempt.endedResult(ItemOutcome.Blocked, blockedReason = "state: ${ref.state} on ${ref.on}: ${stateOutcome.record.detail}", skipReason = null, guardViolation = null)
        }
        return null
    }

    private suspend fun runSteps(item: ScenarioItem, actors: BoundActors, evidenceDirectory: Path, attempt: Attempt): AttemptResult {
        for ((index, step) in item.steps.withIndex()) {
            if (attempt.elapsedMillis > itemWallMillis) return attempt.endedResult(ItemOutcome.Blocked, blockedReason = "budget: the item ran past ${itemWallMillis / 1000} s", skipReason = null, guardViolation = null)
            val result = stepExecutor.runStep(step, index, StepBinding(actors.targets) { it }, ResolutionScope.Scenario, evidenceDirectory.resolve("step-%02d".format(index)))
            val sessionEndedFailure = if (result.record.outcome == StepOutcome.Passed) null else sessionEndedFailureOf(attempt, actors)
            if (sessionEndedFailure != null) {
                attempt.addStep(result.record.copy(outcome = StepOutcome.Failed, failures = result.record.failures + sessionEndedFailure, stop = null))
                return attempt.sessionEndedResult()
            }
            attempt.addStep(result.record)
            result.guardViolation?.let { return attempt.endedResult(ItemOutcome.Blocked, blockedReason = "guard: $it", skipReason = null, guardViolation = it) }
            when (result.record.outcome) {
                StepOutcome.Passed, StepOutcome.Running -> Unit
                StepOutcome.Failed -> return attempt.endedResult(ItemOutcome.Failed, blockedReason = null, skipReason = null, guardViolation = null)
                StepOutcome.Stopped -> return attempt.endedResult(ItemOutcome.Stopped, blockedReason = null, skipReason = null, guardViolation = null)
                StepOutcome.Blocked -> return attempt.endedResult(ItemOutcome.Blocked, blockedReason = result.blockedReason, skipReason = null, guardViolation = null)
            }
        }
        return attempt.endedResult(ItemOutcome.Passed, blockedReason = null, skipReason = null, guardViolation = null)
    }

    /** Says which of the attempt's connected actors no longer have a session, as a failure; null while all do. */
    private suspend fun sessionEndedFailureOf(attempt: Attempt, actors: BoundActors): String? = attempt.actorsConnectedAtStart.filterNot { actors.targets.getValue(it).isSessionConnected() }
        .takeIf { it.isNotEmpty() }
        ?.let { "$SESSION_ENDED: the session of ${it.joinToString()} ended; the app crashed or disconnected" }
}

/** How a step failure starts when an app's session ended during the step. */
const val SESSION_ENDED = "session-ended"

/**
 * Decides from the item and the environment alone whether it is skipped before it starts: an actor
 * it uses is unbound, or the environment lacks what the item requires or what the binding of an actor
 * it uses requires of that actor.
 */
fun ScenarioItem.preconditionIn(actors: BoundActors, declaredCapabilities: Set<String>): ItemPrecondition? {
    skip?.let { return ItemPrecondition(ItemOutcome.Skipped, reason = it.needs, skipReason = it.reason) }
    val unbound = actorsUsed intersect actors.unboundActors
    if (unbound.isNotEmpty()) {
        val requiredPlatforms = unbound.flatMap { actors.bindings[it]?.requires.orEmpty() }.filter { it.startsWith(PLATFORM_PREFIX) }
        val skipReason = if (requiredPlatforms.isEmpty()) SkipReason.DevicesUnavailable else SkipReason.PlatformUnavailable
        val neededSessionsText = if (unbound.size == 1) "a session that matches actor ${unbound.single()}" else "sessions that match actors ${unbound.sorted().joinToString()}"
        return ItemPrecondition(ItemOutcome.Skipped, reason = neededSessionsText + requiredPlatforms.joinToString(prefix = " on ").takeIf { requiredPlatforms.isNotEmpty() }.orEmpty(), skipReason = skipReason)
    }
    val offered = actorsUsed.flatMap { actors.capabilitiesOf(it, declaredCapabilities) }.ifEmpty { declaredCapabilities }
    val missingForActors = actorsUsed.flatMap { actor -> actors.bindings[actor]?.requires.orEmpty().filterNot { it in actors.capabilitiesOf(actor, declaredCapabilities) } }
    val missing = (requires.filterNot(offered::contains) + missingForActors).distinct()
    if (missing.isEmpty()) return null
    val skipReason = when {
        missing.any { it.startsWith("hardware:") } -> SkipReason.HardwareUnavailable
        missing.any { it.startsWith(PLATFORM_PREFIX) } -> SkipReason.PlatformUnavailable
        else -> SkipReason.DevicesUnavailable
    }
    return ItemPrecondition(ItemOutcome.Skipped, reason = "${missing.joinToString()}, which the environment lacks", skipReason = skipReason)
}

/** An item that has not started: what the record shows for it until it runs. */
fun pendingItemRecord(scenarioId: String, item: ScenarioItem, plan: List<String>, itemSha256: String, sourceFileSha256: Map<String, String>) = ItemRecord(
    scenarioId = scenarioId,
    id = item.id,
    title = item.title,
    intent = item.intent,
    hypothesis = item.hypothesis,
    sources = item.sources.map(::sourceLabel),
    actors = item.actorsUsed.toList(),
    platforms = emptyList(),
    plan = plan,
    outcome = ItemOutcome.Pending,
    attempts = emptyList(),
    cleanup = emptyList(),
    skipReason = null,
    skipNeeds = null,
    blockedReason = null,
    itemSha256 = itemSha256,
    sourceFileSha256 = sourceFileSha256,
)

fun sourceLabel(source: ScenarioSource): String = when (source) {
    is ScenarioSource.DiffHunk -> "diff ${source.path}:${source.lines.first}-${source.lines.last}"
    is ScenarioSource.CodeLocation -> "code ${source.path}" + source.lines?.let { ":${it.first}-${it.last}" }.orEmpty()
    is ScenarioSource.SpecSection -> "spec ${source.ref}"
    is ScenarioSource.PullRequestText -> "pr \"${source.quote}\""
}
