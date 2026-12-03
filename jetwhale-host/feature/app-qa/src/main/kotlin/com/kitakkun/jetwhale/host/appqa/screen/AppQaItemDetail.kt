package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwButton
import com.kitakkun.jetwhale.host.ui.JwButtonStyle
import com.kitakkun.jetwhale.host.ui.JwCodeBlock
import com.kitakkun.jetwhale.host.ui.JwIcon
import com.kitakkun.jetwhale.host.ui.JwIconButton
import com.kitakkun.jetwhale.host.ui.JwSectionHeader
import com.kitakkun.jetwhale.host.ui.JwSpacing
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwTagStyle
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.host.ui.JwTone
import org.jetbrains.compose.resources.stringResource

/** One item: what it checks, why it ended as it did, and each step with the evidence it left. */
@Composable
internal fun AppQaItemDetail(
    item: AppQaItemUiState,
    onOpenReport: (place: AppQaReportPlaceUiState) -> Unit,
    onOpenFile: (file: String) -> Unit,
    onShowImage: (image: AppQaImageUiState?) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(JwSpacing.large),
        verticalArrangement = Arrangement.spacedBy(JwSpacing.medium),
    ) {
        item(key = "summary") { AppQaItemHeader(item = item, onOpenReport = { onOpenReport(AppQaReportPlaceUiState(itemId = item.itemId, attempt = null, stepIndex = null)) }) }
        if (item.filmstrip.isNotEmpty()) {
            item(key = "filmstrip") { AppQaFilmstrip(images = item.filmstrip, onShowImage = onShowImage) }
        }
        item(key = "steps") { JwSectionHeader(title = stringResource(Res.string.app_qa_steps), count = item.steps.size, contentPadding = PaddingValues()) }
        items(item.steps) { step ->
            AppQaStep(
                step = step,
                onOpenReport = { onOpenReport(AppQaReportPlaceUiState(itemId = item.itemId, attempt = step.attempt, stepIndex = step.index)) },
                onOpenFile = onOpenFile,
                onShowImage = onShowImage,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppQaItemHeader(item: AppQaItemUiState, onOpenReport: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(JwSpacing.extraSmall)) {
        Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalAlignment = Alignment.CenterVertically) {
            JwTag(text = item.outcome.label(), tone = item.outcome.tone, style = JwTagStyle.Filled)
            JwText(text = item.title, style = JwTheme.textStyles.title, modifier = Modifier.weight(1f))
            JwIconButton(tooltip = stringResource(Res.string.app_qa_open_report), onClick = onOpenReport) {
                JwIcon(imageVector = Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
            }
        }
        JwText(text = item.itemId, style = JwTheme.textStyles.code, color = JwTheme.colors.textSecondary)
        JwText(text = item.intent, style = JwTheme.textStyles.body)
        item.hypothesis?.let { JwText(text = stringResource(Res.string.app_qa_probes, it), style = JwTheme.textStyles.body, color = JwTheme.colors.textSecondary) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
            item.category?.let { JwTag(text = it, tone = JwTone.Error) }
            item.severity?.let { JwTag(text = it, tone = JwTone.Neutral) }
        }
        item.evaluatorSummary?.let { JwText(text = it, style = JwTheme.textStyles.body) }
        if (item.basis.isNotEmpty()) JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_basis, item.basis.joinToString("; ")))
        item.disputeReason?.let { JwText(text = stringResource(Res.string.app_qa_disputed_reason, it), style = JwTheme.textStyles.bodySmall, color = JwTone.Warning.color) }
        item.blockedReason?.let { JwText(text = stringResource(Res.string.app_qa_blocked_reason, it), style = JwTheme.textStyles.bodySmall, color = JwTone.Warning.color) }
        item.skipReason?.let { JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_skipped_reason, it, item.skipNeeds.orEmpty())) }
        if (item.revisedBySupervisor) JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_revised_by_supervisor))
        JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = "${stringResource(Res.string.app_qa_sources)}: ${item.sources.joinToString()}")
    }
}

@Composable
private fun AppQaFilmstrip(images: List<AppQaImageUiState>, onShowImage: (AppQaImageUiState) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(JwSpacing.extraSmall)) {
        JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_screenshots))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
            items(images, key = AppQaImageUiState::file) { image ->
                Column {
                    AppQaRunImage(image = image, onClick = { onShowImage(image) }, modifier = Modifier.height(FILMSTRIP_IMAGE_HEIGHT).width(FILMSTRIP_IMAGE_WIDTH), contentScale = ContentScale.Fit)
                    JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = image.caption)
                }
            }
        }
    }
}

private val FILMSTRIP_IMAGE_HEIGHT = 140.dp
private val FILMSTRIP_IMAGE_WIDTH = 100.dp

@Composable
private fun AppQaStep(
    step: AppQaStepUiState,
    onOpenReport: () -> Unit,
    onOpenFile: (String) -> Unit,
    onShowImage: (AppQaImageUiState) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(JwSpacing.extraSmall)) {
        AppQaStepHeader(step = step, onOpenReport = onOpenReport)
        step.failures.forEach { JwText(text = it, style = JwTheme.textStyles.bodySmall, color = JwTone.Error.color) }
        step.stop?.let { JwText(text = it, style = JwTheme.textStyles.bodySmall, color = JwTone.Warning.color) }
        if (step.candidates.isNotEmpty()) {
            JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = stringResource(Res.string.app_qa_candidates))
            step.candidates.forEach { JwText(text = it, style = JwTheme.textStyles.code) }
        }
        if (step.evidence.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.large)) {
                step.evidence.forEach { actorEvidence ->
                    AppQaActorEvidence(evidence = actorEvidence, showActor = step.evidence.size > 1, onOpenFile = onOpenFile, onShowImage = onShowImage, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppQaStepHeader(step: AppQaStepUiState, onOpenReport: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small), verticalAlignment = Alignment.CenterVertically) {
        JwTag(text = step.outcome.label(), tone = step.outcome.tone, style = JwTagStyle.Tinted)
        JwText(text = "${step.attempt}.${step.index}", style = JwTheme.textStyles.code, color = JwTheme.colors.textSecondary)
        Column(modifier = Modifier.weight(1f)) {
            JwText(text = "${step.actor}: ${step.sentence}", style = JwTheme.textStyles.body)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
                step.durationMillis?.let { JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = formatDuration(it)) }
                if (step.judgedByCoordinates) JwTag(text = stringResource(Res.string.app_qa_mark_coordinates))
                if (step.localeSensitive) JwTag(text = stringResource(Res.string.app_qa_mark_locale_sensitive))
                step.noVisibleResponseWithinMillis?.let { JwTag(text = stringResource(Res.string.app_qa_mark_no_visible_response, it)) }
            }
        }
        JwIconButton(tooltip = stringResource(Res.string.app_qa_open_at_step), onClick = onOpenReport) {
            JwIcon(imageVector = Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
        }
    }
}

@Composable
private fun AppQaActorEvidence(
    evidence: AppQaActorEvidenceUiState,
    showActor: Boolean,
    onOpenFile: (String) -> Unit,
    onShowImage: (AppQaImageUiState) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(JwSpacing.extraSmall)) {
        if (showActor) JwText(text = evidence.actor, style = JwTheme.textStyles.label, fontWeight = FontWeight.SemiBold)
        evidence.providerEvidence.forEach { providerEvidence ->
            JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = providerEvidence.providerIdWithVersion)
            if (providerEvidence.images.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
                    providerEvidence.images.forEach { image -> AppQaRunImage(image = image, onClick = { onShowImage(image) }, modifier = Modifier.height(EVIDENCE_IMAGE_HEIGHT)) }
                }
            }
            providerEvidence.entries.forEach { entry -> AppQaEvidenceEntry(entry = entry, onOpenFile = onOpenFile) }
        }
    }
}

private val EVIDENCE_IMAGE_HEIGHT = 180.dp

/** JSON and text start collapsed: a step can carry a whole UI tree. */
@Composable
private fun AppQaEvidenceEntry(entry: AppQaEvidenceEntryUiState, onOpenFile: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(JwSpacing.tiny)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(JwSpacing.small)) {
            JwSectionHeader(
                title = entry.title,
                expanded = if (entry.body != null) expanded else null,
                onToggleExpanded = if (entry.body != null) ({ expanded = !expanded }) else null,
                contentPadding = PaddingValues(),
                modifier = Modifier.weight(1f),
            )
            entry.file?.let { file -> JwButton(text = stringResource(Res.string.app_qa_open_file), onClick = { onOpenFile(file) }, style = JwButtonStyle.Text) }
        }
        if (entry.description.isNotEmpty()) JwText(style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary, text = entry.description)
        if (expanded) entry.body?.let { JwCodeBlock(text = it, wrap = true, maxLines = EVIDENCE_MAX_LINES) }
    }
}

private const val EVIDENCE_MAX_LINES = 200

@Preview
@Composable
private fun AppQaItemDetailPreview() {
    JwTheme(darkTheme = false) {
        AppQaItemDetail(item = AppQaPreviewUiStates.failedItem, onOpenReport = {}, onOpenFile = {}, onShowImage = {})
    }
}
