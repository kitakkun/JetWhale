package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.LocalAiOperatedUiTargets
import com.kitakkun.jetwhale.host.ui.JwColors
import com.kitakkun.jetwhale.host.ui.JwTheme
import com.kitakkun.jetwhale.tools.docsscreenshots.InMemoryPluginStorage
import com.kitakkun.jetwhale.tools.docsscreenshots.PluginSceneSurface
import org.jetbrains.skia.ColorType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalJetWhaleApi::class)
class DeviceToolbarTest {
    @Test
    fun `each device button is announced by its label once`() = runComposeUiTest {
        setContent { JwTheme(darkTheme = false) { Toolbar(emulator, androidCapabilities, ScreenPower(awake = true, locked = false), hasXrViewControls = false, xrPassthrough = null) } }

        listOf("Home", "Back", "Recent apps", "Power", "Volume up", "Volume down", "Screen off").forEach { label ->
            assertEquals(listOf(label), contentDescriptionOf(label))
        }
    }

    @Test
    fun `a simulator's disabled volume buttons are announced with the reason once`() = runComposeUiTest {
        setContent { JwTheme(darkTheme = false) { Toolbar(simulator, simulatorCapabilities, screenPower = null, hasXrViewControls = false, xrPassthrough = null) } }

        val label = "Volume up: a simulator's volume buttons cannot be pressed from here"
        assertEquals(listOf(label), contentDescriptionOf(label))
    }

    @Test
    fun `a control is ringed only while an agent operates its target`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var operatedUiTargets by mutableStateOf(emptySet<Any>())
        setContent {
            JwTheme(darkTheme = false) {
                CompositionLocalProvider(LocalAiOperatedUiTargets provides operatedUiTargets) {
                    Toolbar(emulator, androidCapabilities, ScreenPower(awake = true, locked = false), hasXrViewControls = false, xrPassthrough = null)
                }
            }
        }
        val controlLabels = listOf(emulator.name, "Home", "Back", "Volume up", "Screen off", "Record", "Screenshot")
        mapOf(
            MirrorUiTarget.DevicePicker to listOf(emulator.name),
            MirrorUiTarget.HardwareButton(DeviceButton.Home) to listOf("Home"),
            MirrorUiTarget.HardwareButton(DeviceButton.VolumeUp) to listOf("Volume up"),
            MirrorUiTarget.ScreenPowerButton to listOf("Screen off"),
            MirrorUiTarget.RecordingButton to listOf("Record"),
            MirrorUiTarget.ScreenshotButton to listOf("Screenshot"),
            MirrorUiTarget.LiveView to emptyList(),
            MirrorUiTarget.CaptureList to emptyList(),
        ).forEach { (target, ringedLabels) ->
            operatedUiTargets = setOf(target)
            mainClock.advanceTimeByFrame()

            assertEquals(ringedLabels, controlLabels.filter { isControlRinged(it) }, "while $target is operated")
        }
    }

    @Test
    fun `an XR emulator's view controls are announced, and each is ringed only while an agent operates it`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var operatedUiTargets by mutableStateOf(emptySet<Any>())
        setContent {
            JwTheme(darkTheme = false) {
                CompositionLocalProvider(LocalAiOperatedUiTargets provides operatedUiTargets) {
                    Toolbar(xrEmulator, xrEmulatorCapabilities, ScreenPower(awake = true, locked = false), hasXrViewControls = true, xrPassthrough = false)
                }
            }
        }
        val lookAroundLabel = "Look around: drag the screen to turn the view, and turn the wheel to go closer"
        val recenterLabel = "Recenter the view"
        val passthroughLabel = "Passthrough off: show the room"
        listOf("All apps", lookAroundLabel, recenterLabel, passthroughLabel).forEach { label -> assertEquals(listOf(label), contentDescriptionOf(label)) }

        mapOf(
            MirrorUiTarget.XrLookAroundButton to lookAroundLabel,
            MirrorUiTarget.XrRecenterButton to recenterLabel,
            MirrorUiTarget.XrPassthroughButton to passthroughLabel,
        ).forEach { (target, ringedLabel) ->
            operatedUiTargets = setOf(target)
            mainClock.advanceTimeByFrame()

            assertEquals(listOf(ringedLabel), listOf(lookAroundLabel, recenterLabel, passthroughLabel).filter { isControlRinged(it) }, "while $target is operated")
        }
    }

    @Test
    fun `look around ends when the device under the same id no longer offers it, so a drag swipes again`() = runComposeUiTest {
        var device by mutableStateOf(xrEmulator)
        var capabilities by mutableStateOf(xrEmulatorCapabilities)
        var hasXrViewControls by mutableStateOf(true)
        val actions = CountingMirrorActions()
        val surface = MirrorSurface().apply {
            switchTo(xrEmulator.id)
            startStream().writeFrame(width = 100, height = 100, colorType = ColorType.BGRA_8888) { true }
        }
        setContent {
            PluginSceneSurface(darkTheme = false, storage = InMemoryPluginStorage(emptyMap())) {
                MirrorScreen(
                    devices = listOf(device),
                    capabilities = capabilities,
                    hasXrViewControls = hasXrViewControls,
                    missingTools = emptyList(),
                    selectedId = device.id,
                    state = MirrorState.Streaming,
                    notices = IgnoredNotices,
                    screenPower = null,
                    xrPassthrough = null,
                    recordingSinceMillis = null,
                    videoPaused = false,
                    surface = surface,
                    actions = actions,
                    showCaptures = false,
                    livenessOf = { DeviceLiveness.Live },
                    onToggleCaptures = {},
                    onShowGrid = {},
                    capturesPanel = {},
                )
            }
        }
        val dragAcrossTheScreen: TouchInjectionScope.() -> Unit = {
            down(center)
            moveBy(Offset(80f, 0f))
            up()
        }
        onNodeWithContentDescription("Look around: drag the screen to turn the view, and turn the wheel to go closer").performClick()
        onRoot().performTouchInput(dragAcrossTheScreen)
        assertTrue(actions.dragTurns > 0)
        assertEquals(0, actions.swipes)
        device = xrEmulator.copy(kind = DeviceKind.AndroidEmulator)
        capabilities = androidCapabilities
        hasXrViewControls = false
        waitForIdle()
        val turnsWhileLookingAround = actions.dragTurns

        onRoot().performTouchInput(dragAcrossTheScreen)

        assertEquals(turnsWhileLookingAround, actions.dragTurns)
        assertEquals(1, actions.swipes)
        surface.close()
    }

    @Test
    fun `the video button pauses the shown device's video, and resumes it once paused`() = runComposeUiTest {
        var videoPaused by mutableStateOf(false)
        val actions = VideoPauseLoggingActions()
        setContent {
            JwTheme(darkTheme = false) {
                DeviceToolbar(
                    pane = DevicePaneState(
                        devices = listOf(emulator),
                        device = emulator,
                        capabilities = androidCapabilities,
                        hasXrViewControls = false,
                        state = MirrorState.Streaming,
                        screenPower = null,
                        xrPassthrough = null,
                        recordingSinceMillis = null,
                        videoPaused = videoPaused,
                    ),
                    actions = actions,
                    showCaptures = false,
                    lookingAround = false,
                    livenessOf = { DeviceLiveness.Live },
                    onToggleCaptures = {},
                    onToggleLookingAround = {},
                    onShowGrid = {},
                )
            }
        }

        onNodeWithContentDescription("Pause video").performClick()
        videoPaused = true
        onNodeWithContentDescription("Resume video").performClick()

        assertEquals(listOf(emulator.id), actions.pausedDeviceIds)
        assertEquals(listOf(emulator.id), actions.resumedDeviceIds)
    }

    /**
     * Whether the AI accent shows on the control [label] names, by its content description or, for the device
     * picker, its text: nothing else in the toolbar is drawn in it.
     */
    private fun SemanticsNodeInteractionsProvider.isControlRinged(label: String): Boolean {
        val aiAccent = JwColors.light().aiAccent
        val pixels = onNode(hasContentDescription(label) or hasText(label)).captureToImage().toPixelMap()
        return (0 until pixels.width).any { x ->
            (0 until pixels.height).any { y ->
                val pixel = pixels[x, y]
                abs(pixel.red - aiAccent.red) < ACCENT_TOLERANCE && abs(pixel.green - aiAccent.green) < ACCENT_TOLERANCE && abs(pixel.blue - aiAccent.blue) < ACCENT_TOLERANCE
            }
        }
    }

    private fun SemanticsNodeInteractionsProvider.contentDescriptionOf(label: String): List<String>? = onNodeWithContentDescription(label).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)

    private val emulator = DeviceListing(id = MirrorDeviceId("emulator-5554"), name = "Pixel 9", kind = DeviceKind.AndroidEmulator, osVersion = null)

    private val xrEmulator = DeviceListing(id = MirrorDeviceId("emulator-5556"), name = "Android XR", kind = DeviceKind.AndroidXrEmulator, osVersion = null)

    private val xrEmulatorCapabilities = DeviceCapabilities(
        inputRefusal = null,
        buttons = listOf(DeviceButton.Home, DeviceButton.Back, DeviceButton.Recents, DeviceButton.AllApps, DeviceButton.Power),
        recording = true,
        screenPower = true,
    )

    private val simulator = DeviceListing(id = MirrorDeviceId("0A1B2C3D-SIMULATOR"), name = "iPhone 16", kind = DeviceKind.IosSimulator, osVersion = "iOS 18.5")

    private val androidCapabilities = DeviceCapabilities(inputRefusal = null, buttons = DeviceButton.entries, recording = true, screenPower = true)

    private val simulatorCapabilities = DeviceCapabilities(
        inputRefusal = null,
        buttons = listOf(DeviceButton.Home, DeviceButton.Recents, DeviceButton.Power),
        recording = true,
        screenPower = false,
    )

    private companion object {
        /** Close enough to count a pixel where the ring's highlight peaks, far enough to tell it from the toolbar's greys. */
        const val ACCENT_TOLERANCE = 0.1f
    }
}

@Composable
private fun Toolbar(device: DeviceListing, capabilities: DeviceCapabilities, screenPower: ScreenPower?, hasXrViewControls: Boolean, xrPassthrough: Boolean?) {
    DeviceToolbar(
        pane = DevicePaneState(
            devices = listOf(device),
            device = device,
            capabilities = capabilities,
            hasXrViewControls = hasXrViewControls,
            state = MirrorState.Streaming,
            screenPower = screenPower,
            xrPassthrough = xrPassthrough,
            recordingSinceMillis = null,
            videoPaused = false,
        ),
        actions = NoMirrorActions,
        showCaptures = false,
        lookingAround = false,
        livenessOf = { DeviceLiveness.Live },
        onToggleCaptures = {},
        onToggleLookingAround = {},
        onShowGrid = {},
    )
}

/** Counts the swipes and look-around turns a drag on the screen asks for; does nothing else. */
private class CountingMirrorActions : MirrorActions by NoMirrorActions {
    var swipes = 0
    var dragTurns = 0

    override fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) {
        swipes++
    }

    override fun turnXrViewWithDrag(dragFromInScreenWidths: Offset, dragToInScreenWidths: Offset) {
        dragTurns++
    }
}

/** Records the devices whose video the toolbar asks to pause or resume; does nothing else. */
private class VideoPauseLoggingActions : MirrorActions by NoMirrorActions {
    val pausedDeviceIds = mutableListOf<MirrorDeviceId>()
    val resumedDeviceIds = mutableListOf<MirrorDeviceId>()

    override fun pauseVideo(deviceId: MirrorDeviceId) {
        pausedDeviceIds += deviceId
    }

    override fun resumeVideo(deviceId: MirrorDeviceId) {
        resumedDeviceIds += deviceId
    }
}
