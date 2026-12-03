package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.appqa.runs.AppQaExportFormat
import com.kitakkun.jetwhale.host.ui.JwBanner
import com.kitakkun.jetwhale.host.ui.JwButton
import com.kitakkun.jetwhale.host.ui.JwButtonStyle
import com.kitakkun.jetwhale.host.ui.JwDialog
import com.kitakkun.jetwhale.host.ui.JwDropdownButton
import com.kitakkun.jetwhale.host.ui.JwEmptyState
import com.kitakkun.jetwhale.host.ui.JwHorizontalDivider
import com.kitakkun.jetwhale.host.ui.JwIcon
import com.kitakkun.jetwhale.host.ui.JwIconButton
import com.kitakkun.jetwhale.host.ui.JwListItem
import com.kitakkun.jetwhale.host.ui.JwMenuItem
import com.kitakkun.jetwhale.host.ui.JwSpacing
import com.kitakkun.jetwhale.host.ui.JwSplitPane
import com.kitakkun.jetwhale.host.ui.JwStatusDot
import com.kitakkun.jetwhale.host.ui.JwSurface
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTone
import com.kitakkun.jetwhale.host.ui.JwToolbar
import com.kitakkun.jetwhale.host.ui.rememberJwSplitPaneState
import org.jetbrains.compose.resources.stringResource

/**
 * The App QA screen: the runs on the left, the chosen run on the right, filling in from preflight to
 * done. A past run opens on the same screen as a live one.
 */
@Composable
fun AppQaScreen(
    uiState: AppQaScreenUiState,
    onSelectRun: (runDirectory: String) -> Unit,
    onSelectItem: (itemId: String?) -> Unit,
    onOpenRunFolder: () -> Unit,
    onExport: (AppQaExportFormat) -> Unit,
    onOpenReport: (place: AppQaReportPlaceUiState) -> Unit,
    onOpenFile: (file: String) -> Unit,
    onShowImage: (image: AppQaImageUiState?) -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    JwSurface(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            AppQaToolbar(
                hasRun = uiState.run != null,
                onOpenRunFolder = onOpenRunFolder,
                onExport = onExport,
                onOpenReport = { onOpenReport(AppQaReportPlaceUiState(itemId = null, attempt = null, stepIndex = null)) },
            )
            JwHorizontalDivider()
            uiState.message?.let { message -> AppQaMessageBanner(message = message, onDismiss = onDismissMessage) }
            if (uiState.runs.isEmpty()) {
                AppQaNoRuns(onOpenRunFolder = onOpenRunFolder)
            } else {
                JwSplitPane(
                    first = { AppQaRunList(runs = uiState.runs, selectedRunDirectory = uiState.selectedRunDirectory, onSelectRun = onSelectRun) },
                    second = {
                        uiState.run?.let { run ->
                            AppQaRunPane(run = run, onSelectItem = onSelectItem, onOpenReport = onOpenReport, onOpenFile = onOpenFile, onShowImage = onShowImage)
                        } ?: JwEmptyState(title = stringResource(Res.string.app_qa_no_run_selected))
                    },
                    state = rememberJwSplitPaneState(RUN_LIST_FRACTION),
                    firstMinSize = 200.dp,
                    secondMinSize = 480.dp,
                )
            }
        }
        uiState.fullSizeImage?.let { image -> AppQaImageDialog(image = image, onDismiss = { onShowImage(null) }) }
    }
}

/** Where in the HTML report to open: the whole run, an item, or one step of an attempt. */
data class AppQaReportPlaceUiState(val itemId: String?, val attempt: Int?, val stepIndex: Int?)

private const val RUN_LIST_FRACTION = 0.22f

/** The dropdown otherwise takes the whole toolbar and pushes the title out. */
private val EXPORT_BUTTON_WIDTH = 140.dp

@Composable
private fun AppQaToolbar(
    hasRun: Boolean,
    onOpenRunFolder: () -> Unit,
    onExport: (AppQaExportFormat) -> Unit,
    onOpenReport: () -> Unit,
) {
    var exportExpanded by remember { mutableStateOf(false) }
    JwToolbar(
        title = stringResource(Res.string.app_qa_title),
        actions = {
            JwIconButton(tooltip = stringResource(Res.string.app_qa_open_run_folder), onClick = onOpenRunFolder) {
                JwIcon(imageVector = Icons.Default.FolderOpen, contentDescription = null)
            }
            JwIconButton(tooltip = stringResource(Res.string.app_qa_open_report), onClick = onOpenReport, enabled = hasRun) {
                JwIcon(imageVector = Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
            }
            JwDropdownButton(
                text = stringResource(Res.string.app_qa_export),
                expanded = exportExpanded,
                onExpandedChange = { exportExpanded = it },
                enabled = hasRun,
                modifier = Modifier.width(EXPORT_BUTTON_WIDTH),
            ) {
                EXPORT_FORMATS.forEach { (format, label) ->
                    JwMenuItem(
                        text = stringResource(label),
                        onClick = {
                            exportExpanded = false
                            onExport(format)
                        },
                    )
                }
            }
        },
    )
}

private val EXPORT_FORMATS = listOf(
    AppQaExportFormat.HtmlFolder to Res.string.app_qa_export_html_folder,
    AppQaExportFormat.HtmlZip to Res.string.app_qa_export_html_zip,
    AppQaExportFormat.Markdown to Res.string.app_qa_export_markdown,
    AppQaExportFormat.RunJson to Res.string.app_qa_export_run_json,
)

@Composable
private fun AppQaMessageBanner(message: AppQaMessage, onDismiss: () -> Unit) {
    val (text, tone) = when (message) {
        is AppQaMessage.Exported -> stringResource(Res.string.app_qa_exported, message.path) to JwTone.Success
        is AppQaMessage.ExportFailed -> stringResource(Res.string.app_qa_export_failed, message.reason) to JwTone.Error
        is AppQaMessage.OpenReportFailed -> stringResource(Res.string.app_qa_report_failed, message.reason) to JwTone.Error
        is AppQaMessage.NoRunsInFolder -> stringResource(Res.string.app_qa_no_runs_in_folder, message.reason) to JwTone.Warning
    }
    JwBanner(
        text = text,
        dismissLabel = stringResource(Res.string.app_qa_dismiss),
        onDismiss = onDismiss,
        tone = tone,
        modifier = Modifier.padding(JwSpacing.medium),
    )
}

@Composable
private fun AppQaNoRuns(onOpenRunFolder: () -> Unit) {
    JwEmptyState(
        title = stringResource(Res.string.app_qa_no_runs_title),
        description = stringResource(Res.string.app_qa_no_runs_body),
        action = {
            JwButton(text = stringResource(Res.string.app_qa_open_run_folder), onClick = onOpenRunFolder, style = JwButtonStyle.Secondary)
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun AppQaRunList(
    runs: List<AppQaRunRowUiState>,
    selectedRunDirectory: String?,
    onSelectRun: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(JwSpacing.small),
        verticalArrangement = Arrangement.spacedBy(JwSpacing.tiny),
    ) {
        items(runs, key = AppQaRunRowUiState::runDirectory) { run ->
            JwListItem(selected = run.runDirectory == selectedRunDirectory, onClick = { onSelectRun(run.runDirectory) }) {
                JwStatusDot(tone = run.verdict.tone, filled = !run.live)
                Column(modifier = Modifier.weight(1f)) {
                    JwText(text = run.scenarioTitles.ifEmpty { run.runId }, style = JwTheme.textStyles.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    JwText(text = "${run.runId} · ${run.verdict.label()}", style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (run.live) JwTag(text = stringResource(Res.string.app_qa_live), tone = JwTone.Accent)
            }
        }
    }
}

@Composable
private fun AppQaImageDialog(image: AppQaImageUiState, onDismiss: () -> Unit) {
    JwDialog(
        title = image.caption,
        closeLabel = stringResource(Res.string.app_qa_close),
        onDismissRequest = onDismiss,
        width = IMAGE_DIALOG_WIDTH,
    ) {
        AppQaRunImage(image = image, onClick = null, modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp))
    }
}

private val IMAGE_DIALOG_WIDTH = 880.dp

@Preview
@Composable
private fun AppQaScreenPreview() {
    JwTheme(darkTheme = false) {
        AppQaScreen(
            uiState = AppQaPreviewUiStates.screen,
            onSelectRun = {},
            onSelectItem = {},
            onOpenRunFolder = {},
            onExport = {},
            onOpenReport = {},
            onOpenFile = {},
            onShowImage = {},
            onDismissMessage = {},
        )
    }
}
