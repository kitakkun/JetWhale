package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.host.ui.JwColors
import com.kitakkun.jetwhale.host.ui.JwTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.ColorType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

@OptIn(ExperimentalTestApi::class)
class DeviceGridTest {
    private val devices = List(12) { index -> DeviceListing(MirrorDeviceId("device-$index"), "Device $index", DeviceKind.AndroidEmulator, osVersion = null) }

    @Test
    fun `only the tiles on screen poll, and a tile that scrolls away stops`() = runComposeUiTest {
        val polling = mutableSetOf<MirrorDeviceId>()
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices,
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
                    poll = { id, _ ->
                        polling += id
                        try {
                            awaitCancellation()
                        } finally {
                            polling -= id
                        }
                    },
                    livenessOf = { DeviceLiveness.Unknown },
                    videoPausedDeviceIds = emptySet(),
                    onOpen = {},
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                    clock = Clock.System,
                    modifier = Modifier.size(width = 400.dp, height = 400.dp),
                )
            }
        }
        waitForIdle()

        assertTrue(polling.isNotEmpty())
        assertTrue(polling.size < devices.size, "every tile polled: $polling")
        assertTrue(MirrorDeviceId("device-0") in polling)
        assertTrue(MirrorDeviceId("device-11") !in polling)
    }

    @Test
    fun `clicking a tile opens that device`() = runComposeUiTest {
        var opened: MirrorDeviceId? = null
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(2),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
                    poll = { _, _ -> awaitCancellation() },
                    livenessOf = { DeviceLiveness.Unknown },
                    videoPausedDeviceIds = emptySet(),
                    onOpen = { opened = it },
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                    clock = Clock.System,
                )
            }
        }

        onNodeWithText("Device 1").performClick()

        assertEquals(MirrorDeviceId("device-1"), opened)
    }

    @Test
    fun `the device picker lists every device and selects the one clicked`() = runComposeUiTest {
        var selected: MirrorDeviceId? = null
        setContent {
            JwTheme(darkTheme = true) {
                DevicePicker(
                    devices = devices.take(3),
                    selected = devices.first(),
                    livenessOf = { DeviceLiveness.Unknown },
                    onSelect = { selected = it },
                    onShowAll = {},
                )
            }
        }

        onNodeWithText("Device 0").performClick()
        onNodeWithText("Device 2").performClick()

        assertEquals(MirrorDeviceId("device-2"), selected)
    }

    @Test
    fun `picking all devices from the picker shows the grid`() = runComposeUiTest {
        var showedAll = false
        setContent {
            JwTheme(darkTheme = true) {
                DevicePicker(
                    devices = devices.take(3),
                    selected = devices.first(),
                    livenessOf = { DeviceLiveness.Unknown },
                    onSelect = {},
                    onShowAll = { showedAll = true },
                )
            }
        }

        onNodeWithText("Device 0").performClick()
        onNodeWithText("All devices", substring = true).performClick()

        assertTrue(showedAll)
    }

    @Test
    fun `with no devices the grid says how to get one and offers the commands`() = runComposeUiTest {
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = emptyList(),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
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

        onNodeWithText("No devices").assertExists()
        onNodeWithText("adb devices").assertExists()
        onNodeWithText("xcrun simctl list devices available").assertExists()
    }

    @Test
    fun `the grid's picker names how many devices it shows`() = runComposeUiTest {
        setContent {
            JwTheme(darkTheme = true) {
                DevicePicker(devices = devices.take(3), selected = null, livenessOf = { DeviceLiveness.Unknown }, onSelect = {}, onShowAll = {})
            }
        }

        onNodeWithText("All devices (3)").assertExists()
    }

    @Test
    fun `hovering a tile offers open and screenshot for that device`() = runComposeUiTest {
        var screenshotOf: MirrorDeviceId? = null
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(2),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
                    poll = { _, _ -> awaitCancellation() },
                    livenessOf = { DeviceLiveness.Unknown },
                    videoPausedDeviceIds = emptySet(),
                    onOpen = {},
                    onScreenshot = { screenshotOf = it },
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                    clock = Clock.System,
                )
            }
        }
        onNodeWithContentDescription("Screenshot of Device 1").assertDoesNotExist()

        onNodeWithText("Device 1").performMouseInput { moveTo(center) }
        onNodeWithContentDescription("Screenshot of Device 1").performClick()

        assertEquals(MirrorDeviceId("device-1"), screenshotOf)
    }

    @Test
    fun `enter on a focused tile opens that device`() = runComposeUiTest {
        var opened: MirrorDeviceId? = null
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(2),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
                    poll = { _, _ -> awaitCancellation() },
                    livenessOf = { DeviceLiveness.Unknown },
                    videoPausedDeviceIds = emptySet(),
                    onOpen = { opened = it },
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                    clock = Clock.System,
                )
            }
        }

        onNodeWithText("Device 1").requestFocus()
        onNodeWithText("Device 1").performKeyInput { pressKey(Key.Enter) }

        assertEquals(MirrorDeviceId("device-1"), opened)
    }

    @Test
    fun `pausing a tile's video stops its polling until it is resumed, and leaves the other tiles polling`() = runComposeUiTest {
        var videoPausedDeviceIds by mutableStateOf(emptySet<MirrorDeviceId>())
        val polling = mutableSetOf<MirrorDeviceId>()
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(2),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    clock = Clock.System,
                    videoPausedDeviceIds = videoPausedDeviceIds,
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
                    poll = { id, _ ->
                        polling += id
                        try {
                            awaitCancellation()
                        } finally {
                            polling -= id
                        }
                    },
                    livenessOf = { DeviceLiveness.Unknown },
                    onOpen = {},
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                )
            }
        }
        waitForIdle()

        videoPausedDeviceIds = setOf(MirrorDeviceId("device-1"))
        waitForIdle()
        val pollingWhilePaused = polling.toSet()
        videoPausedDeviceIds = emptySet()
        waitForIdle()

        assertEquals(setOf(MirrorDeviceId("device-0")), pollingWhilePaused)
        assertEquals(setOf(MirrorDeviceId("device-0"), MirrorDeviceId("device-1")), polling)
    }

    @Test
    fun `a paused tile is marked paused, filled so that it reads over the screenshot`() = runComposeUiTest {
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(2),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    clock = Clock.System,
                    videoPausedDeviceIds = setOf(MirrorDeviceId("device-1")),
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Live) },
                    poll = { _, _ -> awaitCancellation() },
                    livenessOf = { DeviceLiveness.Unknown },
                    onOpen = {},
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                )
            }
        }

        val neutralToneFill = JwColors.dark().textSecondary

        onAllNodesWithText("Paused").assertCountEquals(1)
        onNodeWithText("Paused", useUnmergedTree = true).assertTextIsOnFill(neutralToneFill)
    }

    @Test
    fun `a device paused in the single view before the grid captured it shows the single view's picture on its tile, with no poll`() = runComposeUiTest {
        val singleViewSurface = MirrorSurface().apply {
            switchTo(MirrorDeviceId("device-1"))
            startStream().writeFrame(width = 4, height = 8, colorType = ColorType.BGRA_8888) { true }
        }
        val thumbnails = DeviceThumbnails(refreshIntervalMillis = 1_000L, maxConcurrentCaptures = 1, decodeDispatcher = Dispatchers.Unconfined, clock = Clock.System)
        DevicePictureCopier(singleViewSurface, thumbnails).copySurfaceFrameToThumbnailIfMissing(MirrorDeviceId("device-1"))
        val polling = mutableSetOf<MirrorDeviceId>()
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(2),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    clock = Clock.System,
                    videoPausedDeviceIds = setOf(MirrorDeviceId("device-1")),
                    thumbnailOf = thumbnails::thumbnailOf,
                    poll = { id, _ ->
                        polling += id
                        try {
                            awaitCancellation()
                        } finally {
                            polling -= id
                        }
                    },
                    livenessOf = { DeviceLiveness.Unknown },
                    onOpen = {},
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                )
            }
        }
        waitForIdle()

        onNodeWithContentDescription("Screen of Device 1", useUnmergedTree = true).assertExists()
        onNodeWithText("Video paused", useUnmergedTree = true).assertExists()
        assertEquals(setOf(MirrorDeviceId("device-0")), polling.toSet())
        thumbnails.close()
        singleViewSurface.close()
    }

    @Test
    fun `hovering a tile offers to pause its video, and hovering a paused one to resume it`() = runComposeUiTest {
        var pausedId: MirrorDeviceId? = null
        var resumedId: MirrorDeviceId? = null
        setContent {
            JwTheme(darkTheme = true) {
                DeviceGrid(
                    devices = devices.take(3),
                    selectedId = null,
                    missingTools = emptyList(),
                    notices = IgnoredNotices,
                    recording = NotRecording,
                    recordingActions = IgnoredRecordingActions,
                    clock = Clock.System,
                    videoPausedDeviceIds = setOf(MirrorDeviceId("device-2")),
                    thumbnailOf = { DeviceThumbnail(image = null, updatedAtMillis = null, state = ThumbnailState.Loading) },
                    poll = { _, _ -> awaitCancellation() },
                    livenessOf = { DeviceLiveness.Unknown },
                    onOpen = {},
                    onScreenshot = {},
                    onPauseVideo = { pausedId = it },
                    onResumeVideo = { resumedId = it },
                    onScreenshotAll = {},
                )
            }
        }

        onNodeWithText("Device 1").performMouseInput { moveTo(center) }
        onNodeWithContentDescription("Pause the video of Device 1").performClick()
        onNodeWithText("Device 2").performMouseInput { moveTo(center) }
        onNodeWithContentDescription("Resume the video of Device 2").performClick()

        assertEquals(MirrorDeviceId("device-1"), pausedId)
        assertEquals(MirrorDeviceId("device-2"), resumedId)
    }
}

private val NotRecording = GridRecordingState(recordingDeviceIds = emptySet(), recordableDevices = emptyList(), warningSuppressed = false)

private object IgnoredRecordingActions : GridRecordingActions {
    override fun recordAll() = Unit

    override fun stopAll() = Unit

    override fun suppressWarning() = Unit
}
