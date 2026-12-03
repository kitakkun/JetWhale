package com.kitakkun.jetwhale.host.appqa.screen

import com.kitakkun.jetwhale.host.appqa.record.AttemptRecord
import com.kitakkun.jetwhale.host.appqa.record.EvidenceRecord
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.StepRecord
import com.kitakkun.jetwhale.host.appqa.report.FindingCategoryText
import com.kitakkun.jetwhale.host.appqa.report.ItemDispute
import com.kitakkun.jetwhale.host.appqa.report.ItemEvaluation
import com.kitakkun.jetwhale.host.appqa.report.ObservationEvaluation
import com.kitakkun.jetwhale.host.appqa.report.observations
import com.kitakkun.jetwhale.host.appqa.report.overallVerdict
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunSnapshot
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunSummary
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import java.nio.file.Path

internal fun AppQaRunSummary.toRowUiState() = AppQaRunRowUiState(
    runDirectory = runDirectory.toString(),
    runId = runId,
    scenarioTitles = scenarioTitles.joinToString(),
    verdict = verdict,
    phase = phase,
    live = live,
)

/**
 * @param selectedItemId The item shown in detail; null shows the end sections.
 * @param nowEpochMillis What a run still going counts its elapsed time up to.
 */
internal fun AppQaRunSnapshot.toUiState(selectedItemId: String?, nowEpochMillis: Long): AppQaRunUiState {
    val evaluations = agentSections.evaluation?.items.orEmpty().associateBy(ItemEvaluation::id)
    val disputes = agentSections.disputes?.items.orEmpty().associateBy(ItemDispute::id)
    val findingCategoryText = FindingCategoryText(config.labels)
    return AppQaRunUiState(
        runDirectory = runDirectory.toString(),
        runId = record.runId,
        phase = record.phase,
        verdict = record.overallVerdict(),
        elapsedMillis = (record.finishedAtEpochMillis ?: nowEpochMillis) - record.startedAtEpochMillis,
        outcomeCounts = ItemOutcome.entries.mapNotNull { outcome -> record.items.count { it.outcome == outcome }.takeIf { it > 0 }?.let { AppQaOutcomeCount(outcome, it) } }.toImmutableList(),
        disabledFeatures = record.features.disabled.toImmutableList(),
        abortReason = record.aborted,
        budgetsHit = record.features.budgetsHit.toImmutableList(),
        hostChanges = record.hostChanges.toImmutableList(),
        preflightChecks = record.preflight.map { AppQaPreflightCheckUiState(name = it.name, passed = it.passed, detail = it.detail) }.toImmutableList(),
        items = record.items.map { item ->
            val itemEvaluation = evaluations[item.qualifiedId]
            AppQaItemRowUiState(itemId = item.qualifiedId, title = item.title, outcome = item.outcome, category = itemEvaluation?.category?.let(findingCategoryText::textOf), severity = itemEvaluation?.severity, disputed = item.qualifiedId in disputes, isProbe = item.hypothesis != null)
        }.toImmutableList(),
        selectedItem = record.items.firstOrNull { it.qualifiedId == selectedItemId }?.toUiState(evaluations[selectedItemId], disputes[selectedItemId], findingCategoryText, runDirectory, record.revision?.changedItems.orEmpty()),
        endSections = toEndSectionsUiState(evaluations, disputes, findingCategoryText),
        recordings = record.videos.map { AppQaRecordingUiState(actor = it.actor, file = runDirectory.resolve(it.path).toString()) }.toImmutableList(),
    )
}

private fun AppQaRunSnapshot.toEndSectionsUiState(evaluations: Map<String, ItemEvaluation>, disputes: Map<String, ItemDispute>, findingCategoryText: FindingCategoryText): AppQaEndSectionsUiState {
    val itemFindings = record.items.filter { it.outcome == ItemOutcome.Failed || it.outcome == ItemOutcome.Flaky || it.qualifiedId in evaluations || it.qualifiedId in disputes }.map { item ->
        val itemEvaluation = evaluations[item.qualifiedId]
        AppQaItemFindingUiState(
            itemId = item.qualifiedId,
            title = item.title,
            outcome = item.outcome,
            category = itemEvaluation?.category?.let(findingCategoryText::textOf),
            severity = itemEvaluation?.severity,
            disputeReason = disputes[item.qualifiedId]?.reason,
            hypothesis = item.hypothesis,
        )
    }
    val observationEvaluations = agentSections.evaluation?.observations.orEmpty().associateBy(ObservationEvaluation::id)
    val observations = record.observations().map { observation ->
        val observationEvaluation = observationEvaluations[observation.id]
        AppQaObservationUiState(
            observationId = observation.id,
            scenarioId = observation.scenarioId,
            actionSentence = observation.actionSentence,
            observedText = observation.observedText,
            occurrenceCount = observation.occurrenceCount,
            itemIds = observation.qualifiedItemIds.toImmutableList(),
            evaluatedCategory = observationEvaluation?.category?.let(findingCategoryText::textOf),
            noFindingSummary = observationEvaluation?.takeIf { it.category == null }?.summary,
        )
    }
    val observationFindings = observations.mapNotNull { observation ->
        val category = observation.evaluatedCategory ?: return@mapNotNull null
        AppQaObservationFindingUiState(observation = observation, category = category, severity = observationEvaluations[observation.observationId]?.severity)
    }
    return AppQaEndSectionsUiState(
        evaluating = record.phase != RunPhase.Done && record.phase != RunPhase.Superseded,
        findings = (itemFindings + observationFindings).sortedBy { severityRank(it.severity) }.toImmutableList(),
        observations = observations.toImmutableList(),
        actorRebinds = record.actorRebinds.map { AppQaActorRebindUiState(actor = it.actor, itemId = "${it.scenarioId}/${it.itemId}", rebound = it.sessionId != null, failure = it.failure) }.toImmutableList(),
        coverageChecked = record.coverage?.checked == true,
        uncoveredHunks = record.coverage?.uncovered.orEmpty().map { "${it.hunk} — ${it.note}" }.toImmutableList(),
        skippedItems = record.items.filter { it.outcome == ItemOutcome.Skipped }.map { "${it.qualifiedId} (${it.skipReason}): ${it.skipNeeds.orEmpty()}" }.toImmutableList(),
        unitTestCandidates = record.unitTestCandidates.map { "${it.expectation} (${it.source})" }.toImmutableList(),
        assumptions = agentSections.evaluation?.assumptions.orEmpty().toImmutableList(),
        summary = agentSections.judgment?.summary?.takeIf(String::isNotBlank),
        risks = agentSections.judgment?.risks.orEmpty().toImmutableList(),
    )
}

private fun severityRank(severity: String?): Int = when (severity) {
    "blocker" -> 0
    "major" -> 1
    "minor" -> 2
    else -> 3
}

private fun ItemRecord.toUiState(itemEvaluation: ItemEvaluation?, dispute: ItemDispute?, findingCategoryText: FindingCategoryText, runDirectory: Path, revisedItemIds: List<String>): AppQaItemUiState {
    val steps = attempts.flatMap { attempt -> attempt.steps.map { step -> step.toUiState(attempt, runDirectory) } }
    val lastAttemptImages = attempts.lastOrNull()?.steps.orEmpty().flatMap { step -> step.evidence.filter(EvidenceRecord::isImage).map { it.toImageUiState(runDirectory, "#${step.index} · ${it.actor}") } }
    return AppQaItemUiState(
        itemId = qualifiedId,
        title = title,
        intent = intent,
        hypothesis = hypothesis,
        outcome = outcome,
        sources = sources.toImmutableList(),
        category = itemEvaluation?.category?.let(findingCategoryText::textOf),
        severity = itemEvaluation?.severity,
        evaluatorSummary = itemEvaluation?.summary?.takeIf(String::isNotBlank),
        basis = itemEvaluation?.basis.orEmpty().toImmutableList(),
        disputeReason = dispute?.reason,
        blockedReason = blockedReason,
        skipReason = skipReason,
        skipNeeds = skipNeeds,
        revisedBySupervisor = qualifiedId in revisedItemIds || id in revisedItemIds,
        filmstrip = lastAttemptImages.toImmutableList(),
        steps = steps.toImmutableList(),
    )
}

private fun StepRecord.toUiState(attempt: AttemptRecord, runDirectory: Path) = AppQaStepUiState(
    attempt = attempt.attempt,
    index = index,
    actor = on,
    sentence = sentence,
    outcome = outcome,
    durationMillis = endedAtEpochMillis?.let { it - startedAtEpochMillis },
    failures = failures.toImmutableList(),
    stop = stop?.let { "${it.reason.wireName}: ${it.message}" },
    candidates = stop?.candidates.orEmpty().toImmutableList(),
    judgedByCoordinates = judgedByCoordinates,
    localeSensitive = localeSensitive,
    noVisibleResponseWithinMillis = noVisibleResponseWithinMillis,
    evidence = evidence.groupBy(EvidenceRecord::actor).map { (actor, entries) -> AppQaActorEvidenceUiState(actor, entries.toProviderUiStates(runDirectory)) }.toImmutableList(),
)

private fun List<EvidenceRecord>.toProviderUiStates(runDirectory: Path): ImmutableList<AppQaProviderEvidenceUiState> = groupBy(EvidenceRecord::providerId).map { (providerId, entries) ->
    val (images, others) = entries.partition(EvidenceRecord::isImage)
    AppQaProviderEvidenceUiState(
        providerIdWithVersion = providerId + (entries.first().providerVersion?.let { " $it" }.orEmpty()),
        images = images.map { it.toImageUiState(runDirectory, it.title) }.toImmutableList(),
        entries = others.map { entry ->
            AppQaEvidenceEntryUiState(
                title = entry.title,
                description = entry.description,
                body = entry.json?.toString() ?: entry.text,
                file = entry.path?.let { runDirectory.resolve(it).toString() },
            )
        }.toImmutableList(),
    )
}.toImmutableList()

private fun EvidenceRecord.isImage(): Boolean = path != null && mediaType.startsWith("image/")

private fun EvidenceRecord.toImageUiState(runDirectory: Path, caption: String) = AppQaImageUiState(file = runDirectory.resolve(path.orEmpty()).toString(), caption = caption)
