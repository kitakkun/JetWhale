package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.report.FindingCategoryText
import kotlinx.collections.immutable.ImmutableList

/**
 * What a run adds once its items are done: the sections the coverage check, the evaluator and the
 * judge fill. While [evaluating], they are still to come.
 *
 * @property findings Worst first, as the Markdown report lists them.
 * @property actorRebinds The actors whose session ended during the run, in the order it happened.
 */
data class AppQaEndSectionsUiState(
    val evaluating: Boolean,
    val findings: ImmutableList<AppQaFindingUiState>,
    val actorRebinds: ImmutableList<AppQaActorRebindUiState>,
    val coverageChecked: Boolean,
    val uncoveredHunks: ImmutableList<String>,
    val skippedItems: ImmutableList<String>,
    val unitTestCandidates: ImmutableList<String>,
    val assumptions: ImmutableList<String>,
    val summary: String?,
    val risks: ImmutableList<String>,
)

/**
 * An item among the run's findings: failed or flaky, or, whatever its outcome, categorized by the
 * evaluator or disputed by the supervisor.
 *
 * @property category The evaluator's category as [FindingCategoryText] words it, or null until it has one.
 * @property disputeReason Why the supervisor disputed the item's expectation, when it did.
 * @property hypothesis What the item tried to break, for a probe.
 */
data class AppQaFindingUiState(
    val itemId: String,
    val title: String,
    val outcome: ItemOutcome,
    val category: String?,
    val severity: String?,
    val disputeReason: String?,
    val hypothesis: String?,
)

/**
 * An actor whose session ended during the run, and whether the run bound it to a new session.
 *
 * @property itemId The item, as `scenario/item`, that needed the actor next.
 * @property failure Why no new session came, when [rebound] is false.
 */
data class AppQaActorRebindUiState(
    val actor: String,
    val itemId: String,
    val rebound: Boolean,
    val failure: String?,
)
