package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwButton
import com.kitakkun.jetwhale.host.ui.JwButtonStyle
import com.kitakkun.jetwhale.host.ui.JwHorizontalDivider
import com.kitakkun.jetwhale.host.ui.JwIcon
import com.kitakkun.jetwhale.host.ui.JwListItem
import com.kitakkun.jetwhale.host.ui.JwSectionHeader
import com.kitakkun.jetwhale.host.ui.JwSpacing
import com.kitakkun.jetwhale.host.ui.JwSplitPane
import com.kitakkun.jetwhale.host.ui.JwStatusDot
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwTagStyle
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTone
import com.kitakkun.jetwhale.host.ui.rememberJwSplitPaneState
import org.jetbrains.compose.resources.stringResource

/** One run: its header, its preflight checks, and its items beside the one chosen. */
@Composable
internal fun AppQaRunPane(
    run: AppQaRunUiState,
    onSelectItem: (itemId: String?) -> Unit,
    onOpenReport: (place: AppQaReportPlaceUiState) -> Unit,
    onOpenFile: (file: String) -> Unit,
    onShowImage: (image: AppQaImageUiState?) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        AppQaRunHeader(run = run, onOpenFile = onOpenFile)
        JwHorizontalDivider()
        if (run.preflightChecks.isNotEmpty()) {
            AppQaPreflight(checks = run.preflightChecks)
            JwHorizontalDivider()
        }
        JwSplitPane(
            first = { AppQaItemList(run = run, onSelectItem = onSelectItem) },
            second = {
                val item = run.selectedItem
                if (item != null) {
                    AppQaItemDetail(item = item, onOpenReport = onOpenReport, onOpenFile = onOpenFile, onShowImage = onShowImage)
                } else {
                    AppQaEndSections(sections = run.endSections, onSelectItem = onSelectItem)
                }
            },
            state = rememberJwSplitPaneState(ITEM_LIST_FRACTION),
            firstMinSize = 220.dp,
            secondMinSize = 320.dp,
        )
    }
}

private const val ITEM_LIST_FRACTION = 0.34f

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppQaRunHeader(run: AppQaRunUiState, onOpenFile: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(JwSpacing.large), verticalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalArrangement = Arrangement.spacedBy(JwSpacing.extraSmall), itemVerticalAlignment = Alignment.CenterVertically) {
            JwTag(text = run.verdict.label(), tone = run.verdict.tone, style = JwTagStyle.Filled)
            JwTag(text = run.phase.label(), tone = JwTone.Neutral)
            JwText(text = stringResource(Res.string.app_qa_elapsed, formatDuration(run.elapsedMillis)), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary)
            run.outcomeCounts.forEach { outcomeCount -> JwTag(text = "${outcomeCount.count} ${outcomeCount.outcome.label()}", tone = outcomeCount.outcome.tone) }
        }
        JwText(text = run.runId, style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary)
        AppQaRunNotices(run = run)
        if (run.recordings.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
                run.recordings.forEach { recording ->
                    JwButton(
                        text = stringResource(Res.string.app_qa_open_recording, recording.actor),
                        onClick = { onOpenFile(recording.file) },
                        style = JwButtonStyle.Text,
                        leadingIcon = { JwIcon(imageVector = Icons.Default.Movie, contentDescription = null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AppQaRunNotices(run: AppQaRunUiState) {
    if (run.disabledFeatures.isNotEmpty()) {
        JwText(text = stringResource(Res.string.app_qa_turned_off, run.disabledFeatures.joinToString()), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary)
    }
    run.abortReason?.let { JwText(text = stringResource(Res.string.app_qa_aborted, it), style = JwTheme.textStyles.bodySmall, color = JwTone.Error.color) }
    run.budgetsHit.forEach { JwText(text = stringResource(Res.string.app_qa_budget_hit, it), style = JwTheme.textStyles.bodySmall, color = JwTone.Warning.color) }
    run.hostChanges.forEach { JwText(text = stringResource(Res.string.app_qa_host_change, it), style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary) }
}

/** Collapsed to one line when every check passed; a failed check keeps it open. */
@Composable
private fun AppQaPreflight(checks: List<AppQaPreflightCheckUiState>) {
    val anyFailed = checks.any { !it.passed }
    var expanded by remember(anyFailed) { mutableStateOf(anyFailed) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = JwSpacing.extraSmall)) {
        JwSectionHeader(
            title = stringResource(Res.string.app_qa_preflight),
            count = checks.size,
            expanded = expanded,
            onToggleExpanded = { expanded = !expanded },
            trailing = { JwStatusDot(tone = if (anyFailed) JwTone.Error else JwTone.Success) },
        )
        if (expanded) {
            checks.forEach { check ->
                Row(modifier = Modifier.padding(horizontal = JwSpacing.large, vertical = JwSpacing.tiny), horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalAlignment = Alignment.CenterVertically) {
                    JwStatusDot(tone = if (check.passed) JwTone.Success else JwTone.Error)
                    JwText(text = check.name, style = JwTheme.textStyles.code)
                    JwText(text = check.detail, style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The items, then one more row for what the run adds at the end. */
@Composable
private fun AppQaItemList(run: AppQaRunUiState, onSelectItem: (String?) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize().padding(JwSpacing.small), verticalArrangement = Arrangement.spacedBy(JwSpacing.tiny)) {
        item { JwSectionHeader(title = stringResource(Res.string.app_qa_items), count = run.items.size) }
        items(run.items, key = AppQaItemRowUiState::itemId) { item ->
            JwListItem(selected = run.selectedItem?.itemId == item.itemId, onClick = { onSelectItem(item.itemId) }) {
                JwTag(text = item.outcome.label(), tone = item.outcome.tone, style = JwTagStyle.Tinted)
                Column(modifier = Modifier.weight(1f)) {
                    JwText(text = item.title, style = JwTheme.textStyles.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val categorySeverityAndDispute = listOfNotNull(item.category, item.severity, stringResource(Res.string.app_qa_disputed).takeIf { item.disputed }).joinToString(" · ")
                    if (categorySeverityAndDispute.isNotEmpty()) JwText(text = categorySeverityAndDispute, style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 1)
                }
                if (item.isProbe) JwTag(text = stringResource(Res.string.app_qa_probe), tone = JwTone.Neutral, style = JwTagStyle.Tinted)
            }
        }
        item {
            JwListItem(
                text = stringResource(Res.string.app_qa_end_sections),
                selected = run.selectedItem == null,
                onClick = { onSelectItem(null) },
                supportingText = if (run.endSections.evaluating) stringResource(Res.string.app_qa_evaluating) else null,
            )
        }
    }
}

@Preview
@Composable
private fun AppQaRunPanePreview() {
    JwTheme(darkTheme = false) {
        AppQaRunPane(run = AppQaPreviewUiStates.run, onSelectItem = {}, onOpenReport = {}, onOpenFile = {}, onShowImage = {})
    }
}
