package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorType
import org.jetbrains.skiko.MainUIDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MirrorVideoTest {
    @Test
    fun `a look around that comes back to where it started turns the view back to nothing and does not tap`() = runComposeUiTest {
        val surface = MirrorSurface().apply {
            switchTo(MirrorDeviceId("xr"))
            startStream().writeFrame(width = FRAME_WIDTH, height = FRAME_HEIGHT, colorType = ColorType.BGRA_8888) { true }
        }
        val actions = GestureRecordingActions()
        setContent {
            MirrorVideo(surface, deviceId = MirrorDeviceId("xr"), interactive = true, actions = actions, lookingAround = true, modifier = Modifier.size(SCENE_WIDTH.dp, SCENE_HEIGHT.dp).testTag(VIDEO_TAG))
        }

        onNodeWithTag(VIDEO_TAG).performTouchInput {
            down(center)
            moveBy(Offset(60f, 0f))
            moveBy(Offset(-60f, 0f))
            up()
        }

        val dragParts = actions.dragParts
        assertTrue(dragParts.size > 1)
        assertEquals(Offset.Zero, dragParts.first().first)
        assertTrue(dragParts.zipWithNext().all { (part, next) -> part.second == next.first }, dragParts.toString())
        assertEquals(Offset.Zero, dragParts.last().second)
        assertEquals(emptyList(), actions.gestures)
        surface.close()
    }

    @Test
    fun `turning the wheel away goes forward and toward the user goes back, only while looking around`() = runComposeUiTest {
        val actions = GestureRecordingActions()
        var lookingAround by mutableStateOf(true)
        setLiveVideoContent(actions, lookingAround = { lookingAround })

        onNodeWithTag(VIDEO_TAG).performMouseInput {
            scroll(-2f)
            scroll(1f)
        }
        lookingAround = false
        waitForIdle()
        onNodeWithTag(VIDEO_TAG).performMouseInput { scroll(1f) }

        assertEquals(listOf(0.2, -0.1), actions.movedForwardMeters)
    }

    @Test
    fun `a press held still long-presses for as long, at least as long as a device needs, and does not tap`() = runComposeUiTest {
        val actions = GestureRecordingActions()
        setLiveVideoContent(actions)

        listOf(600L, 3_000L).forEach { heldMillis ->
            onNodeWithTag(VIDEO_TAG).performTouchInput {
                down(center)
                advanceEventTime(heldMillis)
                up()
            }
        }

        assertEquals(listOf("long press 800", "long press 3000"), actions.gestures)
    }

    @Test
    fun `a drag swipes in the time it took, but keeps the user waiting for no more than a second`() = runComposeUiTest {
        val actions = GestureRecordingActions()
        setLiveVideoContent(actions)

        listOf(16L, 400L, 5_000L).forEach { dragMillis ->
            onNodeWithTag(VIDEO_TAG).performTouchInput {
                down(center)
                moveBy(Offset(60f, 0f), delayMillis = dragMillis)
                advanceEventTime(0)
                up()
            }
        }

        assertEquals(listOf("swipe 50", "swipe 400", "swipe 1000"), actions.gestures)
    }

    @Test
    fun `a drag that comes back to where it started sends nothing, however long it took`() = runComposeUiTest {
        val actions = GestureRecordingActions()
        setLiveVideoContent(actions)

        listOf(50L, 600L).forEach { dragMillis ->
            onNodeWithTag(VIDEO_TAG).performTouchInput {
                down(center)
                moveBy(Offset(60f, 0f), delayMillis = dragMillis)
                moveBy(Offset(-60f, 0f), delayMillis = dragMillis)
                up()
            }
        }

        assertEquals(emptyList(), actions.gestures)
    }

    @Test
    fun `a new frame redraws the video and nothing around it`() = runBlocking(MainUIDispatcher) {
        VideoScene().use { video ->
            repeat(FRAMES) { frame -> video.show(colorOf(frame)) }

            assertEquals(0, video.siblingDrawsSinceFirstRender)
        }
    }

    @Test
    fun `every render shows the newest frame`() = runBlocking(MainUIDispatcher) {
        VideoScene().use { video ->
            val sent = List(FRAMES, ::colorOf)

            assertEquals(sent, sent.map(video::show))
        }
    }
}

/** Shows a live [MirrorVideo] tagged [VIDEO_TAG], whose gestures go to [actions]. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.setLiveVideoContent(actions: MirrorActions, lookingAround: () -> Boolean = { false }) {
    val surface = MirrorSurface().apply {
        switchTo(MirrorDeviceId("pixel"))
        startStream().writeFrame(width = FRAME_WIDTH, height = FRAME_HEIGHT, colorType = ColorType.BGRA_8888) { true }
    }
    setContent {
        DisposableEffect(Unit) { onDispose(surface::close) }
        MirrorVideo(surface, deviceId = MirrorDeviceId("pixel"), interactive = true, actions = actions, lookingAround = lookingAround(), modifier = Modifier.size(SCENE_WIDTH.dp, SCENE_HEIGHT.dp).testTag(VIDEO_TAG))
    }
}

/** Records the gestures the video sends the device, with how long each lasts, the parts of its look-around drags, and how far its wheel goes. */
private class GestureRecordingActions : MirrorActions by NoMirrorActions {
    val gestures = mutableListOf<String>()
    val dragParts = mutableListOf<Pair<Offset, Offset>>()
    val movedForwardMeters = mutableListOf<Double>()

    override fun tap(x: Int, y: Int) {
        gestures += "tap"
    }

    override fun longPress(x: Int, y: Int, durationMillis: Int) {
        gestures += "long press $durationMillis"
    }

    override fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) {
        gestures += "swipe $durationMillis"
    }

    override fun turnXrViewWithDrag(dragFromInScreenWidths: Offset, dragToInScreenWidths: Offset) {
        dragParts += dragFromInScreenWidths to dragToInScreenWidths
    }

    override fun moveXrViewForward(meters: Double) {
        movedForwardMeters += meters
    }
}

/**
 * [MirrorVideo] under a sibling that counts its draws, inside a clip, which gives the content a
 * layer of its own as the plugin's surface does in the host.
 */
@OptIn(ExperimentalComposeUiApi::class)
private class VideoScene : AutoCloseable {
    private val surface = MirrorSurface()
    private var siblingDraws = 0
    private val scene = ImageComposeScene(width = SCENE_WIDTH, height = SCENE_HEIGHT, density = Density(1f)) {
        Box(Modifier.fillMaxSize().clip(RectangleShape)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(SIBLING_HEIGHT.dp).drawBehind { siblingDraws++ })
                MirrorVideo(surface, deviceId = MirrorDeviceId("pixel"), interactive = false, actions = NoMirrorActions, lookingAround = false, modifier = Modifier.fillMaxSize())
            }
        }
    }
    private val frames = surface.run {
        switchTo(MirrorDeviceId("pixel"))
        startStream()
    }
    private var renders = 0L
    private val siblingDrawsAtFirstRender = render().let { siblingDraws }

    val siblingDrawsSinceFirstRender: Int get() = siblingDraws - siblingDrawsAtFirstRender

    /** Sends a frame of [color] and renders; returns the color the video shows. */
    fun show(color: Int): Int {
        frames.writeFrame(width = FRAME_WIDTH, height = FRAME_HEIGHT, colorType = ColorType.BGRA_8888) {
            it.erase(color)
            true
        }
        Snapshot.sendApplyNotifications()
        return render()
    }

    private fun render(): Int = scene.render(renders++ * FRAME_NANOS).use { image ->
        Bitmap.makeFromImage(image).use { it.getColor(SCENE_WIDTH / 2, SIBLING_HEIGHT + (SCENE_HEIGHT - SIBLING_HEIGHT) / 2) }
    }

    override fun close() {
        scene.close()
        surface.close()
    }
}

private fun colorOf(frame: Int): Int = (0xFF000000 or (frame + 1L) * 0x030201).toInt()

private const val SCENE_WIDTH = 200
private const val SCENE_HEIGHT = 440
private const val SIBLING_HEIGHT = 40
private const val FRAME_WIDTH = 100
private const val FRAME_HEIGHT = 200
private const val FRAMES = 20
private const val FRAME_NANOS = 16_000_000L

private const val VIDEO_TAG = "video"
