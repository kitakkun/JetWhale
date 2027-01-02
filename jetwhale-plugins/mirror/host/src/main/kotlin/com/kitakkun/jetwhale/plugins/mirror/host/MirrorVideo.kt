package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.awt.Cursor

/**
 * The device's screen, fitted to the space it is given. Only this element redraws for a new frame:
 * it reads [MirrorSurface.frameCounter] in its draw phase, so a frame costs a draw and never a
 * recomposition of what surrounds it. When [interactive], [actions] taps the device for a click on a
 * live frame, presses it for as long as a press held still, and swipes it in the time a drag took;
 * while [lookingAround], a drag turns the XR view instead, as it moves, and the mouse wheel moves it
 * forward and back.
 */
@Composable
internal fun MirrorVideo(
    surface: MirrorSurface,
    deviceId: MirrorDeviceId,
    interactive: Boolean,
    actions: MirrorActions,
    lookingAround: Boolean,
    modifier: Modifier = Modifier,
) {
    val drawn = remember { DrawnFrame() }
    val live = surface.deviceId == deviceId && !surface.showingKeptFrame
    val currentLookingAround by rememberUpdatedState(lookingAround)
    val input = if (interactive && live) {
        Modifier
            .pointerInput(actions) {
                awaitEachGesture {
                    followGesture(awaitFirstDown(), drawn, surface, actions, currentLookingAround)
                }
            }
            .pointerInput(actions) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        // Turning the wheel away from the user scrolls up, which is negative, and goes forward.
                        if (event.type == PointerEventType.Scroll && currentLookingAround) actions.moveXrViewForward(-event.changes.first().scrollDelta.y * METERS_PER_WHEEL_STEP)
                    }
                }
            }
            .then(if (lookingAround) Modifier.pointerHoverIcon(LOOK_AROUND_POINTER_ICON) else Modifier)
    } else {
        Modifier
    }
    // Its own layer, so a new frame re-records only the video: Compose re-records the whole
    // nearest layer when state read in a draw changes.
    Canvas(modifier.then(input).onSizeChanged { surface.viewSize = it }.graphicsLayer()) {
        surface.frameCounter
        val started = System.nanoTime()
        // Until the surface has switched to the selected device, the previous one's stream is still
        // shutting down: its frames must not appear under this device's name.
        val drawFrame: ((Bitmap) -> Unit) -> Unit = if (surface.deviceId == deviceId) surface::drawFrame else { draw -> surface.drawKeptFrame(deviceId, draw) }
        drawFrame { bitmap ->
            val fitted = FittedFrame(bitmap.width, bitmap.height, size.width, size.height)
            drawn.fitted = fitted
            drawn.frameSize = IntSize(bitmap.width, bitmap.height)
            val bounds = fitted.bounds
            Image.makeFromBitmap(bitmap).use { image ->
                drawIntoCanvas { canvas ->
                    canvas.skiaCanvas.drawImageRect(
                        image,
                        Rect.makeWH(bitmap.width.toFloat(), bitmap.height.toFloat()),
                        Rect.makeLTRB(l = bounds.left, t = bounds.top, r = bounds.right, b = bounds.bottom),
                        // Shrinking a phone screen by half or more with plain bilinear sampling skips
                        // source pixels and leaves text jagged; mipmaps average them. Enlarging has
                        // nothing to average, so bilinear does there.
                        if (bounds.width < bitmap.width) SHRINKING else SamplingMode.LINEAR,
                        null,
                        true,
                    )
                }
            }
            surface.recordDraw(System.nanoTime() - started)
        }
    }
}

/**
 * Follows the press that went [down] on a live frame to its release: a click taps, a press held still
 * long-presses, and a drag swipes once it ends, or, while [lookingAround], turns the XR view as it moves.
 */
private suspend fun AwaitPointerEventScope.followGesture(down: PointerInputChange, drawn: DrawnFrame, surface: MirrorSurface, actions: MirrorActions, lookingAround: Boolean) {
    val fitted = drawn.fitted ?: return
    val device = surface.deviceSize ?: drawn.frameSize
    val start = fitted.toDevicePixel(down.position, device) ?: return
    val release = (if (lookingAround) lookAroundUntilRelease(down, fitted.bounds.width, actions) else awaitRelease(down)) ?: return
    val pressedMillis = release.uptimeMillis - down.uptimeMillis
    when {
        isOutOfTouchSlop(release, down) -> {
            val end = fitted.toDevicePixel(release.position, device) ?: start
            actions.swipe(fromX = start.x, fromY = start.y, toX = end.x, toY = end.y, durationMillis = pressedMillis.coerceIn(SWIPE_MILLIS).toInt())
        }

        pressedMillis >= viewConfiguration.longPressTimeoutMillis -> actions.longPress(x = start.x, y = start.y, durationMillis = pressedMillis.coerceIn(LONG_PRESS_MILLIS).toInt())

        else -> actions.tap(start.x, start.y)
    }
}

/**
 * Waits for the press that went [down] to end, and returns the pointer's last change, or null when it
 * was dragged and came back to where it started, which is no gesture to send.
 */
private suspend fun AwaitPointerEventScope.awaitRelease(down: PointerInputChange): PointerInputChange? {
    var last = down
    var dragged = false
    do {
        val event = awaitPointerEvent()
        event.changes.firstOrNull()?.let { last = it }
        dragged = dragged || isOutOfTouchSlop(last, down)
    } while (event.changes.any(PointerInputChange::pressed))
    return last.takeIf { !dragged || isOutOfTouchSlop(it, down) }
}

private fun AwaitPointerEventScope.isOutOfTouchSlop(change: PointerInputChange, down: PointerInputChange): Boolean = (change.position - down.position).getDistance() >= viewConfiguration.touchSlop

/**
 * Turns the XR view with each move of the press that went [down], once it has left the touch slop, from
 * where it moved from to where it moved to, measured from [down] in widths of the [frameWidth], until
 * it ends; returns the pointer's last change, or null when it turned the view.
 */
private suspend fun AwaitPointerEventScope.lookAroundUntilRelease(down: PointerInputChange, frameWidth: Float, actions: MirrorActions): PointerInputChange? {
    var last = down
    var turnedTo: Offset? = null
    do {
        val event = awaitPointerEvent()
        event.changes.firstOrNull()?.let { last = it }
        val from = turnedTo ?: down.position.takeIf { isOutOfTouchSlop(last, down) }
        if (from != null && last.position != from) {
            actions.turnXrViewWithDrag(dragFromInScreenWidths = (from - down.position) / frameWidth, dragToInScreenWidths = (last.position - down.position) / frameWidth)
            turnedTo = last.position
        }
    } while (event.changes.any(PointerInputChange::pressed))
    return last.takeIf { turnedTo == null }
}

private class DrawnFrame {
    var fitted: FittedFrame? = null
    var frameSize: IntSize = IntSize.Zero
}

private val SHRINKING = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

/**
 * How long a drag's swipe may take: at least a few display frames, so the device sees it move, and at
 * most a second, since it starts only once the drag has ended and the user waits for it.
 */
private val SWIPE_MILLIS = 50L..1_000L

/**
 * How long a held press may last on the device: at least long enough for any device to take it as a
 * long press, which Android and iOS do after about half a second.
 */
private val LONG_PRESS_MILLIS = 800L..10_000L

/** Small enough to stop where a panel reads well; the steps of a wheel turned fast add up. */
private const val METERS_PER_WHEEL_STEP = 0.1

private val LOOK_AROUND_POINTER_ICON = PointerIcon(Cursor(Cursor.MOVE_CURSOR))
