package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.runtime.Composable
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.record.StepOutcome
import com.kitakkun.jetwhale.host.appqa.report.OverallVerdict
import com.kitakkun.jetwhale.host.ui.JwTone
import org.jetbrains.compose.resources.stringResource
import java.util.Locale

@Composable
internal fun ItemOutcome.label(): String = stringResource(
    when (this) {
        ItemOutcome.Pending -> Res.string.app_qa_outcome_pending
        ItemOutcome.Running -> Res.string.app_qa_outcome_running
        ItemOutcome.Passed -> Res.string.app_qa_outcome_passed
        ItemOutcome.Failed -> Res.string.app_qa_outcome_failed
        ItemOutcome.Flaky -> Res.string.app_qa_outcome_flaky
        ItemOutcome.Stopped -> Res.string.app_qa_outcome_stopped
        ItemOutcome.Blocked -> Res.string.app_qa_outcome_blocked
        ItemOutcome.Skipped -> Res.string.app_qa_outcome_skipped
    },
)

internal val ItemOutcome.tone: JwTone
    get() = when (this) {
        ItemOutcome.Passed -> JwTone.Success
        ItemOutcome.Failed -> JwTone.Error
        ItemOutcome.Flaky, ItemOutcome.Stopped, ItemOutcome.Blocked -> JwTone.Warning
        ItemOutcome.Running -> JwTone.Accent
        ItemOutcome.Pending, ItemOutcome.Skipped -> JwTone.Neutral
    }

@Composable
internal fun StepOutcome.label(): String = when (this) {
    StepOutcome.Running -> ItemOutcome.Running.label()
    StepOutcome.Passed -> ItemOutcome.Passed.label()
    StepOutcome.Failed -> ItemOutcome.Failed.label()
    StepOutcome.Stopped -> ItemOutcome.Stopped.label()
    StepOutcome.Blocked -> ItemOutcome.Blocked.label()
}

internal val StepOutcome.tone: JwTone
    get() = when (this) {
        StepOutcome.Running -> JwTone.Accent
        StepOutcome.Passed -> JwTone.Success
        StepOutcome.Failed -> JwTone.Error
        StepOutcome.Stopped, StepOutcome.Blocked -> JwTone.Warning
    }

@Composable
internal fun RunPhase.label(): String = stringResource(
    when (this) {
        RunPhase.Preflight -> Res.string.app_qa_phase_preflight
        RunPhase.Running -> Res.string.app_qa_phase_running
        RunPhase.Evaluating -> Res.string.app_qa_phase_evaluating
        RunPhase.Done -> Res.string.app_qa_phase_done
        RunPhase.Superseded -> Res.string.app_qa_phase_superseded
    },
)

@Composable
internal fun OverallVerdict.label(): String = stringResource(
    when (this) {
        OverallVerdict.Running -> Res.string.app_qa_verdict_running
        OverallVerdict.Failed -> Res.string.app_qa_verdict_failed
        OverallVerdict.Incomplete -> Res.string.app_qa_verdict_incomplete
        OverallVerdict.Verified -> Res.string.app_qa_verdict_verified
        OverallVerdict.VerifiedCoverageNotChecked -> Res.string.app_qa_verdict_verified_coverage_not_checked
    },
)

internal val OverallVerdict.tone: JwTone
    get() = when (this) {
        OverallVerdict.Running -> JwTone.Accent
        OverallVerdict.Failed -> JwTone.Error
        OverallVerdict.Incomplete -> JwTone.Warning
        OverallVerdict.Verified, OverallVerdict.VerifiedCoverageNotChecked -> JwTone.Success
    }

/** `1 min 5 s`, `12.3 s` or `850 ms`. */
internal fun formatDuration(millis: Long): String = when {
    millis < 1_000 -> "$millis ms"
    millis < 60_000 -> String.format(Locale.ROOT, "%.1f s", millis / 1_000.0)
    else -> "${millis / 60_000} min ${millis % 60_000 / 1_000} s"
}
