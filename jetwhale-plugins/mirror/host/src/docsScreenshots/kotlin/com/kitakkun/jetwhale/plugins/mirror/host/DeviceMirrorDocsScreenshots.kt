package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.kitakkun.jetwhale.tools.docsscreenshots.DocsScreenshot
import com.kitakkun.jetwhale.tools.docsscreenshots.DocsScreenshotRecorder
import com.kitakkun.jetwhale.tools.docsscreenshots.InMemoryPluginStorage
import com.kitakkun.jetwhale.tools.docsscreenshots.PluginSceneSurface
import com.kitakkun.jetwhale.tools.docsscreenshots.onSurface
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * [MirrorScreen] and [DeviceGrid] rather than the Root: the Root drives a live [DeviceMirror],
 * which needs adb or Xcode and a device. Each device shows [SampleAppScreenPainter]'s made-up app as
 * its picture.
 */
@OptIn(ExperimentalTestApi::class)
class DeviceMirrorDocsScreenshots {
    private val recorder = DocsScreenshotRecorder.fromImagesDirectorySystemProperty()

    @Test
    fun `the live view of an Android emulator`() = recorder.record(
        DocsScreenshot(page = PAGE, name = "live", surfaceSize = DpSize(688.dp, 520.dp), density = 2f, displayWidthCssPx = 688),
    ) { darkTheme ->
        setMirrorScreenContent(darkTheme, showCaptures = false)
        onSurface()
    }

    @Test
    fun `the grid of every device`() = recorder.record(
        DocsScreenshot(page = PAGE, name = "grid", surfaceSize = DpSize(860.dp, 480.dp), density = 1.6f, displayWidthCssPx = 688),
    ) { darkTheme ->
        val thumbnails = mapOf(
            PIXEL_EMULATOR.id to ThumbnailState.Live,
            IPHONE.id to ThumbnailState.Live,
            PIXEL_DEVICE.id to ThumbnailState.ScreenOff,
        ).mapValues { (id, state) ->
            DeviceThumbnail(image = sampleAppScreenImage(SCREEN_SIZES.getValue(id)), updatedAtMillis = DOCS_SCREENSHOT_TIME_MILLIS, state = state)
        }
        setContent {
            PluginSceneSurface(darkTheme = darkTheme, storage = InMemoryPluginStorage(emptyMap())) {
                DeviceGrid(
                    devices = DEVICES,
                    selectedId = PIXEL_EMULATOR.id,
                    missingTools = emptyList(),
                    notices = PreviewNotices(notice = null),
                    recording = GridRecordingState(recordingDeviceIds = emptySet(), recordableDevices = listOf(PIXEL_EMULATOR, IPHONE, PIXEL_DEVICE), warningSuppressed = false),
                    recordingActions = NoGridRecordingActions,
                    thumbnailOf = thumbnails::getValue,
                    poll = { _, _ -> awaitCancellation() },
                    livenessOf = { id -> if (thumbnails.getValue(id).state == ThumbnailState.ScreenOff) DeviceLiveness.ScreenOff else DeviceLiveness.Live },
                    videoPausedDeviceIds = emptySet(),
                    onOpen = {},
                    onScreenshot = {},
                    onPauseVideo = {},
                    onResumeVideo = {},
                    onScreenshotAll = {},
                    clock = DocsScreenshotTimeClock,
                )
            }
        }
        onSurface()
    }

    @Test
    fun `the captures panel beside the live view`() = recorder.record(
        DocsScreenshot(page = PAGE, name = "captures", surfaceSize = DpSize(860.dp, 560.dp), density = 1.6f, displayWidthCssPx = 688),
    ) { darkTheme ->
        setMirrorScreenContent(darkTheme, showCaptures = true)
        onSurface()
    }
}

@OptIn(ExperimentalTestApi::class)
private fun SkikoComposeUiTest.setMirrorScreenContent(darkTheme: Boolean, showCaptures: Boolean) {
    val surface = MirrorSurface().apply {
        switchTo(PIXEL_EMULATOR.id)
        val (width, height) = SCREEN_SIZES.getValue(PIXEL_EMULATOR.id)
        startStream().writeFrame(width = width, height = height, colorType = ColorType.N32) { target ->
            SampleAppScreenPainter(Canvas(target), width = width, height = height).drawScreen()
            true
        }
    }
    setContent {
        PluginSceneSurface(darkTheme = darkTheme, storage = InMemoryPluginStorage(emptyMap())) {
            MirrorScreen(
                devices = DEVICES,
                capabilities = DeviceCapabilities(inputRefusal = null, buttons = listOf(DeviceButton.Home, DeviceButton.Back, DeviceButton.Recents, DeviceButton.Power, DeviceButton.VolumeUp, DeviceButton.VolumeDown), recording = true, screenPower = true),
                hasXrViewControls = false,
                missingTools = emptyList(),
                selectedId = PIXEL_EMULATOR.id,
                state = MirrorState.Streaming,
                notices = PreviewNotices(notice = null),
                screenPower = ScreenPower(awake = true, locked = false),
                xrPassthrough = null,
                recordingSinceMillis = null,
                videoPaused = false,
                surface = surface,
                actions = NoMirrorActions,
                showCaptures = showCaptures,
                livenessOf = { id -> if (id == PIXEL_DEVICE.id) DeviceLiveness.ScreenOff else DeviceLiveness.Live },
                onToggleCaptures = {},
                onShowGrid = {},
                capturesPanel = {
                    CapturesPanel(
                        captures = CAPTURES,
                        allDevices = false,
                        kind = null,
                        day = null,
                        selected = CAPTURES.first(),
                        thumbnails = SampleAppThumbnails,
                        actions = NoCapturesActions,
                    )
                },
            )
        }
    }
}

private object NoMirrorActions : MirrorActions {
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

private object NoGridRecordingActions : GridRecordingActions {
    override fun recordAll() = Unit

    override fun stopAll() = Unit

    override fun suppressWarning() = Unit
}

private object NoCapturesActions : CapturesActions {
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

/** Every capture shows the made-up app, at the size of the device that took it. */
private object SampleAppThumbnails : ThumbnailSource {
    override fun cachedThumbnail(capture: Capture): ImageBitmap = sampleAppScreenImage(SCREEN_SIZES.getValue(capture.info.deviceId))

    override suspend fun loadThumbnail(capture: Capture): ImageBitmap = cachedThumbnail(capture)
}

private const val PAGE = "device-mirror"

private val PIXEL_EMULATOR = DeviceListing(id = MirrorDeviceId("emulator-5554"), name = "Pixel 9", kind = DeviceKind.AndroidEmulator, osVersion = null)

private val IPHONE = DeviceListing(id = MirrorDeviceId("4F1C2B9A-7D3E-4A55-9C10-2B6E8F0A1D34"), name = "iPhone 16", kind = DeviceKind.IosSimulator, osVersion = "iOS 18.5")

private val PIXEL_DEVICE = DeviceListing(id = MirrorDeviceId("28241FDH20031K"), name = "Pixel 7", kind = DeviceKind.AndroidDevice, osVersion = null)

private val DEVICES = listOf(PIXEL_EMULATOR, PIXEL_DEVICE, IPHONE)

/** Each device's frame size, at a third of its real resolution: enough for the pane it is shown in. */
private val SCREEN_SIZES = mapOf(
    PIXEL_EMULATOR.id to (360 to 800),
    IPHONE.id to (393 to 852),
    PIXEL_DEVICE.id to (360 to 780),
)

/** Absolute, as the panel shows a capture's absolute path: a relative one would resolve against this checkout. */
private const val CAPTURES_DIRECTORY = "/Users/sample/.jetwhale/plugin-data/com.kitakkun.jetwhale.mirror/captures/Pixel-9-3fa2c1d0"

/** When the shots are taken, after every capture below: 2026-10-01 10:15 UTC. */
private const val DOCS_SCREENSHOT_TIME_MILLIS = 1_790_849_700_000

/** Stands still at [DOCS_SCREENSHOT_TIME_MILLIS], so the grid's "Updated … ago" reads the same in every run. */
private object DocsScreenshotTimeClock : Clock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(DOCS_SCREENSHOT_TIME_MILLIS)
}

private const val MILLIS_PER_MINUTE = 60_000L

private const val MILLIS_PER_SECOND = 1_000L

/** Newest first, as the panel lists them. */
private val CAPTURES = listOf(
    pixelEmulatorCapture(kind = CaptureKind.Screenshot, minutesBeforeDocsScreenshot = 3, durationMillis = null),
    pixelEmulatorCapture(kind = CaptureKind.Recording, minutesBeforeDocsScreenshot = 28, durationMillis = 18_400),
    pixelEmulatorCapture(kind = CaptureKind.Screenshot, minutesBeforeDocsScreenshot = 40, durationMillis = null),
    pixelEmulatorCapture(kind = CaptureKind.Screenshot, minutesBeforeDocsScreenshot = 45, durationMillis = null),
)

private fun pixelEmulatorCapture(kind: CaptureKind, minutesBeforeDocsScreenshot: Int, durationMillis: Long?): Capture {
    val capturedAtEpochMillis = DOCS_SCREENSHOT_TIME_MILLIS - minutesBeforeDocsScreenshot * MILLIS_PER_MINUTE
    val time = LocalDateTime.ofEpochSecond(capturedAtEpochMillis / MILLIS_PER_SECOND, 0, ZoneOffset.UTC)
    return Capture(
        file = File("$CAPTURES_DIRECTORY/${time.toLocalDate()}/%02d%02d%02d-${kind.suffix}.${kind.extension}".format(time.hour, time.minute, time.second)),
        info = CaptureInfo(
            deviceId = PIXEL_EMULATOR.id,
            deviceName = PIXEL_EMULATOR.name,
            platform = "Android",
            deviceKind = PIXEL_EMULATOR.kind.label,
            osVersion = null,
            kind = kind,
            widthPx = 1080,
            heightPx = 2400,
            capturedAtEpochMillis = capturedAtEpochMillis,
            durationMillis = durationMillis,
        ),
    )
}

private fun sampleAppScreenImage(size: Pair<Int, Int>): ImageBitmap {
    val (width, height) = size
    val bitmap = Bitmap()
    bitmap.allocN32Pixels(width, height, opaque = true)
    SampleAppScreenPainter(Canvas(bitmap), width = width, height = height).drawScreen()
    return bitmap.asComposeImageBitmap()
}

/**
 * A made-up shopping app, "Sample App", drawn onto [canvas] at [width] by [height] pixels: a status
 * bar, a title, a search field, four products and a button. It stands in for a real app on the
 * mirrored devices.
 */
private class SampleAppScreenPainter(private val canvas: Canvas, private val width: Int, private val height: Int) {
    private val scale = width / BASE_WIDTH
    private val regularTypeface = checkNotNull(FontMgr.default.legacyMakeTypeface("", FontStyle.NORMAL))
    private val boldTypeface = checkNotNull(FontMgr.default.legacyMakeTypeface("", FontStyle.BOLD))

    fun drawScreen() {
        canvas.clear(SCREEN_BACKGROUND)
        drawHeader()
        PRODUCTS.forEachIndexed { index, product -> drawProduct(product, top = dpToPx(PRODUCTS_TOP + index * (PRODUCT_HEIGHT + PRODUCT_GAP))) }
        drawButtonAndGestureHandle()
    }

    private fun drawHeader() {
        canvas.drawString(s = "9:41", x = dpToPx(16), y = dpToPx(17), font = Font(boldTypeface, dpToPx(12)), paint = paint(TEXT_PRIMARY))
        canvas.drawRRect(RRect.makeXYWH(l = width - dpToPx(40), t = dpToPx(7), w = dpToPx(22), h = dpToPx(11), radius = dpToPx(3)), paint(TEXT_PRIMARY))
        canvas.drawString(s = "Sample App", x = dpToPx(16), y = dpToPx(62), font = Font(boldTypeface, dpToPx(22)), paint = paint(TEXT_PRIMARY))
        canvas.drawRRect(RRect.makeXYWH(l = dpToPx(16), t = dpToPx(80), w = width - dpToPx(32), h = dpToPx(40), radius = dpToPx(20)), paint(SEARCH_FIELD_COLOR))
        canvas.drawString(s = "Search products", x = dpToPx(36), y = dpToPx(105), font = Font(regularTypeface, dpToPx(14)), paint = paint(TEXT_SECONDARY))
    }

    private fun drawProduct(product: Product, top: Float) {
        canvas.drawRRect(RRect.makeXYWH(l = dpToPx(16), t = top, w = width - dpToPx(32), h = dpToPx(PRODUCT_HEIGHT), radius = dpToPx(12)), paint(CARD_COLOR))
        canvas.drawRRect(RRect.makeXYWH(l = dpToPx(28), t = top + dpToPx(12), w = dpToPx(60), h = dpToPx(60), radius = dpToPx(8)), paint(product.thumbnailColor))
        canvas.drawString(s = product.name, x = dpToPx(104), y = top + dpToPx(36), font = Font(boldTypeface, dpToPx(16)), paint = paint(TEXT_PRIMARY))
        canvas.drawString(s = product.price, x = dpToPx(104), y = top + dpToPx(60), font = Font(regularTypeface, dpToPx(14)), paint = paint(TEXT_SECONDARY))
    }

    private fun drawButtonAndGestureHandle() {
        val top = height - dpToPx(88)
        canvas.drawRRect(RRect.makeXYWH(l = dpToPx(16), t = top, w = width - dpToPx(32), h = dpToPx(48), radius = dpToPx(24)), paint(ACCENT))
        val label = "Add to cart"
        val font = Font(boldTypeface, dpToPx(16))
        canvas.drawString(s = label, x = (width - font.measureTextWidth(label)) / 2, y = top + dpToPx(30), font = font, paint = paint(ON_ACCENT))
        canvas.drawRect(Rect.makeXYWH(l = width / 2f - dpToPx(54), t = height - dpToPx(14), w = dpToPx(108), h = dpToPx(4)), paint(TEXT_SECONDARY))
    }

    /** [dp] of the 360-wide layout the app is designed at, in this screen's pixels. */
    private fun dpToPx(dp: Int): Float = dp * scale

    private fun paint(argb: Int) = Paint().apply {
        color = argb
        isAntiAlias = true
    }
}

private class Product(val name: String, val price: String, val thumbnailColor: Int)

private const val BASE_WIDTH = 360f

private const val PRODUCTS_TOP = 136

private const val PRODUCT_HEIGHT = 84

private const val PRODUCT_GAP = 12

private val PRODUCTS = listOf(
    Product(name = "Blue mug", price = "$12.50", thumbnailColor = 0xFF9DBDF6.toInt()),
    Product(name = "Notebook", price = "$4.00", thumbnailColor = 0xFFF6D49D.toInt()),
    Product(name = "Water bottle", price = "$18.00", thumbnailColor = 0xFF9DE0C8.toInt()),
    Product(name = "Desk lamp", price = "$32.00", thumbnailColor = 0xFFE6B3E0.toInt()),
)

private const val SCREEN_BACKGROUND = 0xFFF4F5F8.toInt()

private const val SEARCH_FIELD_COLOR = 0xFFE6E8EE.toInt()

private const val CARD_COLOR = 0xFFFFFFFF.toInt()

private const val TEXT_PRIMARY = 0xFF1D1F23.toInt()

private const val TEXT_SECONDARY = 0xFF6B7080.toInt()

private const val ACCENT = 0xFF2F6FE4.toInt()

private const val ON_ACCENT = 0xFFFFFFFF.toInt()
