package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import com.kitakkun.jetwhale.host.ui.JwTheme
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorType
import java.io.File

private const val PREVIEW_NO_TEAM_REFUSAL = "driving an iPhone needs your Apple development team, which signs the XCTest runner that sends its input"

private val previewDevices = listOf(
    DeviceListing(id = MirrorDeviceId("emulator-5554"), name = "Pixel 9", kind = DeviceKind.AndroidEmulator, osVersion = null),
    DeviceListing(id = MirrorDeviceId("0A1B2C3D-SIMULATOR"), name = "iPhone 16", kind = DeviceKind.IosSimulator, osVersion = "iOS 18.5"),
    DeviceListing(id = MirrorDeviceId("00008110-DEVICE"), name = "iPhone 13", kind = DeviceKind.IosDevice, osVersion = "iOS 26.6.1"),
    DeviceListing(id = MirrorDeviceId("emulator-5556"), name = "Android XR", kind = DeviceKind.AndroidXrEmulator, osVersion = null),
)

private val androidCapabilities = DeviceCapabilities(
    inputRefusal = null,
    buttons = listOf(DeviceButton.Home, DeviceButton.Back, DeviceButton.Power),
    recording = true,
    screenPower = true,
)

private val previewCaptures = listOf(
    previewCapture(index = 0, kind = CaptureKind.Screenshot, durationMillis = null),
    previewCapture(index = 1, kind = CaptureKind.Recording, durationMillis = 12_400),
)

private fun previewCapture(index: Int, kind: CaptureKind, durationMillis: Long?) = Capture(
    file = File("/tmp/captures/Pixel-9-1a2b3c4d/2026-09-25/10300$index-${kind.suffix}.${kind.extension}"),
    info = CaptureInfo(
        deviceId = MirrorDeviceId("emulator-5554"),
        deviceName = "Pixel 9",
        platform = "Android",
        deviceKind = "Emulator",
        osVersion = null,
        kind = kind,
        widthPx = 1080,
        heightPx = 2400,
        capturedAtEpochMillis = 1_790_300_000_000 + index * 60_000L,
        durationMillis = durationMillis,
    ),
)

private object NoThumbnails : ThumbnailSource {
    override fun cachedThumbnail(capture: Capture): ImageBitmap? = null

    override suspend fun loadThumbnail(capture: Capture): ImageBitmap? = null
}

private object NoCaptureActions : CapturesActions {
    override fun showAllDevices(all: Boolean) = Unit

    override fun filterKind(kind: CaptureKind?) = Unit

    override fun filterDay(day: String?) = Unit

    override fun select(capture: Capture?) = Unit

    override fun open(capture: Capture) = Unit

    override fun reveal(capture: Capture) = Unit

    override fun copy(capture: Capture) = Unit

    override fun copyPath(capture: Capture) = Unit

    override fun delete(capture: Capture) = Unit

    override fun openDeviceFolder() = Unit

    override fun chooseFolder() = Unit
}

private object NoActions : MirrorActions {
    override fun select(deviceId: MirrorDeviceId) = Unit

    override fun tap(x: Int, y: Int) = Unit

    override fun longPress(x: Int, y: Int, durationMillis: Int) = Unit

    override fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = Unit

    override fun pressButton(button: DeviceButton) = Unit

    override fun inputText(text: String) = Unit

    override fun saveScreenshot() = Unit

    override fun recordSelectedDevice() = Unit

    override fun stopSelectedRecording() = Unit

    override fun wake() = Unit

    override fun sleep() = Unit

    override fun turnXrViewWithDrag(dragFromInScreenWidths: Offset, dragToInScreenWidths: Offset) = Unit

    override fun moveXrViewForward(meters: Double) = Unit

    override fun recenterXrView() = Unit

    override fun setXrPassthrough(on: Boolean) = Unit

    override fun retryLiveVideo() = Unit

    override fun pauseVideo(deviceId: MirrorDeviceId) = Unit

    override fun resumeVideo(deviceId: MirrorDeviceId) = Unit

    override val developmentTeam: String? get() = null

    override fun updateDevelopmentTeam(team: String?) = Unit
}

@Preview
@Composable
private fun MirrorScreenStreamingPreview() {
    JwTheme(darkTheme = true) {
        MirrorScreen(
            devices = previewDevices,
            capabilities = androidCapabilities,
            hasXrViewControls = false,
            missingTools = emptyList(),
            selectedId = MirrorDeviceId("emulator-5554"),
            state = MirrorState.Streaming,
            notices = PreviewNotices(notice = MirrorNotice.saved(previewCaptures.first())),
            screenPower = ScreenPower(awake = true, locked = false),
            xrPassthrough = null,
            recordingSinceMillis = null,
            videoPaused = false,
            surface = rememberPreviewSurface(),
            actions = NoActions,
            showCaptures = false,
            livenessOf = { DeviceLiveness.Live },
            onToggleCaptures = {},
            onShowGrid = {},
            capturesPanel = {},
        )
    }
}

@Preview
@Composable
private fun MirrorScreenVideoPausedPreview() {
    JwTheme(darkTheme = false) {
        MirrorScreen(
            devices = previewDevices,
            capabilities = androidCapabilities,
            hasXrViewControls = false,
            missingTools = emptyList(),
            selectedId = MirrorDeviceId("emulator-5554"),
            state = MirrorState.Idle,
            notices = PreviewNotices(notice = null),
            screenPower = ScreenPower(awake = true, locked = false),
            xrPassthrough = null,
            recordingSinceMillis = null,
            videoPaused = true,
            surface = rememberPreviewSurface(),
            actions = NoActions,
            showCaptures = false,
            livenessOf = { DeviceLiveness.Paused },
            onToggleCaptures = {},
            onShowGrid = {},
            capturesPanel = {},
        )
    }
}

@Preview
@Composable
private fun MirrorScreenScreenOffPreview() {
    JwTheme(darkTheme = true) {
        MirrorScreen(
            devices = previewDevices,
            capabilities = androidCapabilities,
            hasXrViewControls = false,
            missingTools = emptyList(),
            selectedId = MirrorDeviceId("emulator-5554"),
            state = MirrorState.Streaming,
            notices = PreviewNotices(notice = null),
            screenPower = ScreenPower(awake = false, locked = true),
            xrPassthrough = null,
            recordingSinceMillis = null,
            videoPaused = false,
            surface = rememberPreviewSurface(),
            actions = NoActions,
            showCaptures = false,
            livenessOf = { DeviceLiveness.Live },
            onToggleCaptures = {},
            onShowGrid = {},
            capturesPanel = {},
        )
    }
}

@Preview
@Composable
private fun MirrorScreenNoFramesPreview() {
    JwTheme(darkTheme = false) {
        MirrorScreen(
            devices = previewDevices,
            capabilities = DeviceCapabilities(inputRefusal = PREVIEW_NO_TEAM_REFUSAL, buttons = emptyList(), recording = false, screenPower = false),
            hasXrViewControls = false,
            missingTools = listOf("adb was not found, so Android devices are not listed. Install the Android SDK platform tools."),
            selectedId = MirrorDeviceId("00008110-DEVICE"),
            state = MirrorState.NoFrames(noFramesHints(DeviceKind.IosDevice)),
            notices = PreviewNotices(notice = null),
            screenPower = null,
            xrPassthrough = null,
            recordingSinceMillis = null,
            videoPaused = false,
            surface = remember(::MirrorSurface),
            actions = NoActions,
            showCaptures = false,
            livenessOf = { DeviceLiveness.Live },
            onToggleCaptures = {},
            onShowGrid = {},
            capturesPanel = {},
        )
    }
}

@Preview
@Composable
private fun MirrorScreenEmptyPreview() {
    JwTheme(darkTheme = false) {
        MirrorScreen(
            devices = emptyList(),
            capabilities = null,
            hasXrViewControls = false,
            missingTools = emptyList(),
            selectedId = null,
            state = MirrorState.Idle,
            notices = PreviewNotices(notice = null),
            screenPower = null,
            xrPassthrough = null,
            recordingSinceMillis = null,
            videoPaused = false,
            surface = remember(::MirrorSurface),
            actions = NoActions,
            showCaptures = false,
            livenessOf = { DeviceLiveness.Live },
            onToggleCaptures = {},
            onShowGrid = {},
            capturesPanel = {},
        )
    }
}

@Preview
@Composable
private fun MirrorScreenWithCapturesPreview() {
    JwTheme(darkTheme = true) {
        MirrorScreen(
            devices = previewDevices,
            capabilities = androidCapabilities,
            hasXrViewControls = false,
            missingTools = emptyList(),
            selectedId = MirrorDeviceId("emulator-5554"),
            state = MirrorState.Streaming,
            notices = PreviewNotices(notice = null),
            screenPower = ScreenPower(awake = true, locked = false),
            xrPassthrough = null,
            recordingSinceMillis = 0L,
            videoPaused = false,
            surface = rememberPreviewSurface(),
            actions = NoActions,
            showCaptures = true,
            livenessOf = { DeviceLiveness.Live },
            onToggleCaptures = {},
            onShowGrid = {},
            capturesPanel = { CapturesPanelPreview() },
        )
    }
}

@Preview
@Composable
private fun CapturesPanelPreview() {
    JwTheme(darkTheme = false) {
        CapturesPanel(
            captures = previewCaptures,
            allDevices = false,
            kind = null,
            day = null,
            selected = previewCaptures.first(),
            thumbnails = NoThumbnails,
            actions = NoCaptureActions,
        )
    }
}

@Preview
@Composable
private fun CapturesPanelRecordingPreview() {
    JwTheme(darkTheme = true) {
        CapturesPanel(
            captures = previewCaptures,
            allDevices = false,
            kind = null,
            day = null,
            selected = previewCaptures.last(),
            thumbnails = NoThumbnails,
            actions = NoCaptureActions,
        )
    }
}

@Preview
@Composable
private fun MirrorVideoPreview() {
    JwTheme(darkTheme = true) {
        MirrorVideo(surface = rememberPreviewSurface(), deviceId = MirrorDeviceId("emulator-5554"), interactive = true, actions = NoActions, lookingAround = false, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun rememberPreviewSurface(): MirrorSurface = remember {
    MirrorSurface().apply {
        switchTo(MirrorDeviceId("emulator-5554"))
        startStream().writeFrame(width = 108, height = 240, colorType = ColorType.BGRA_8888) { bitmap ->
            bitmap.erase(Color.makeRGB(r = 0x3D, g = 0x5A, b = 0xFE))
            true
        }
    }
}

@Preview
@Composable
private fun DeviceToolbarPreview() {
    JwTheme(darkTheme = false) {
        Column {
            DeviceToolbar(
                pane = previewPane(previewDevices[0], androidCapabilities, recordingSinceMillis = null),
                actions = NoActions,
                showCaptures = false,
                lookingAround = false,
                livenessOf = { DeviceLiveness.Live },
                onToggleCaptures = {},
                onToggleLookingAround = {},
                onShowGrid = {},
            )
            DeviceToolbar(
                pane = previewPane(previewDevices[0], androidCapabilities, recordingSinceMillis = 0L),
                actions = NoActions,
                showCaptures = true,
                lookingAround = false,
                livenessOf = { DeviceLiveness.Live },
                onToggleCaptures = {},
                onToggleLookingAround = {},
                onShowGrid = {},
            )
            DeviceToolbar(
                pane = previewPane(
                    device = previewDevices[1],
                    capabilities = DeviceCapabilities(inputRefusal = null, buttons = listOf(DeviceButton.Home), recording = true, screenPower = false),
                    recordingSinceMillis = null,
                ),
                actions = NoActions,
                showCaptures = false,
                lookingAround = false,
                livenessOf = { DeviceLiveness.Live },
                onToggleCaptures = {},
                onToggleLookingAround = {},
                onShowGrid = {},
            )
            DeviceToolbar(
                pane = previewPane(
                    device = previewDevices[3],
                    capabilities = DeviceCapabilities(
                        inputRefusal = null,
                        buttons = listOf(DeviceButton.Home, DeviceButton.Back, DeviceButton.Recents, DeviceButton.AllApps, DeviceButton.Power),
                        recording = true,
                        screenPower = true,
                    ),
                    recordingSinceMillis = null,
                ),
                actions = NoActions,
                showCaptures = false,
                lookingAround = true,
                livenessOf = { DeviceLiveness.Live },
                onToggleCaptures = {},
                onToggleLookingAround = {},
                onShowGrid = {},
            )
        }
    }
}

private fun previewPane(device: DeviceListing, capabilities: DeviceCapabilities, recordingSinceMillis: Long?) = DevicePaneState(
    devices = previewDevices,
    device = device,
    capabilities = capabilities,
    hasXrViewControls = device.kind == DeviceKind.AndroidXrEmulator,
    state = MirrorState.Streaming,
    screenPower = ScreenPower(awake = true, locked = false).takeIf { capabilities.screenPower },
    xrPassthrough = true.takeIf { device.kind == DeviceKind.AndroidXrEmulator },
    recordingSinceMillis = recordingSinceMillis,
    videoPaused = false,
)

@Preview
@Composable
private fun IphoneInputBannerPreview() {
    JwTheme(darkTheme = false) {
        Column {
            IphoneInputBanner(inputRefusal = PREVIEW_NO_TEAM_REFUSAL, developmentTeam = null, onUpdateDevelopmentTeam = {})
            IphoneInputBanner(inputRefusal = "driving an iPhone needs iproxy, which forwards a port to it over USB: brew install libimobiledevice", developmentTeam = "ABCDE12345", onUpdateDevelopmentTeam = {})
            IphoneInputBanner(inputRefusal = null, developmentTeam = "ABCDE12345", onUpdateDevelopmentTeam = {})
        }
    }
}
