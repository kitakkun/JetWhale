package com.kitakkun.jetwhale.host.appqa.run

import com.kitakkun.jetwhale.host.appqa.config.EvidenceSettings
import com.kitakkun.jetwhale.host.appqa.record.EvidenceRecord
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.record.StopReason
import com.kitakkun.jetwhale.host.appqa.record.StopRecord
import com.kitakkun.jetwhale.host.appqa.record.UiSettleRecord
import com.kitakkun.jetwhale.host.appqa.scenario.Capture
import com.kitakkun.jetwhale.host.appqa.scenario.Condition
import com.kitakkun.jetwhale.host.appqa.scenario.Expectation
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioPlanRenderer
import com.kitakkun.jetwhale.host.appqa.scenario.ScenarioStep
import com.kitakkun.jetwhale.host.appqa.scenario.StepAction
import com.kitakkun.jetwhale.host.appqa.scenario.actor
import com.kitakkun.jetwhale.host.appqa.target.CollectedEvidence
import com.kitakkun.jetwhale.host.appqa.target.NodeSelection
import com.kitakkun.jetwhale.host.appqa.target.NodeTreeCapture
import com.kitakkun.jetwhale.host.appqa.target.RequestLog
import com.kitakkun.jetwhale.host.appqa.target.ScenarioTarget
import com.kitakkun.jetwhale.host.appqa.target.TargetNode
import com.kitakkun.jetwhale.host.appqa.target.selectNode
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * @property blockedReason Set when the environment, not the app, kept the step from running.
 * @property guardViolation Set when the app was seen calling a host the guard does not allow.
 */
data class StepResult(
    val record: StepRecord,
    val blockedReason: String?,
    val guardViolation: String?,
    val actionOutput: JsonElement?,
)

/**
 * How a step's names map to sessions: a scenario step names its actor; a state's recipe step runs
 * on the actor the state is reached on.
 */
class StepBinding(
    private val targets: Map<String, ScenarioTarget>,
    private val actorOf: (String) -> String,
) {
    fun actorOf(name: String): String = actorOf.invoke(name)

    fun targetOf(name: String): ScenarioTarget? = targets[actorOf(name)]
}

/**
 * Runs one step: its action, then a wait for the actor's UI to settle, then its `until`, then its
 * expectations, polled until they hold or the step's time runs out; one with a hold then has to keep
 * holding. Whether the item passes rests on the expectations alone.
 *
 * @param uiQuietMillis How long the actor's UI tree has to stay unchanged after an action before the
 *   step checks anything, so that neither a check nor the next step's node is read from a screen the
 *   action has not changed yet.
 * @param feedbackMillis How soon an action on the actor's UI has to change its UI tree; the step
 *   records one that changed nothing in that time.
 * @param runDirectory The run's directory, which the evidence paths in the record are relative to.
 */
class StepExecutor(
    private val operationRunner: OperationRunner,
    private val resolver: TemplateResolver,
    private val masker: EvidenceMasker,
    private val plan: ScenarioPlanRenderer,
    private val guard: EnvironmentGuard,
    private val evidenceSettings: EvidenceSettings,
    private val defaultTimeoutMillis: Long,
    private val uiQuietMillis: Long,
    private val feedbackMillis: Long,
    private val runDirectory: Path,
) {
    suspend fun runStep(step: ScenarioStep, index: Int, binding: StepBinding, scope: ResolutionScope, evidenceDirectory: Path): StepResult {
        val timeWindow = openTimeWindow(step, binding, scope, evidenceDirectory)
        val progress = runPhases(step, timeWindow, ConditionEvaluator(binding = binding, stepActor = step.on, operationRunner = operationRunner, resolver = resolver, plan = plan), binding)
        return StepResult(
            record = StepRecord(
                index = index,
                on = binding.actorOf(step.on),
                sentence = plan.stepSentence(step),
                actionSentence = plan.actionSentence(step),
                startedAtEpochMillis = timeWindow.startedAtEpochMillis,
                endedAtEpochMillis = System.currentTimeMillis(),
                outcome = progress.outcome,
                failures = progress.failures.map(masker::maskText),
                stop = progress.stop?.let { stop -> stop.copy(message = masker.maskText(stop.message), candidates = stop.candidates.map(masker::maskText)) },
                captured = if (progress.outcome == StepOutcome.Passed) captureValues(step, binding, timeWindow) else emptyMap(),
                operations = timeWindow.operationRecords.toList(),
                evidence = collectEvidence(timeWindow.requestMarks.keys.toList(), binding, timeWindow.startedAtEpochMillis, evidenceDirectory),
                judgedByCoordinates = step.action is StepAction.TapPoint || step.action is StepAction.Swipe,
                localeSensitive = step.isLocaleSensitive(),
                uiSettle = timeWindow.uiSettle,
                noVisibleResponseWithinMillis = timeWindow.noVisibleResponseWithinMillis,
            ),
            blockedReason = progress.blockedReason?.let(masker::maskText),
            guardViolation = guardViolationIn(timeWindow.requestMarks.keys.toList(), binding, timeWindow),
            actionOutput = timeWindow.actionOutput,
        )
    }

    /** Marks where each actor the step touches stands, so the step sees only what happens during it. */
    private suspend fun openTimeWindow(step: ScenarioStep, binding: StepBinding, scope: ResolutionScope, evidenceDirectory: Path): StepTimeWindow {
        val startedAt = System.currentTimeMillis()
        val involvedActors = (listOf(step.on) + (listOfNotNull(step.until) + step.expectations.map(Expectation::condition)).mapNotNull(Condition::actor)).map(binding::actorOf).distinct()
        return StepTimeWindow(
            startedAtEpochMillis = startedAt,
            requestMarks = involvedActors.mapNotNull { actor -> binding.targetOf(actor)?.let { actor to it.markRequests() } }.toMap(),
            evidenceDirectory = evidenceDirectory,
            scope = scope,
        )
    }

    private suspend fun runPhases(step: ScenarioStep, timeWindow: StepTimeWindow, evaluator: ConditionEvaluator, binding: StepBinding): PhaseProgress {
        val timeoutMillis = step.timeoutMillis ?: defaultTimeoutMillis
        step.action?.let { action ->
            val target = binding.targetOf(step.on) ?: return PhaseProgress.blocked("the step's actor is bound to no session")
            val actionProgress = runAction(action, step.actionRunCount, target, timeWindow, deadline = System.currentTimeMillis() + timeoutMillis)
            if (actionProgress.outcome != StepOutcome.Passed) return actionProgress
            waitForUiTreeToSettle(target, timeWindow, deadline = System.currentTimeMillis() + timeoutMillis)
        }
        step.until?.let { until ->
            val waited = waitUntil(until, timeWindow, evaluator, deadline = System.currentTimeMillis() + timeoutMillis)
            if (waited.outcome != StepOutcome.Passed) return waited
        }
        return checkExpectations(step.expectations, timeWindow, evaluator, deadline = System.currentTimeMillis() + timeoutMillis)
    }

    private suspend fun runAction(action: StepAction, actionRunCount: Int, target: ScenarioTarget, timeWindow: StepTimeWindow, deadline: Long): PhaseProgress = try {
        ActionPerformer(target, operationRunner, resolver, timeWindow, actionRunCount).runAction(action, deadline)
    } catch (e: UnresolvedReferenceException) {
        PhaseProgress.blocked(e.message.orEmpty())
    }

    /**
     * Waits until [target]'s UI tree has looked the same for [uiQuietMillis], or [deadline] passes, and
     * records on [timeWindow] how it settled; records nothing when the tree cannot be read at all.
     * After an action on the UI it also waits, within [deadline], until the tree differs from the one
     * the action found or [feedbackMillis] have passed, and records an action that changed nothing.
     */
    private suspend fun waitForUiTreeToSettle(target: ScenarioTarget, timeWindow: StepTimeWindow, deadline: Long) {
        val startedAt = System.currentTimeMillis()
        val firstRoots = (target.captureNodeTree() as? NodeTreeCapture.Captured)?.roots ?: return
        val changeTracker = UiTreeChangeTracker(firstRoots, rootsBeforeAction = timeWindow.nodeTreeRootsBeforeAction)
        while (System.currentTimeMillis() < deadline) {
            val isAwaitingVisibleResponse = changeTracker.changedSinceAction == false && System.currentTimeMillis() - startedAt < feedbackMillis
            if (changeTracker.unchangedMillis >= uiQuietMillis && !isAwaitingVisibleResponse) break
            delay(UI_SETTLE_POLL_INTERVAL_MILLIS)
            val roots = (target.captureNodeTree() as? NodeTreeCapture.Captured)?.roots
            if (roots == null) {
                timeWindow.uiSettle = UiSettleRecord(quietMillis = uiQuietMillis, waitedMillis = System.currentTimeMillis() - startedAt, settled = false)
                return
            }
            changeTracker.recordLook(roots)
        }
        val waitedMillis = System.currentTimeMillis() - startedAt
        timeWindow.uiSettle = UiSettleRecord(quietMillis = uiQuietMillis, waitedMillis = waitedMillis, settled = changeTracker.unchangedMillis >= uiQuietMillis)
        if (changeTracker.changedSinceAction == false && waitedMillis >= feedbackMillis) timeWindow.noVisibleResponseWithinMillis = feedbackMillis
    }

    private suspend fun waitUntil(condition: Condition, timeWindow: StepTimeWindow, evaluator: ConditionEvaluator, deadline: Long): PhaseProgress {
        while (true) {
            timeWindow.clearCachedScreens()
            when (val verdict = evaluator.evaluate(condition, timeWindow)) {
                is ConditionVerdict.Holds -> return PhaseProgress.Passed

                is ConditionVerdict.Ambiguous -> return PhaseProgress.stopped(StopReason.Ambiguous, verdict.detail, verdict.candidates)

                is ConditionVerdict.Unavailable -> return PhaseProgress.blocked(verdict.reason)

                is ConditionVerdict.Pending -> if (System.currentTimeMillis() >= deadline) {
                    val reason = if (verdict.nodeMissing) StopReason.NotFound else StopReason.UntilTimeout
                    return PhaseProgress.stopped(reason, "waited until ${plan.conditionText(condition)}: ${verdict.detail}", candidates = emptyList())
                }
            }
            delay(POLL_INTERVAL_MILLIS)
        }
    }

    private suspend fun checkExpectations(expectations: List<Expectation>, timeWindow: StepTimeWindow, evaluator: ConditionEvaluator, deadline: Long): PhaseProgress {
        while (true) {
            timeWindow.clearCachedScreens()
            val verdicts = expectations.map { evaluator.evaluate(it.condition, timeWindow) }
            progressCutShortBy(verdicts)?.let { return it }
            if (verdicts.all { it is ConditionVerdict.Holds }) return checkExpectationsWithHoldKeepHolding(expectations.filter { it.holdMillis != null }, timeWindow, evaluator)
            if (System.currentTimeMillis() >= deadline) {
                val failures = failuresOf(expectations, verdicts) { expectation, pending -> "expected ${plan.conditionText(expectation.condition)}: ${pending.detail}" }
                return PhaseProgress(StepOutcome.Failed, failures = failures, stop = null, blockedReason = null)
            }
            delay(POLL_INTERVAL_MILLIS)
        }
    }

    /**
     * Looks again at each expectation with a hold, from the moment the step's expectations all held
     * until its hold is over, and fails the step at the first look one no longer holds.
     */
    private suspend fun checkExpectationsWithHoldKeepHolding(expectationsWithHold: List<Expectation>, timeWindow: StepTimeWindow, evaluator: ConditionEvaluator): PhaseProgress {
        val heldSince = System.currentTimeMillis()
        var checkedForMillis = 0L
        while (true) {
            val expectationsWithHoldRemaining = expectationsWithHold.filter { requireNotNull(it.holdMillis) > checkedForMillis }
            if (expectationsWithHoldRemaining.isEmpty()) return PhaseProgress.Passed
            delay(POLL_INTERVAL_MILLIS)
            checkedForMillis = System.currentTimeMillis() - heldSince
            progressEndingHold(expectationsWithHoldRemaining, checkedForMillis, timeWindow, evaluator)?.let { return it }
        }
    }

    /** Looks once at expectations that all held [heldForMillis] ago; returns how the step ends when one no longer holds. */
    private suspend fun progressEndingHold(expectations: List<Expectation>, heldForMillis: Long, timeWindow: StepTimeWindow, evaluator: ConditionEvaluator): PhaseProgress? {
        timeWindow.clearCachedScreens()
        val verdicts = expectations.map { evaluator.evaluate(it.condition, timeWindow) }
        progressCutShortBy(verdicts)?.let { return it }
        val failures = failuresOf(expectations, verdicts) { expectation, pending ->
            "expected ${plan.conditionText(expectation.condition)} to hold for ${expectation.holdMillis} ms; it stopped holding after $heldForMillis ms: ${pending.detail}"
        }
        return PhaseProgress(StepOutcome.Failed, failures = failures, stop = null, blockedReason = null).takeIf { failures.isNotEmpty() }
    }

    /** Each expectation that did not hold, worded by [failureText]. */
    private fun failuresOf(expectations: List<Expectation>, verdicts: List<ConditionVerdict>, failureText: (Expectation, ConditionVerdict.Pending) -> String): List<String> = expectations.zip(verdicts).mapNotNull { (expectation, verdict) ->
        (verdict as? ConditionVerdict.Pending)?.let { failureText(expectation, it) }
    }

    /** How a look ends the step before any verdict: stopped on an ambiguous selector, or blocked. */
    private fun progressCutShortBy(verdicts: List<ConditionVerdict>): PhaseProgress? {
        verdicts.filterIsInstance<ConditionVerdict.Ambiguous>().firstOrNull()?.let { return PhaseProgress.stopped(StopReason.Ambiguous, it.detail, it.candidates) }
        return verdicts.filterIsInstance<ConditionVerdict.Unavailable>().firstOrNull()?.let { PhaseProgress.blocked(it.reason) }
    }

    private suspend fun captureValues(step: ScenarioStep, binding: StepBinding, timeWindow: StepTimeWindow): Map<String, String> = step.captures.mapNotNull { capture ->
        val value = when (capture) {
            is Capture.FromOutput -> timeWindow.actionOutput?.atPointer(capture.path)?.let { if (it is JsonPrimitive) it.content else it.toString() }

            is Capture.FromNode -> {
                val tree = binding.targetOf(capture.on)?.captureNodeTree() as? NodeTreeCapture.Captured
                val node = (tree?.let { selectNode(it.roots, capture.selector) } as? NodeSelection.Unique)?.node
                val text = node?.editableText ?: node?.text
                capture.regex?.let { regex -> text?.let { regex.find(it)?.groupValues?.getOrNull(1) } } ?: text
            }
        } ?: return@mapNotNull null
        resolver.capture(capture.name, value, fromSecret = resolver.containsSecret(value))
        capture.name to masker.maskText(value)
    }.toMap()

    /** Keeps the evidence the config leaves on; the files a provider wrote for evidence it turned off are deleted. */
    private suspend fun collectEvidence(actors: List<String>, binding: StepBinding, startedAt: Long, evidenceDirectory: Path): List<EvidenceRecord> {
        if (!evidenceSettings.enabled) return emptyList()
        return actors.flatMap { actor ->
            val directory = Files.createDirectories(evidenceDirectory.resolve(actor))
            val (keptEvidence, disabledEvidence) = binding.targetOf(actor)?.collectEvidence(startedAt, System.currentTimeMillis(), directory).orEmpty()
                .partition { it.providerId !in evidenceSettings.disabledProviderIds && it.kind !in evidenceSettings.disabledKinds }
            disabledEvidence.forEach { evidence -> evidence.file?.let(Files::deleteIfExists) }
            keptEvidence.map { it.writeMaskedToFile(actor, directory) }
        }
    }

    private fun CollectedEvidence.writeMaskedToFile(actor: String, directory: Path): EvidenceRecord {
        val written = when {
            json != null -> Files.writeString(directory.resolve("$providerId-$kind.json"), Json.encodeToString(masker.maskJson(json, providerId)))
            text != null -> Files.writeString(directory.resolve("$providerId-$kind.txt"), masker.maskText(text))
            else -> file
        }
        return EvidenceRecord(
            actor = actor,
            providerId = providerId,
            providerVersion = providerVersion,
            kind = kind,
            title = title,
            description = description,
            mediaType = mediaType,
            path = written?.let { runDirectory.relativize(it).invariantSeparatorsPathString },
            json = null,
            text = null,
        )
    }

    private suspend fun guardViolationIn(actors: List<String>, binding: StepBinding, timeWindow: StepTimeWindow): String? = actors.firstNotNullOfOrNull { actor ->
        val mark = timeWindow.requestMarks[actor] ?: return@firstNotNullOfOrNull null
        val requests = (binding.targetOf(actor)?.requestsSince(mark) as? RequestLog.Observed)?.requests.orEmpty()
        requests.firstNotNullOfOrNull { request -> guard.refusalOfUrl(request.url)?.let { "$actor's app called ${request.method} ${request.url}: $it" } }
    }
}

/**
 * What the looks at an actor's UI tree after a step's action have seen: how long the tree has stayed
 * the same, and whether it has changed at all from the tree the action found.
 *
 * @param rootsBeforeAction The tree the action found; null when it found none.
 */
private class UiTreeChangeTracker(firstRoots: List<TargetNode>, rootsBeforeAction: List<TargetNode>?) {
    private var lastRoots = firstRoots
    private var unchangedSinceEpochMillis = System.currentTimeMillis()

    /** Whether the tree has changed since the action; null when the action found no tree to compare with. */
    var changedSinceAction: Boolean? = rootsBeforeAction?.let { it != firstRoots }
        private set

    val unchangedMillis: Long get() = System.currentTimeMillis() - unchangedSinceEpochMillis

    fun recordLook(roots: List<TargetNode>) {
        if (roots == lastRoots) return
        lastRoots = roots
        unchangedSinceEpochMillis = System.currentTimeMillis()
        if (changedSinceAction != null) changedSinceAction = true
    }
}

/** How far a step got through its action, wait and expectations. */
data class PhaseProgress(
    val outcome: StepOutcome,
    val failures: List<String>,
    val stop: StopRecord?,
    val blockedReason: String?,
) {
    companion object {
        val Passed = PhaseProgress(StepOutcome.Passed, failures = emptyList(), stop = null, blockedReason = null)

        fun blocked(reason: String) = PhaseProgress(StepOutcome.Blocked, failures = emptyList(), stop = null, blockedReason = reason)

        fun stopped(reason: StopReason, message: String, candidates: List<String>) = PhaseProgress(
            outcome = StepOutcome.Stopped,
            failures = emptyList(),
            stop = StopRecord(reason = reason, message = message, candidates = candidates),
            blockedReason = null,
        )
    }
}

private fun ScenarioStep.isLocaleSensitive(): Boolean {
    val actionSelector = when (val action = action) {
        is StepAction.NodeAction -> action.selector
        is StepAction.TapNode -> action.selector
        else -> null
    }
    val conditionSelectors = (listOfNotNull(until) + expectations.map(Expectation::condition)).mapNotNull { (it as? Condition.Node)?.selector }
    return (listOfNotNull(actionSelector) + conditionSelectors).any { it.testTag == null && it.isLocaleSensitive }
}

private const val POLL_INTERVAL_MILLIS = 250L
private const val UI_SETTLE_POLL_INTERVAL_MILLIS = 50L
