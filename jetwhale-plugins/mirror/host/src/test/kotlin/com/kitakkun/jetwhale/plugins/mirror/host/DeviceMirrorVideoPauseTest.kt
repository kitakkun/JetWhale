package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.IntSize
import com.kitakkun.jetwhale.tools.docsscreenshots.InMemoryPluginStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock

class DeviceMirrorVideoPauseTest {
    private val root: File = Files.createTempDirectory("mirror-captures").toFile()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val notices = MirrorNotices(scope)
    private val mirror = DeviceMirror(
        discovery = testDeviceDiscovery(locatedToolPaths()),
        developmentTeamSetting = emptyDevelopmentTeamSetting(),
        captures = MirrorCaptures(root, storage = InMemoryPluginStorage(emptyMap()), scope = scope, zone = ZoneOffset.UTC, notices = notices, ffmpegPath = CompletableDeferred(value = null), clipboard = CaptureClipboard(osascriptPath = null)),
        notices = notices,
        scope = scope,
    )

    @AfterTest
    fun cleanUp() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        root.deleteRecursively()
    }

    @Test
    fun `pausing the mirrored device's video closes its stream and opens none while it stays paused`() = runBlocking {
        val controller = HeldOpenEmulator()
        mirror.surface.viewSize = IntSize(540, 1200)
        val session = scope.launch { mirror.mirror(MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Pixel 9", DeviceKind.AndroidEmulator, osVersion = null), controller)) }
        withTimeout(EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS) { controller.firstOpened.await() }

        mirror.pauseVideo(MirrorDeviceId("emulator-5556"))
        Snapshot.sendApplyNotifications()

        withTimeout(EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS) { controller.firstClosed.await() }
        val reopened = withTimeoutOrNull(STREAM_CLOSE_OR_REOPEN_TIMEOUT_MILLIS) { controller.reopened.await() }
        session.cancel()

        assertNull(reopened)
    }

    @Test
    fun `resuming the mirrored device's video opens a new stream`() = runBlocking {
        val controller = HeldOpenEmulator()
        mirror.surface.viewSize = IntSize(540, 1200)
        val session = scope.launch { mirror.mirror(MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Pixel 9", DeviceKind.AndroidEmulator, osVersion = null), controller)) }
        withTimeout(EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS) { controller.firstOpened.await() }
        mirror.pauseVideo(MirrorDeviceId("emulator-5556"))
        Snapshot.sendApplyNotifications()
        withTimeout(EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS) { controller.firstClosed.await() }

        mirror.resumeVideo(MirrorDeviceId("emulator-5556"))
        Snapshot.sendApplyNotifications()

        withTimeout(EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS) { controller.reopened.await() }
        session.cancel()
    }

    @Test
    fun `pausing another device's video leaves the mirrored device's stream open`() = runBlocking {
        val controller = HeldOpenEmulator()
        mirror.surface.viewSize = IntSize(540, 1200)
        val session = scope.launch { mirror.mirror(MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Pixel 9", DeviceKind.AndroidEmulator, osVersion = null), controller)) }
        withTimeout(EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS) { controller.firstOpened.await() }

        mirror.pauseVideo(MirrorDeviceId("emulator-5558"))
        Snapshot.sendApplyNotifications()

        val closed = withTimeoutOrNull(STREAM_CLOSE_OR_REOPEN_TIMEOUT_MILLIS) { controller.firstClosed.await() }
        session.cancel()

        assertNull(closed)
    }

    @Test
    fun `a device paused in the grid before the single view showed it opens there on the grid's picture, with no stream`() = runBlocking {
        val controller = HeldOpenEmulator()
        val device = MirrorDevice(DeviceListing(MirrorDeviceId("emulator-5556"), "Pixel 9", DeviceKind.AndroidEmulator, osVersion = null), controller)
        DeviceThumbnails(refreshIntervalMillis = 1L, maxConcurrentCaptures = 1, decodeDispatcher = Dispatchers.Default, clock = Clock.System).use { thumbnails ->
            var captured = false
            thumbnails.keepFresh(heightPx = 40) { device.takeUnless { captured }.also { captured = true } }
            mirror.pauseVideo(device.id)
            Snapshot.sendApplyNotifications()
            mirror.surface.viewSize = IntSize(540, 1200)
            val session = scope.launch { mirror.mirror(device) }

            DevicePictureCopier(mirror.surface, thumbnails).copyThumbnailToSurfaceIfMissing(device.id)
            val opened = withTimeoutOrNull(STREAM_CLOSE_OR_REOPEN_TIMEOUT_MILLIS) { controller.firstOpened.await() }
            val shown = mirror.surface.frameImageOf(device.id)
            session.cancel()

            assertEquals(Color(HELD_OPEN_SCREENSHOT_COLOR), shown?.toPixelMap()?.let { it[it.width / 2, it.height / 2] })
            assertNull(opened)
        }
    }
}

/** Bounds a wait for the mirror to open or close a stream it should, so a hang fails the test instead of stalling it. */
private const val EXPECTED_STREAM_EVENT_TIMEOUT_MILLIS = 5_000L

/** Longer than the mirror takes to close a stream, or to open the next once one has ended. */
private const val STREAM_CLOSE_OR_REOPEN_TIMEOUT_MILLIS = 1_000L

private const val HELD_OPEN_SCREENSHOT_COLOR = 0xFFFF0000.toInt()

/**
 * An emulator whose streams send nothing and stay open until the mirror closes them, and whose
 * screenshots are all [HELD_OPEN_SCREENSHOT_COLOR].
 */
private class HeldOpenEmulator : DeviceController {
    private val opened = AtomicInteger()

    val firstOpened = CompletableDeferred<Unit>()

    val firstClosed = CompletableDeferred<Unit>()

    /** Completes once the mirror opens a second stream. */
    val reopened = CompletableDeferred<Unit>()

    override val capabilities = DeviceCapabilities(inputRefusal = null, buttons = emptyList(), recording = false, screenPower = false)

    override suspend fun screenSize(): IntSize = IntSize(1080, 2400)

    override suspend fun openVideoStream(wanted: IntSize?): VideoStream {
        val isFirst = opened.incrementAndGet() == 1
        val writer = PipedOutputStream()
        val frames = PipedInputStream(writer)
        if (isFirst) firstOpened.complete(Unit) else reopened.complete(Unit)
        return VideoStream.EmulatorRgba(
            frames = frames,
            cancel = {
                writer.close()
                if (isFirst) firstClosed.complete(Unit)
            },
        )
    }

    override suspend fun screenPower(): ScreenPower = throw deviceControlError(NO_SCREEN_POWER)

    override suspend fun wake() = Unit

    override suspend fun sleep() = Unit

    override suspend fun startRecording(outputFile: File): DeviceRecording = throw deviceControlError("no recording in tests")

    override suspend fun captureScreenshot(): ByteArray = Surface.makeRasterN32Premul(20, 40).use { surface ->
        surface.canvas.clear(HELD_OPEN_SCREENSHOT_COLOR)
        surface.makeImageSnapshot().use { checkNotNull(it.encodeToData(EncodedImageFormat.PNG)).bytes }
    }

    override suspend fun tap(x: Int, y: Int) = Unit

    override suspend fun longPress(x: Int, y: Int, durationMillis: Int) = Unit

    override suspend fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = Unit

    override suspend fun pressButton(button: DeviceButton) = Unit

    override suspend fun inputText(text: String) = Unit
}
