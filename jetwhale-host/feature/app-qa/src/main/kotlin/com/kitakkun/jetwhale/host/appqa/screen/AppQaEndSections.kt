package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.ui.JwListItem
import com.kitakkun.jetwhale.host.ui.JwProgressIndicator
import com.kitakkun.jetwhale.host.ui.JwSectionHeader
import com.kitakkun.jetwhale.host.ui.JwSpacing
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwTagStyle
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTone
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * What a run adds once its items are done: the findings, the judge's summary, the evaluator's
 * assumptions, the coverage check, and the items that could not or need not be checked here.
 */
@Composable
internal fun AppQaEndSections(sections: AppQaEndSectionsUiState, onSelectItem: (itemId: String) -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(JwSpacing.large),
        verticalArrangement = Arrangement.spacedBy(JwSpacing.large),
    ) {
        if (sections.evaluating) {
            Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalAlignment = Alignment.CenterVertically) {
                JwProgressIndicator()
                JwText(text = stringResource(Res.string.app_qa_evaluating), style = JwTheme.textStyles.subtitle)
            }
        }
        if (sections.findings.isNotEmpty()) {
            EndSection(title = stringResource(Res.string.app_qa_findings)) {
                sections.findings.forEach { finding ->
                    when (finding) {
                        is AppQaItemFindingUiState -> AppQaItemFinding(finding = finding, onClick = { onSelectItem(finding.itemId) })
                        is AppQaObservationFindingUiState -> AppQaObservationFinding(finding = finding, onClick = { onSelectItem(finding.observation.itemIds.first()) })
                    }
                }
            }
        }
        if (sections.observations.isNotEmpty()) {
            EndSection(title = stringResource(Res.string.app_qa_observations)) {
                sections.observations.forEach { observation -> AppQaObservation(observation = observation, onClick = { onSelectItem(observation.itemIds.first()) }) }
            }
        }
        if (sections.actorRebinds.isNotEmpty()) {
            EndSection(title = stringResource(Res.string.app_qa_sessions_ended)) {
                sections.actorRebinds.forEach { rebind ->
                    val text = if (rebind.rebound) {
                        stringResource(Res.string.app_qa_actor_rebound, rebind.actor, rebind.itemId)
                    } else {
                        stringResource(Res.string.app_qa_actor_not_rebound, rebind.actor, rebind.itemId, rebind.failure.orEmpty())
                    }
                    JwText(text = text, style = JwTheme.textStyles.bodySmall, color = if (rebind.rebound) JwTheme.colors.textSecondary else JwTone.Warning.color)
                }
            }
        }
        sections.summary?.let { summary ->
            EndSection(title = stringResource(Res.string.app_qa_summary)) { JwText(text = summary, style = JwTheme.textStyles.body) }
        }
        EndList(title = stringResource(Res.string.app_qa_risks), lines = sections.risks, hideWhenEmpty = true)
        EndList(title = stringResource(Res.string.app_qa_assumptions), lines = sections.assumptions, hideWhenEmpty = true)
        EndSection(title = stringResource(Res.string.app_qa_uncovered_hunks)) {
            when {
                !sections.coverageChecked -> JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_coverage_not_checked))
                sections.uncoveredHunks.isEmpty() -> JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_coverage_complete))
                else -> sections.uncoveredHunks.forEach { JwText(text = it, style = JwTheme.textStyles.code) }
            }
        }
        EndList(title = stringResource(Res.string.app_qa_skipped), lines = sections.skippedItems, hideWhenEmpty = false)
        EndList(title = stringResource(Res.string.app_qa_unit_test_candidates), lines = sections.unitTestCandidates, hideWhenEmpty = false)
    }
}

/** A flaky item without a category needs no "not yet categorized": its outcome already says flaky. */
@Composable
private fun AppQaItemFinding(finding: AppQaItemFindingUiState, onClick: () -> Unit) {
    JwListItem(selected = false, onClick = onClick) {
        JwTag(text = finding.outcome.label(), tone = finding.outcome.tone, style = JwTagStyle.Tinted)
        Column(modifier = Modifier.weight(1f)) {
            JwText(text = finding.title, style = JwTheme.textStyles.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val uncategorized = stringResource(Res.string.app_qa_not_categorized).takeIf { finding.category == null && finding.outcome != ItemOutcome.Flaky }
            val categoryAndSeverity = listOfNotNull(finding.category ?: uncategorized, finding.severity).joinToString(" · ")
            if (categoryAndSeverity.isNotEmpty()) JwText(text = categoryAndSeverity, style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 1)
            finding.hypothesis?.let { JwText(text = stringResource(Res.string.app_qa_probes, it), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            finding.disputeReason?.let { JwText(text = stringResource(Res.string.app_qa_disputed_reason, it), style = JwTheme.textStyles.bodySmall, color = JwTone.Warning.color, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun AppQaObservationFinding(finding: AppQaObservationFindingUiState, onClick: () -> Unit) {
    JwListItem(selected = false, onClick = onClick) {
        JwTag(text = finding.observation.observationId, tone = JwTone.Neutral, style = JwTagStyle.Tinted)
        Column(modifier = Modifier.weight(1f)) {
            JwText(text = finding.observation.actionSentence, style = JwTheme.textStyles.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            JwText(text = listOfNotNull(finding.category, finding.severity).joinToString(" · "), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 1)
            AppQaObservedText(observedText = finding.observation.observedText, occurrenceCount = finding.observation.occurrenceCount, itemIds = finding.observation.itemIds)
        }
    }
}

/** Each step that drew an observation, once, with how the evaluator read it. */
@Composable
private fun AppQaObservation(observation: AppQaObservationUiState, onClick: () -> Unit) {
    JwListItem(selected = false, onClick = onClick) {
        JwTag(text = observation.observationId, tone = JwTone.Neutral, style = JwTagStyle.Tinted)
        Column(modifier = Modifier.weight(1f)) {
            JwText(text = "${observation.scenarioId} · ${observation.actionSentence}", style = JwTheme.textStyles.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            AppQaObservedText(observedText = observation.observedText, occurrenceCount = observation.occurrenceCount, itemIds = observation.itemIds)
            observation.evaluatedCategory?.let { JwText(text = stringResource(Res.string.app_qa_observation_finding, it), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 1) }
            observation.noFindingSummary?.let { JwText(text = stringResource(Res.string.app_qa_observation_no_finding, it), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun AppQaObservedText(observedText: String, occurrenceCount: Int, itemIds: List<String>) {
    JwText(
        text = pluralStringResource(Res.plurals.app_qa_observed_in, occurrenceCount, observedText, occurrenceCount, itemIds.joinToString()),
        style = JwTheme.textStyles.bodySmall,
        color = JwTheme.colors.textSecondary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun EndSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(JwSpacing.extraSmall)) {
        JwSectionHeader(title = title, contentPadding = PaddingValues())
        content()
    }
}

@Composable
private fun EndList(title: String, lines: List<String>, hideWhenEmpty: Boolean) {
    if (lines.isEmpty() && hideWhenEmpty) return
    EndSection(title = title) {
        if (lines.isEmpty()) JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_nothing_here))
        lines.forEach { JwText(text = "• $it", style = JwTheme.textStyles.body) }
    }
}

@Preview
@Composable
private fun AppQaEndSectionsPreview() {
    JwTheme(darkTheme = false) {
        AppQaEndSections(sections = AppQaPreviewUiStates.endSections, onSelectItem = {})
    }
}
