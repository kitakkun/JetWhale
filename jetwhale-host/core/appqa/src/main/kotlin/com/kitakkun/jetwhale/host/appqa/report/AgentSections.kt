package com.kitakkun.jetwhale.host.appqa.report

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.RunRecord
import kotlinx.serialization.Serializable

/**
 * `evaluation.json`, written by the evaluator next to `run.json`: a category for each failure and for
 * each observation that is a finding, and the evidence it decided from. It never changes an item's
 * verdict.
 *
 * Optional fields default to empty because the evaluator leaves out what does not apply.
 */
@Serializable
data class Evaluation(
    val items: List<ItemEvaluation> = emptyList(),
    val observations: List<ObservationEvaluation> = emptyList(),
    val assumptions: List<String> = emptyList(),
)

/**
 * @property id The item's `scenario/item` id.
 * @property category One of the finding categories; `spec-outdated` when the PR or an issue states
 *   the new behavior, so the spec is what needs updating.
 * @property basis Where the decision came from: spec sections, the PR text, an issue, commits, tests.
 */
@Serializable
data class ItemEvaluation(
    val id: String,
    val category: String? = null,
    val severity: String? = null,
    val summary: String = "",
    val basis: List<String> = emptyList(),
    val confidence: String? = null,
)

/**
 * The evaluator's reading of one of the run's observations.
 *
 * @property id The observation's id, as `getScenarioRun` and the report give it: `obs-1`, `obs-2`, ….
 * @property category The finding category when the observation is a finding, such as `ux-concern`;
 *   null when the evaluator found none, which [summary] says why.
 */
@Serializable
data class ObservationEvaluation(
    val id: String,
    val category: String? = null,
    val severity: String? = null,
    val summary: String = "",
    val basis: List<String> = emptyList(),
)

/**
 * `disputes.json`, written by the orchestrator when the supervisor replies that an item's
 * expectation itself looks wrong. The evaluator settles each one; the report lists them.
 */
@Serializable
data class Disputes(val items: List<ItemDispute> = emptyList())

/** @property id The item's `scenario/item` id. */
@Serializable
data class ItemDispute(val id: String, val reason: String, val attempt: Int? = null)

/** The agents' files beside a run's `run.json`, each null while it is missing or does not read. */
data class AgentSections(val evaluation: Evaluation?, val judgment: Judgment?, val disputes: Disputes?)

/** `judgment.json`, written by the judge: an explanation of the computed verdict, never an override. */
@Serializable
data class Judgment(
    val summary: String = "",
    val risks: List<String> = emptyList(),
    val keptItems: List<String> = emptyList(),
)

/** The overall verdict, computed from the record alone. */
enum class OverallVerdict(val label: String) {
    Running("running"),
    Failed("failed"),
    Incomplete("incomplete"),
    Verified("verified"),
    VerifiedCoverageNotChecked("verified (coverage not checked)"),
}

/**
 * - `failed` when any item failed;
 * - otherwise `incomplete` when anything was blocked, stopped or never finished, the run aborted, or
 *   a hunk is uncovered;
 * - otherwise `verified`, which says so when coverage was not checked.
 */
fun RunRecord.overallVerdict(): OverallVerdict {
    val outcomes = items.map(ItemRecord::outcome)
    return when {
        phase == RunPhase.Preflight || phase == RunPhase.Running -> OverallVerdict.Running
        ItemOutcome.Failed in outcomes -> OverallVerdict.Failed
        aborted != null || outcomes.any { it in INCOMPLETE_OUTCOMES } -> OverallVerdict.Incomplete
        coverage?.checked == true && coverage.uncovered.isNotEmpty() -> OverallVerdict.Incomplete
        coverage?.checked == true -> OverallVerdict.Verified
        else -> OverallVerdict.VerifiedCoverageNotChecked
    }
}

private val INCOMPLETE_OUTCOMES = setOf(ItemOutcome.Blocked, ItemOutcome.Stopped, ItemOutcome.Pending, ItemOutcome.Running)
