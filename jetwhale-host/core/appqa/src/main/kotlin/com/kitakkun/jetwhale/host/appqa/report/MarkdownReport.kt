package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import com.kitakkun.jetwhale.host.appqa.record.StateRunRecord
import com.kitakkun.jetwhale.host.appqa.record.StepRecord

/**
 * Renders a run as Markdown, findings first. It reads the same record the host's screen shows; the
 * evaluator's and judge's sections fill slots and never change a verdict.
 *
 * @param labels The project's label for each finding category.
 */
class MarkdownReport(private val labels: Map<String, String>) {

    fun render(record: RunRecord, evaluation: Evaluation?, judgment: Judgment?, disputes: Disputes?): String = buildString {
        val observations = record.observations()
        appendSummary(record)
        appendPreflight(record)
        appendActorRebinds(record)
        appendFindings(record, observations, evaluation, disputes)
        appendObservations(observations, evaluation)
        appendBlocked(record)
        appendSkipped(record)
        appendCoverage(record)
        appendUnitTestCandidates(record)
        appendJudgment(judgment, evaluation)
        appendItems(record)
    }

    private fun StringBuilder.appendSummary(record: RunRecord) {
        val verdict = record.overallVerdict()
        appendLine("## App QA: ${verdict.label}")
        appendLine()
        val counts = ItemOutcome.entries.mapNotNull { outcome -> record.items.count { it.outcome == outcome }.takeIf { it > 0 }?.let { "$it ${outcome.name.lowercase()}" } }
        appendLine("Run `${record.runId}` · ${record.phase.name.lowercase()} · ${counts.joinToString(" · ")}")
        appendLine()
        appendLine("- Host ${record.environment.hostVersion}; ${record.environment.guard}")
        record.environment.actors.forEach { (actor, environment) -> appendLine("- $actor: ${environment.entries.filter { it.key != "plugins" && it.key != "device" }.joinToString { "${it.key} ${it.value}" }}") }
        record.features.disabled.forEach { appendLine("- $it") }
        record.features.budgetsHit.forEach { appendLine("- budget hit: $it") }
        record.aborted?.let { appendLine("- **Aborted:** $it") }
        record.hostChanges.forEach { appendLine("- host: $it") }
        appendLine()
    }

    private fun StringBuilder.appendPreflight(record: RunRecord) {
        if (record.preflight.isEmpty()) return
        appendLine("### Preflight")
        appendLine()
        record.preflight.forEach { check ->
            appendLine("- ${if (check.passed) "✅" else "❌"} `${check.name}` (${check.durationMillis} ms): ${escape(check.detail)}" + (check.fixAttempted?.let { "; tried: $it" }.orEmpty()))
        }
        appendLine()
    }

    private fun StringBuilder.appendActorRebinds(record: RunRecord) {
        if (record.actorRebinds.isEmpty()) return
        appendLine("### Sessions that ended")
        appendLine()
        record.actorRebinds.forEach { rebind ->
            val outcomeText = rebind.sessionId?.let { "bound to session $it" } ?: "not bound again: ${rebind.failure.orEmpty()}"
            val launchText = rebind.launchSummary?.let { "launch: $it; " }.orEmpty()
            val seconds = (rebind.endedAtEpochMillis - rebind.startedAtEpochMillis) / 1000
            appendLine("- ${if (rebind.sessionId != null) "🔄" else "❌"} `${rebind.actor}` before `${rebind.scenarioId}/${rebind.itemId}`: session ${rebind.endedSessionId} ended; ${escape(launchText + outcomeText)} ($seconds s)")
        }
        appendLine()
    }

    /**
     * Failed and flaky items, every item the evaluator categorized or the supervisor disputed,
     * whatever its outcome — a stopped item can still be a finding — and every observation the
     * evaluator categorized, ordered by severity.
     */
    private fun StringBuilder.appendFindings(record: RunRecord, observations: List<RunObservation>, evaluation: Evaluation?, disputes: Disputes?) {
        val evaluations = evaluation?.items.orEmpty().associateBy(ItemEvaluation::id)
        val disputesByItemId = disputes?.items.orEmpty().associateBy(ItemDispute::id)
        val observationEvaluations = evaluation?.observations.orEmpty().associateBy(ObservationEvaluation::id)
        val itemFindings = record.items.filter { it.outcome == ItemOutcome.Failed || it.outcome == ItemOutcome.Flaky || it.qualifiedId in evaluations || it.qualifiedId in disputesByItemId }.map { item ->
            severityRank(evaluations[item.qualifiedId]?.severity) to buildString { appendFinding(item, evaluations[item.qualifiedId], disputesByItemId[item.qualifiedId]) }
        }
        val observationFindings = observations.mapNotNull { observation ->
            val observationEvaluation = observationEvaluations[observation.id] ?: return@mapNotNull null
            val category = observationEvaluation.category ?: return@mapNotNull null
            severityRank(observationEvaluation.severity) to buildString { appendObservationFinding(observation, category, observationEvaluation) }
        }
        val findings = itemFindings + observationFindings
        if (findings.isEmpty()) return
        appendLine("### Findings")
        appendLine()
        findings.sortedBy { it.first }.forEach { append(it.second) }
        appendLine()
    }

    private fun StringBuilder.appendFinding(item: ItemRecord, itemEvaluation: ItemEvaluation?, dispute: ItemDispute?) {
        val categoryText = itemEvaluation?.category?.let(::labeledCategory)
            ?: if (item.outcome == ItemOutcome.Flaky) "flaky" else "not yet categorized"
        appendLine("- **${escape(item.title)}** `${item.qualifiedId}` ${item.outcome.name.lowercase()} — $categoryText${itemEvaluation?.severity?.let { ", $it" }.orEmpty()}")
        item.hypothesis?.let { appendLine("  - probes: ${escape(it)}") }
        dispute?.let { appendLine("  - disputed: ${escape(it.reason)}") }
        itemEvaluation?.summary?.takeIf(String::isNotBlank)?.let { appendLine("  - ${escape(it)}") }
        itemEvaluation?.basis?.takeIf(List<String>::isNotEmpty)?.let { appendLine("  - basis: ${it.joinToString(transform = ::escape)}${itemEvaluation.confidence?.let { confidence -> " (confidence: $confidence)" }.orEmpty()}") }
        item.attempts.forEach { attempt ->
            val prefix = if (item.attempts.size > 1) "attempt ${attempt.attempt}: " else ""
            attempt.states.filterNot(StateRunRecord::reached).forEach { appendLine("  - ${prefix}state ${it.state} on ${it.on}: ${escape(it.detail)}") }
            attempt.steps.flatMap(StepRecord::failures).forEach { appendLine("  - $prefix${escape(it)}") }
            attempt.steps.mapNotNull(StepRecord::stop).forEach { appendLine("  - $prefix${it.reason.wireName}: ${escape(it.message)}") }
        }
    }

    private fun StringBuilder.appendObservationFinding(observation: RunObservation, category: String, observationEvaluation: ObservationEvaluation) {
        appendLine("- **${escape(observation.actionSentence)}** `${observation.id}` observed ${occurrenceText(observation.occurrenceCount)} — ${labeledCategory(category)}${observationEvaluation.severity?.let { ", $it" }.orEmpty()}")
        appendLine("  - ${observation.observedText}, in ${observation.qualifiedItemIds.joinToString { "`$it`" }}")
        observationEvaluation.summary.takeIf(String::isNotBlank)?.let { appendLine("  - ${escape(it)}") }
        observationEvaluation.basis.takeIf(List<String>::isNotEmpty)?.let { appendLine("  - basis: ${it.joinToString(transform = ::escape)}") }
    }

    /** Every action, in an item that passed or not, that changed nothing on its actor's UI in time, with how the evaluator read it. */
    private fun StringBuilder.appendObservations(observations: List<RunObservation>, evaluation: Evaluation?) {
        if (observations.isEmpty()) return
        val observationEvaluations = evaluation?.observations.orEmpty().associateBy(ObservationEvaluation::id)
        appendLine("### Observations")
        appendLine()
        observations.forEach { observation ->
            appendLine("- `${observation.id}` `${observation.scenarioId}` action (${escape(observation.actionSentence)}): ${observation.observedText}; ${occurrenceText(observation.occurrenceCount)}, in ${observation.qualifiedItemIds.joinToString { "`$it`" }}")
            observationEvaluations[observation.id]?.let { observationEvaluation ->
                val category = observationEvaluation.category
                appendLine(if (category != null) "  - evaluated: ${labeledCategory(category)}, under Findings" else "  - evaluated: no finding — ${escape(observationEvaluation.summary)}")
            }
        }
        appendLine()
    }

    private fun occurrenceText(count: Int): String = if (count == 1) "once" else "$count times"

    private fun labeledCategory(category: String): String = labels[category]?.takeIf { it != category }?.let { "$category ($it)" } ?: category

    private fun severityRank(severity: String?): Int = when (severity) {
        "blocker" -> 0
        "major" -> 1
        "minor" -> 2
        else -> 3
    }

    private fun StringBuilder.appendBlocked(record: RunRecord) {
        val blocked = record.items.filter { it.outcome == ItemOutcome.Blocked || it.outcome == ItemOutcome.Stopped }
        if (blocked.isEmpty()) return
        appendLine("### Blocked and stopped")
        appendLine()
        blocked.forEach { item ->
            val stop = item.attempts.lastOrNull()?.steps?.lastOrNull()?.stop
            val reason = item.blockedReason ?: stop?.let { "${it.reason.wireName}: ${it.message}" } ?: item.outcome.name.lowercase()
            appendLine("- `${item.qualifiedId}` ${item.outcome.name.lowercase()}: ${escape(reason)}")
            stop?.candidates?.take(MAX_CANDIDATES_SHOWN)?.forEach { appendLine("  - candidate: ${escape(it)}") }
        }
        appendLine()
    }

    private fun StringBuilder.appendSkipped(record: RunRecord) {
        val skipped = record.items.filter { it.outcome == ItemOutcome.Skipped }
        if (skipped.isEmpty()) return
        appendLine("### Skipped")
        appendLine()
        skipped.forEach { appendLine("- `${it.qualifiedId}` (${it.skipReason}): needs ${escape(it.skipNeeds.orEmpty())}") }
        appendLine()
    }

    private fun StringBuilder.appendCoverage(record: RunRecord) {
        val coverage = record.coverage
        appendLine("### Coverage")
        appendLine()
        if (coverage == null || !coverage.checked) {
            appendLine("Not checked: no diff was given, or coverage is off.")
            appendLine()
            return
        }
        appendLine("Against `${coverage.diffBase ?: "the given diff"}`: ${coverage.covered.size} covered, ${coverage.uncovered.size} uncovered, ${coverage.coveredByTests.size} covered by tests, ${coverage.excluded.size} excluded.")
        appendLine()
        coverage.uncovered.forEach { appendLine("- ❌ `${it.hunk}`: ${escape(it.note)}") }
        coverage.coveredByTests.forEach { appendLine("- 🧪 `${it.hunk}`: ${escape(it.note)}") }
        if (coverage.excluded.isNotEmpty()) {
            appendLine()
            appendLine("<details><summary>Excluded (${coverage.excluded.size})</summary>")
            appendLine()
            coverage.excluded.forEach { appendLine("- `${it.hunk}`: ${escape(it.note)}") }
            appendLine()
            appendLine("</details>")
        }
        appendLine()
    }

    private fun StringBuilder.appendUnitTestCandidates(record: RunRecord) {
        if (record.unitTestCandidates.isEmpty()) return
        appendLine("### Unit-test candidates")
        appendLine()
        record.unitTestCandidates.forEach { appendLine("- ${escape(it.expectation)} (${escape(it.source)})") }
        appendLine()
    }

    private fun StringBuilder.appendJudgment(judgment: Judgment?, evaluation: Evaluation?) {
        if (judgment == null && evaluation?.assumptions.isNullOrEmpty()) return
        appendLine("### Summary")
        appendLine()
        judgment?.summary?.takeIf(String::isNotBlank)?.let { appendLine(escape(it)).also { appendLine() } }
        judgment?.risks?.forEach { appendLine("- risk: ${escape(it)}") }
        evaluation?.assumptions?.forEach { appendLine("- assumption: ${escape(it)}") }
        judgment?.keptItems?.forEach { appendLine("- kept: `${escape(it)}`") }
        appendLine()
    }

    private fun StringBuilder.appendItems(record: RunRecord) {
        appendLine("<details><summary>Items (${record.items.size})</summary>")
        appendLine()
        record.items.forEach { item -> appendItem(item) }
        appendLine("</details>")
    }

    private fun StringBuilder.appendItem(item: ItemRecord) {
        appendLine("#### ${OUTCOME_MARKS[item.outcome]} `${item.qualifiedId}` ${escape(item.title)}")
        appendLine()
        appendLine("_${escape(item.intent)}_ — ${item.sources.joinToString(transform = ::escape)}")
        item.hypothesis?.let { appendLine("Probes: ${escape(it)}") }
        appendLine()
        item.plan.forEach { appendLine("- ${escape(it)}") }
        item.attempts.forEach { attempt ->
            attempt.steps.forEach { step ->
                val marks = listOfNotNull(
                    "coordinates".takeIf { step.judgedByCoordinates },
                    "locale-sensitive".takeIf { step.localeSensitive },
                    "UI still changing after ${step.uiSettle?.waitedMillis} ms".takeIf { step.uiSettle?.settled == false },
                    step.noVisibleResponseWithinMillis?.let { "no visible response within $it ms" },
                )
                appendLine("  - attempt ${attempt.attempt} step ${step.index}: ${step.outcome.name.lowercase()} in ${(step.endedAtEpochMillis ?: step.startedAtEpochMillis) - step.startedAtEpochMillis} ms${marks.takeIf { it.isNotEmpty() }?.joinToString(prefix = " (", postfix = ")").orEmpty()}")
            }
        }
        appendLine()
    }

    /** App text, evidence and agent text are shown as text; anything that would render as markup is escaped. */
    private fun escape(text: String): String = text.replace("<", "\\<").replace("\n", " ")
}

private const val MAX_CANDIDATES_SHOWN = 5

private val OUTCOME_MARKS = mapOf(
    ItemOutcome.Pending to "⏳",
    ItemOutcome.Running to "▶️",
    ItemOutcome.Passed to "✅",
    ItemOutcome.Failed to "❌",
    ItemOutcome.Flaky to "🔁",
    ItemOutcome.Stopped to "⏹",
    ItemOutcome.Blocked to "⛔",
    ItemOutcome.Skipped to "⏭",
)
