package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import com.kitakkun.jetwhale.host.appqa.record.ItemOutcome
import com.kitakkun.jetwhale.host.appqa.record.ItemRecord
import com.kitakkun.jetwhale.host.appqa.record.RunPhase
import com.kitakkun.jetwhale.host.appqa.runs.AppQaExportRequest
import com.kitakkun.jetwhale.host.appqa.runs.AppQaReportPlace
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunSnapshot
import com.kitakkun.jetwhale.host.appqa.runs.AppQaRunSummary
import com.kitakkun.jetwhale.host.architecture.ActionEffect
import com.kitakkun.jetwhale.host.architecture.MutationErrorEffect
import com.kitakkun.jetwhale.host.architecture.ScreenChannel
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import soil.query.compose.rememberMutation
import soil.query.compose.rememberSubscription
import soil.query.compose.util.MutatedEffect
import java.nio.file.Path

@Composable
context(presenterContext: AppQaPresenterContext)
fun appQaScreenPresenter(
    screenChannel: ScreenChannel<AppQaScreenAction, AppQaScreenActionResult>,
    runs: List<AppQaRunSummary>,
): AppQaScreenUiState {
    val selection = retain { AppQaScreenSelection() }
    var fullSizeImage by retain { mutableStateOf<AppQaImageUiState?>(null) }
    var message by retain { mutableStateOf<AppQaMessage?>(null) }

    val liveRunDirectories = runs.filter(AppQaRunSummary::live).map { it.runDirectory.toString() }.toSet()
    LaunchedEffect(liveRunDirectories) { selection.followNewLiveRuns(liveRunDirectories) }
    val runDirectory = selection.runDirectoryAmong(runs)
    val runSnapshot = runDirectory?.let { directory ->
        val key = remember(directory) { presenterContext.runSnapshotSubscriptionKeyFactory.create(Path.of(directory)) }
        rememberSubscription(key).data
    }
    val nowEpochMillis by produceState(presenterContext.clock.now().toEpochMilliseconds(), runSnapshot?.live) {
        while (runSnapshot?.live == true) {
            value = presenterContext.clock.now().toEpochMilliseconds()
            delay(ELAPSED_TICK_MILLIS)
        }
    }

    val exportMutation = rememberMutation(presenterContext.exportAppQaRunMutationKey)
    val writeReportLinkMutation = rememberMutation(presenterContext.writeAppQaReportLinkMutationKey)
    val addRunsDirectoryMutation = rememberMutation(presenterContext.addAppQaRunsDirectoryMutationKey)

    ActionEffect(screenChannel) { action ->
        when (action) {
            is AppQaScreenAction.SelectRun -> selection.pickRun(action.runDirectory)
            is AppQaScreenAction.SelectItem -> selection.pickItem(action.itemId)
            is AppQaScreenAction.OpenRunFolder -> addRunsDirectoryMutation.mutate(action.folder)
            is AppQaScreenAction.Export -> runDirectory?.let { exportMutation.mutate(AppQaExportRequest(Path.of(it), action.format, action.destination)) }
            is AppQaScreenAction.OpenReport -> runDirectory?.let { writeReportLinkMutation.mutate(AppQaReportPlace(Path.of(it), action.itemId, action.attempt, action.stepIndex)) }
            is AppQaScreenAction.ShowImage -> fullSizeImage = action.image
            is AppQaScreenAction.DismissMessage -> message = null
        }
    }

    MutatedEffect(addRunsDirectoryMutation) { pickedRunDirectory -> pickedRunDirectory?.let { selection.pickRun(it.toString()) } }
    MutatedEffect(exportMutation) { written -> message = AppQaMessage.Exported(written.toString()) }
    MutatedEffect(writeReportLinkMutation) { page -> screenChannel.emit(AppQaScreenActionResult.ReportPageWritten(page)) }
    MutationErrorEffect(addRunsDirectoryMutation) { error -> message = AppQaMessage.NoRunsInFolder(error.message.orEmpty()) }
    MutationErrorEffect(exportMutation) { error -> message = AppQaMessage.ExportFailed(error.message.orEmpty()) }
    MutationErrorEffect(writeReportLinkMutation) { error -> message = AppQaMessage.OpenReportFailed(error.message.orEmpty()) }

    return AppQaScreenUiState(
        runs = runs.map(AppQaRunSummary::toRowUiState).toImmutableList(),
        selectedRunDirectory = runDirectory,
        run = runSnapshot?.let { it.toUiState(selectedItemId = selection.itemIdIn(it), nowEpochMillis = nowEpochMillis) },
        fullSizeImage = fullSizeImage,
        message = message,
    )
}

private const val ELAPSED_TICK_MILLIS = 1_000L

/**
 * What the user picked on the screen. Until they pick a run, the screen shows the newest live one,
 * or else the newest; a run that starts while the screen is open takes over, since that is the one
 * they are waiting for. Until they pick an item, it shows the first failure, or else the item
 * running, or else the end sections once the run is done.
 */
@Stable
private class AppQaScreenSelection {
    private var pickedRunDirectory by mutableStateOf<String?>(null)
    private var pickedItem by mutableStateOf<PickedItem?>(null)
    private var knownLiveRunDirectories by mutableStateOf(emptySet<String>())

    fun pickRun(runDirectory: String) {
        pickedRunDirectory = runDirectory
        pickedItem = null
    }

    fun pickItem(itemId: String?) {
        pickedItem = PickedItem(itemId)
    }

    fun followNewLiveRuns(liveRunDirectories: Set<String>) {
        if (knownLiveRunDirectories.containsAll(liveRunDirectories)) return
        knownLiveRunDirectories = knownLiveRunDirectories + liveRunDirectories
        pickedRunDirectory = null
        pickedItem = null
    }

    fun runDirectoryAmong(runs: List<AppQaRunSummary>): String? = pickedRunDirectory
        ?: (runs.firstOrNull(AppQaRunSummary::live) ?: runs.firstOrNull())?.runDirectory?.toString()

    fun itemIdIn(runSnapshot: AppQaRunSnapshot): String? {
        pickedItem?.let { return it.itemId }
        val items = runSnapshot.record.items
        val shown = items.firstOrNull { it.outcome == ItemOutcome.Failed || it.outcome == ItemOutcome.Flaky }
            ?: items.firstOrNull { it.outcome == ItemOutcome.Running }
            ?: items.firstOrNull().takeIf { runSnapshot.record.phase.let { it != RunPhase.Done && it != RunPhase.Superseded } }
        return shown?.let(ItemRecord::qualifiedId)
    }
}

/** An item the user picked; [itemId] null is the end sections. */
@JvmInline
private value class PickedItem(val itemId: String?)
