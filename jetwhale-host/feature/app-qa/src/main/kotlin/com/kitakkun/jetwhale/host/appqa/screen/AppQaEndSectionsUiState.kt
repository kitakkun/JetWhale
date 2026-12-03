package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.report.FindingCategoryText
import kotlinx.collections.immutable.ImmutableList

/**
 * What a run adds once its items are done: the sections the coverage check, the evaluator and the
 * judge fill. While [evaluating], they are still to come.
 *
 * @property findings Worst first, as the Markdown report lists them.
 * @property observations Each action that left its actor's UI unchanged, once however often it
 *   happened, from every item, passed ones too.
 * @property actorRebinds The actors whose session ended during the run, in the order it happened.
 */
data class AppQaEndSectionsUiState(
    val evaluating: Boolean,
    val findings: ImmutableList<AppQaFindingUiState>,
    val observations: ImmutableList<AppQaObservationUiState>,
    val actorRebinds: ImmutableList<AppQaActorRebindUiState>,
    val coverageChecked: Boolean,
    val uncoveredHunks: ImmutableList<String>,
    val skippedItems: ImmutableList<String>,
    val unitTestCandidates: ImmutableList<String>,
    val assumptions: ImmutableList<String>,
    val summary: String?,
    val risks: ImmutableList<String>,
)

/** One of the run's findings: an item, or an observation the evaluator categorized. */
sealed interface AppQaFindingUiState {
    val severity: String?
}

/**
 * An item among the run's findings: failed or flaky, or, whatever its outcome, categorized by the
 * evaluator or disputed by the supervisor.
 *
 * @property category The evaluator's category as [FindingCategoryText] words it, or null until it has one.
 * @property disputeReason Why the supervisor disputed the item's expectation, when it did.
 * @property hypothesis What the item tried to break, for a probe.
 */
data class AppQaItemFindingUiState(
    val itemId: String,
    val title: String,
    val outcome: ItemOutcome,
    val category: String?,
    override val severity: String?,
    val disputeReason: String?,
    val hypothesis: String?,
) : AppQaFindingUiState

/**
 * An observation the evaluator categorized, which makes it a finding.
 *
 * @property category The evaluator's category as [FindingCategoryText] words it.
 */
data class AppQaObservationFindingUiState(
    val observation: AppQaObservationUiState,
    val category: String,
    override val severity: String?,
) : AppQaFindingUiState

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

/**
 * An action that got no visible response, once for however many times it happened.
 *
 * @property observationId `obs-1`, `obs-2`, …, as the evaluator and the report name it.
 * @property observedText What happened, as the runner words it.
 * @property itemIds The `scenario/item` ids of the items it happened in.
 * @property evaluatedCategory The category the evaluator gave it, as [FindingCategoryText] words it.
 * @property noFindingSummary Why the evaluator found nothing in it, when it weighed it without a category.
 */
data class AppQaObservationUiState(
    val observationId: String,
    val scenarioId: String,
    val actionSentence: String,
    val observedText: String,
    val occurrenceCount: Int,
    val itemIds: ImmutableList<String>,
    val evaluatedCategory: String?,
    val noFindingSummary: String?,
)
