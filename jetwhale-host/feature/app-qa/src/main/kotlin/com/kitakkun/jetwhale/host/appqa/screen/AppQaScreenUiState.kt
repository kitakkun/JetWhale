package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.report.FindingCategoryText
import com.kitakkun.jetwhale.host.appqa.report.OverallVerdict
import kotlinx.collections.immutable.ImmutableList

/**
 * The App QA screen: the runs it knows on one side, the chosen run on the other.
 *
 * @property selectedRunDirectory The run shown, as its directory's path.
 * @property fullSizeImage An image shown full size over the screen.
 * @property message The outcome of the last export or folder the user opened, until dismissed.
 */
data class AppQaScreenUiState(
    val runs: ImmutableList<AppQaRunRowUiState>,
    val selectedRunDirectory: String?,
    val run: AppQaRunUiState?,
    val fullSizeImage: AppQaImageUiState?,
    val message: AppQaMessage?,
)

sealed interface AppQaMessage {
    data class Exported(val path: String) : AppQaMessage

    data class ExportFailed(val reason: String) : AppQaMessage

    data class OpenReportFailed(val reason: String) : AppQaMessage

    data class NoRunsInFolder(val reason: String) : AppQaMessage
}

data class AppQaRunRowUiState(
    val runDirectory: String,
    val runId: String,
    val scenarioTitles: String,
    val verdict: OverallVerdict,
    val phase: RunPhase,
    val live: Boolean,
)

/**
 * One run, filling in as it goes: [phase] moves from preflight to done while items gain their
 * outcomes, and the end sections stay [evaluating] until the run leaves its running phases.
 */
data class AppQaRunUiState(
    val runDirectory: String,
    val runId: String,
    val phase: RunPhase,
    val verdict: OverallVerdict,
    val elapsedMillis: Long,
    val outcomeCounts: ImmutableList<AppQaOutcomeCount>,
    val disabledFeatures: ImmutableList<String>,
    val abortReason: String?,
    val budgetsHit: ImmutableList<String>,
    val hostChanges: ImmutableList<String>,
    val preflightChecks: ImmutableList<AppQaPreflightCheckUiState>,
    val items: ImmutableList<AppQaItemRowUiState>,
    val selectedItem: AppQaItemUiState?,
    val endSections: AppQaEndSectionsUiState,
    val recordings: ImmutableList<AppQaRecordingUiState>,
)

data class AppQaOutcomeCount(val outcome: ItemOutcome, val count: Int)

data class AppQaPreflightCheckUiState(val name: String, val passed: Boolean, val detail: String)

/**
 * @property category The evaluator's category for a failure, as [FindingCategoryText] words it.
 * @property disputed The supervisor disputed the item's expectation.
 * @property isProbe The item tries to break the change rather than confirm it.
 */
data class AppQaItemRowUiState(
    val itemId: String,
    val title: String,
    val outcome: ItemOutcome,
    val category: String?,
    val severity: String?,
    val disputed: Boolean,
    val isProbe: Boolean,
)

/**
 * @property hypothesis What the item tries to break, for a probe; null for an item that confirms the change.
 * @property revisedBySupervisor The supervisor changed how this item is reached since the run it
 *   revises.
 */
data class AppQaItemUiState(
    val itemId: String,
    val title: String,
    val intent: String,
    val hypothesis: String?,
    val outcome: ItemOutcome,
    val sources: ImmutableList<String>,
    val category: String?,
    val severity: String?,
    val evaluatorSummary: String?,
    val basis: ImmutableList<String>,
    val disputeReason: String?,
    val blockedReason: String?,
    val skipReason: String?,
    val skipNeeds: String?,
    val revisedBySupervisor: Boolean,
    val filmstrip: ImmutableList<AppQaImageUiState>,
    val steps: ImmutableList<AppQaStepUiState>,
)

data class AppQaStepUiState(
    val attempt: Int,
    val index: Int,
    val actor: String,
    val sentence: String,
    val outcome: StepOutcome,
    val durationMillis: Long?,
    val failures: ImmutableList<String>,
    val stop: String?,
    val candidates: ImmutableList<String>,
    val judgedByCoordinates: Boolean,
    val localeSensitive: Boolean,
    val noVisibleResponseWithinMillis: Long?,
    val evidence: ImmutableList<AppQaActorEvidenceUiState>,
)

/** One actor's evidence for a step, so actors sit side by side. */
data class AppQaActorEvidenceUiState(
    val actor: String,
    val providerEvidence: ImmutableList<AppQaProviderEvidenceUiState>,
)

data class AppQaProviderEvidenceUiState(
    val providerIdWithVersion: String,
    val images: ImmutableList<AppQaImageUiState>,
    val entries: ImmutableList<AppQaEvidenceEntryUiState>,
)

/** @property file The image's absolute path. */
data class AppQaImageUiState(val file: String, val caption: String)

/**
 * Evidence that is not an image: JSON or text shown collapsed, or a file to open.
 *
 * @property body The JSON or text, or null for a file.
 * @property file The file's absolute path, for evidence written to disk.
 */
data class AppQaEvidenceEntryUiState(
    val title: String,
    val description: String,
    val body: String?,
    val file: String?,
)

/** @property file The recording's absolute path. */
data class AppQaRecordingUiState(val actor: String, val file: String)
