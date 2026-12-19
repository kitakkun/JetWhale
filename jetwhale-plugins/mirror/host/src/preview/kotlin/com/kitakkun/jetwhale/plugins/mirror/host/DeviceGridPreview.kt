package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwTheme
import kotlinx.coroutines.awaitCancellation
import kotlin.time.Clock

private val gridDevices = listOf(
    DeviceListing(id = MirrorDeviceId("emulator-5554"), name = "Pixel 9", kind = DeviceKind.AndroidEmulator, osVersion = null),
    DeviceListing(id = MirrorDeviceId("0A1B2C3D-SIMULATOR"), name = "iPhone 16", kind = DeviceKind.IosSimulator, osVersion = "iOS 18.5"),
    DeviceListing(id = MirrorDeviceId("00008110-DEVICE"), name = "iPhone 13", kind = DeviceKind.IosDevice, osVersion = "iOS 26.6.1"),
)

private val gridStates = mapOf(
    MirrorDeviceId("emulator-5554") to ThumbnailState.ScreenOff,
    MirrorDeviceId("0A1B2C3D-SIMULATOR") to ThumbnailState.Loading,
    MirrorDeviceId("00008110-DEVICE") to ThumbnailState.Failed("The iPhone's screen was not found among this Mac's capture devices. Connect it by USB, unlock it and trust this Mac."),
)

@Preview
@Composable
private fun DeviceGridPreview() {
    JwTheme(darkTheme = true) {
        DeviceGrid(
            devices = gridDevices,
            selectedId = MirrorDeviceId("emulator-5554"),
            missingTools = emptyList(),
            notices = PreviewNotices(notice = null),
            recording = previewGridRecording,
            recordingActions = PreviewGridRecordingActions,
            thumbnailOf = { id -> DeviceThumbnail(image = null, updatedAtMillis = null, state = gridStates.getValue(id)) },
            poll = { _, _ -> awaitCancellation() },
            livenessOf = { DeviceLiveness.Unknown },
            videoPausedDeviceIds = emptySet(),
            onOpen = {},
            onScreenshot = {},
            onPauseVideo = {},
            onResumeVideo = {},
            onScreenshotAll = {},
            clock = Clock.System,
        )
    }
}

@Preview
@Composable
private fun DeviceGridVideoPausedPreview() {
    JwTheme(darkTheme = false) {
        DeviceGrid(
            devices = gridDevices,
            selectedId = null,
            missingTools = emptyList(),
            notices = PreviewNotices(notice = null),
            recording = previewGridRecording,
            recordingActions = PreviewGridRecordingActions,
            thumbnailOf = { id -> DeviceThumbnail(image = null, updatedAtMillis = null, state = gridStates.getValue(id)) },
            poll = { _, _ -> awaitCancellation() },
            livenessOf = { id -> if (id == MirrorDeviceId("emulator-5554")) DeviceLiveness.Paused else DeviceLiveness.Unknown },
            videoPausedDeviceIds = setOf(MirrorDeviceId("emulator-5554")),
            onOpen = {},
            onScreenshot = {},
            onPauseVideo = {},
            onResumeVideo = {},
            onScreenshotAll = {},
            clock = Clock.System,
        )
    }
}

@Preview
@Composable
private fun DeviceGridEmptyPreview() {
    JwTheme(darkTheme = true) {
        DeviceGrid(
            devices = emptyList(),
            selectedId = null,
            missingTools = listOf("adb was not found; install the Android SDK platform tools to mirror Android devices."),
            notices = PreviewNotices(notice = MirrorNotice("Saved 3 screenshots", isError = false, actions = listOf(NoticeAction.OpenCaptures), details = emptyList())),
            recording = previewGridRecording,
            recordingActions = PreviewGridRecordingActions,
            thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
            poll = { _, _ -> awaitCancellation() },
            livenessOf = { DeviceLiveness.Unknown },
            videoPausedDeviceIds = emptySet(),
            onOpen = {},
            onScreenshot = {},
            onPauseVideo = {},
            onResumeVideo = {},
            onScreenshotAll = {},
            clock = Clock.System,
        )
    }
}

@Preview
@Composable
private fun DevicePickerPreview() {
    JwTheme(darkTheme = true) {
        DevicePicker(
            devices = gridDevices,
            selected = gridDevices.first(),
            livenessOf = { id -> if (id == MirrorDeviceId("emulator-5554")) DeviceLiveness.Live else DeviceLiveness.Unknown },
            onSelect = {},
            onShowAll = {},
        )
    }
}

@Preview
@Composable
private fun LivenessDotPreview() {
    JwTheme(darkTheme = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DeviceLiveness.entries.forEach { LivenessDot(it) }
        }
    }
}

@Preview
@Composable
private fun VideoPausedTagPreview() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        JwTheme(darkTheme = false) { VideoPausedTag() }
        JwTheme(darkTheme = true) { VideoPausedTag() }
    }
}

private val previewGridRecording = GridRecordingState(recordingDeviceIds = setOf(MirrorDeviceId("emulator-5554")), recordableDevices = emptyList(), warningSuppressed = false)

private object PreviewGridRecordingActions : GridRecordingActions {
    override fun recordAll() = Unit

    override fun stopAll() = Unit

    override fun suppressWarning() = Unit
}

@Preview
@Composable
private fun RecordAllWarningDialogPreview() {
    JwTheme(darkTheme = true) {
        RecordAllWarningDialog(targets = gridDevices, onRecord = {}, onCancel = {})
    }
}

@Preview
@Composable
private fun RecordAllButtonPreview() {
    JwTheme(darkTheme = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RecordAllButton(GridRecordingState(recordingDeviceIds = emptySet(), recordableDevices = gridDevices, warningSuppressed = false), PreviewGridRecordingActions)
            RecordAllButton(previewGridRecording, PreviewGridRecordingActions)
            RecordingDot()
        }
    }
}
