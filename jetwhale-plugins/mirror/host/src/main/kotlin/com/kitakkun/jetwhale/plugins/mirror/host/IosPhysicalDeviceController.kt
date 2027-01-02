package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.ui.unit.IntSize
import com.kitakkun.jetwhale.plugins.xctestrunner.XcTestRunnerButton
import com.kitakkun.jetwhale.plugins.xctestrunner.XcTestRunnerPointSpace
import com.kitakkun.jetwhale.plugins.xctestrunner.XcTestRunnerTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/**
 * A physical iOS device over USB, called [deviceName]. Its screen comes from the iPhone capture
 * helper through [iphoneScreenCapturePool], shared with everything else that reads it: the live view,
 * screenshots and recordings, which ffmpeg decodes and wraps. Input goes through the XCTest runner,
 * signed with the user's development team and reached through `iproxy`; driving a device that way
 * is experimental: it follows Apple's and Appium's documentation and has not been tried on one.
 *
 * The capture comes before the runner. Starting it switches the iPhone's USB connection over,
 * which drops iproxy's connection to the runner, so the runner is started only once the capture
 * sends frames, and input starts the capture before it reaches the runner. The capture outlives
 * its last use by the pool's idle timeout, and its stop switches the connection back, after
 * which the next input finds the runner gone and starts it again. A capture that cannot start
 * leaves input, and the screen's size, to the runner alone.
 */
internal class IosPhysicalDeviceController(
    private val udid: String,
    private val deviceName: String,
    iosMajorVersion: Int?,
    private val iphoneScreenCapturePool: IphoneScreenCapturePool,
    private val ffmpegPath: String?,
    private val xcTestRunnerClient: XcTestRunnerClient?,
) : XcTestRunnerDeviceController {
    private val runnerTarget = XcTestRunnerTarget.Device(udid, iosMajorVersion)

    override val capabilities: DeviceCapabilities
        get() {
            val refusal = inputRefusal()
            return DeviceCapabilities(
                inputRefusal = refusal,
                buttons = if (refusal == null) listOf(DeviceButton.Home, DeviceButton.Power, DeviceButton.VolumeUp, DeviceButton.VolumeDown) else emptyList(),
                recording = ffmpegPath != null,
                screenPower = false,
            )
        }

    /** A key frame of the current screen, asked of the capture for a reader of its own, as a PNG. */
    override suspend fun captureScreenshot(): ByteArray {
        val ffmpegPath = requireFfmpegPath("a screenshot of an iPhone")
        return withStartedScreenCapture { screenCapture ->
            screenCapture.subscribe().use { subscription ->
                withContext(Dispatchers.IO) { firstH264FrameAsPng(subscription.stream, ffmpegPath, STILL_FRAME_TIMEOUT_MILLIS) }
            }
        }
    }

    /**
     * The size of the frames the capture sends, starting a capture when none runs, or the size the
     * runner reports when the capture fails and the iPhone takes input.
     */
    override suspend fun screenSize(): IntSize = try {
        withStartedScreenCapture(::awaitFrameSize)
    } catch (e: DeviceControlException) {
        if (inputRefusal() != null) throw e
        checkNotNull(xcTestRunnerClient).screenSize(runnerTarget)
    }

    override suspend fun tap(x: Int, y: Int) = sendInput { input, target -> input.tap(target, x, y, XcTestRunnerPointSpace.Fixed) }

    override suspend fun longPress(x: Int, y: Int, durationMillis: Int) = sendInput { input, target -> input.longPress(target, x = x, y = y, durationMillis = durationMillis, space = XcTestRunnerPointSpace.Fixed) }

    override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = sendInput { input, target ->
        input.swipe(target, fromX = fromX, fromY = fromY, toX = toX, toY = toY, durationMillis = durationMillis, space = XcTestRunnerPointSpace.Fixed)
    }

    override suspend fun pressButton(button: DeviceButton) {
        val runnerButton = when (button) {
            DeviceButton.Home -> XcTestRunnerButton.Home
            DeviceButton.Power -> XcTestRunnerButton.Lock
            DeviceButton.VolumeUp -> XcTestRunnerButton.VolumeUp
            DeviceButton.VolumeDown -> XcTestRunnerButton.VolumeDown
            DeviceButton.Back, DeviceButton.Recents, DeviceButton.AllApps -> throw deviceControlError("an iPhone has no ${button.label} button to press from here")
        }
        sendInput { input, target -> input.pressButton(target, runnerButton) }
    }

    override suspend fun inputText(text: String) = sendInput { input, target -> input.typeText(target, text) }

    override suspend fun keepRunnerAlive(duration: Duration): Instant = sendInput { input, target -> input.keepRunnerAlive(target, duration) }

    override fun runnerKeptAliveUntil(): Instant? = xcTestRunnerClient?.runnerKeptAliveUntil(runnerTarget)

    private suspend fun <T> sendInput(command: suspend (XcTestRunnerClient, XcTestRunnerTarget) -> T): T {
        inputRefusal()?.let { throw deviceControlError(it) }
        // Starting the capture drops iproxy's connection to the runner, so it comes before the
        // input; a capture that cannot start leaves input to the runner alone.
        try {
            withStartedScreenCapture(::awaitFrameSize)
        } catch (_: DeviceControlException) {
        }
        return command(checkNotNull(xcTestRunnerClient), runnerTarget)
    }

    /**
     * Starts the runner ahead of the first input, once the iPhone can take input and its screen is
     * being captured; until then, does nothing.
     */
    fun startRunnerInBackground() {
        if (inputRefusal() == null && iphoneScreenCapturePool.isCapturing(udid)) checkNotNull(xcTestRunnerClient).startRunnerInBackground(runnerTarget)
    }

    private fun inputRefusal(): String? = if (xcTestRunnerClient == null) "driving an iPhone needs Xcode's xcodebuild, which was not found" else xcTestRunnerClient.refusalFor(runnerTarget)

    override suspend fun screenPower(): ScreenPower = throw deviceControlError(NO_SCREEN_POWER)

    override suspend fun wake() = throw deviceControlError(NO_SCREEN_POWER)

    override suspend fun sleep() = throw deviceControlError(NO_SCREEN_POWER)

    override suspend fun startRecording(outputFile: File): DeviceRecording {
        val ffmpegPath = requireFfmpegPath("recording an iPhone")
        val screenCapture = iphoneScreenCapturePool.acquire(udid, deviceName)
        var recorder: H264FileRecorder? = null
        try {
            screenCapture.awaitStarted()
            val subscription = screenCapture.subscribe()
            try {
                recorder = withContext(Dispatchers.IO) { H264FileRecorder(subscription.stream, ffmpegPath, outputFile, subscription::endStreamAfterQueued) }
            } finally {
                if (recorder == null) subscription.close()
            }
        } finally {
            if (recorder == null) iphoneScreenCapturePool.release(screenCapture)
        }
        val startedRecorder = checkNotNull(recorder)
        return object : DeviceRecording {
            override suspend fun stop(): File = try {
                withContext(Dispatchers.IO) { startedRecorder.stop() }
            } finally {
                iphoneScreenCapturePool.release(screenCapture)
            }
        }
    }

    /**
     * A reader of the capture at its own size, which ffmpeg shrinks to the size it is shown at; the
     * runner is started once the capture's first frame has arrived.
     */
    override suspend fun openVideoStream(wanted: IntSize?): VideoStream {
        val ffmpegPath = requireFfmpegPath("mirroring an iPhone")
        val screenCapture = iphoneScreenCapturePool.acquire(udid, deviceName)
        var subscription: H264Subscription? = null
        try {
            screenCapture.awaitStarted()
            screenCapture.firstFrameSize.invokeOnCompletion { failure -> if (failure == null) startRunnerInBackground() }
            subscription = screenCapture.subscribe()
        } finally {
            if (subscription == null) iphoneScreenCapturePool.release(screenCapture)
        }
        val openedSubscription = checkNotNull(subscription)
        val released = AtomicBoolean(false)
        return VideoStream.H264(openedSubscription.stream, ffmpegPath) {
            openedSubscription.close()
            if (released.compareAndSet(false, true)) iphoneScreenCapturePool.release(screenCapture)
        }
    }

    private suspend fun <T> withStartedScreenCapture(use: suspend (IphoneScreenCaptureRun) -> T): T {
        val screenCapture = iphoneScreenCapturePool.acquire(udid, deviceName)
        try {
            screenCapture.awaitStarted()
            return use(screenCapture)
        } finally {
            iphoneScreenCapturePool.release(screenCapture)
        }
    }

    private suspend fun awaitFrameSize(screenCapture: IphoneScreenCaptureRun): IntSize = screenCapture.frameSize
        ?: withTimeoutOrNull(FIRST_FRAME_WAIT_MILLIS) { screenCapture.firstFrameSize.await() }
        ?: throw deviceControlError("the iPhone sent no picture of its screen within ${FIRST_FRAME_WAIT_MILLIS / 1000} s. Unlock it and keep its screen on.")

    private fun requireFfmpegPath(use: String): String = ffmpegPath ?: throw deviceControlError("$use needs ffmpeg to decode its video. $FFMPEG_INSTALL")
}

/** How long a screenshot waits for the capture's key frame. */
private const val STILL_FRAME_TIMEOUT_MILLIS = 10_000L

/** How long a running capture gets to send its first frame. */
private const val FIRST_FRAME_WAIT_MILLIS = 10_000L
