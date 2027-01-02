package com.kitakkun.jetwhale.plugins.mirror.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand

/** Longer than Android and iOS wait before they take a press as a long one, about half a second. */
private const val DEFAULT_LONG_PRESS_MILLIS = 800

/** Longer than any press a test needs; a larger value is more likely a unit mistake. */
private const val MAX_LONG_PRESS_MILLIS = 10_000

@OptIn(ExperimentalJetWhaleApi::class)
internal class LongPressCommand(
    private val mirror: MirrorDevices,
) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.longPress"
    override val description =
        "Presses the device screen at a point in the pixels of $TOOL_PREFIX.captureScreenshot and holds still before letting go, which opens a context menu or picks an item up. On an Android XR emulator the hand holds its pinch at that point. " +
            "Refused for a device that takes no input; $TOOL_PREFIX.listDevices says which and why."

    private val deviceId by stringOrNull(DEVICE_ID_DESCRIPTION)
    private val x by int("Horizontal position in screenshot pixels.")
    private val y by int("Vertical position in screenshot pixels.")
    private val durationMillis by intOrNull("How long to hold, from 1 to $MAX_LONG_PRESS_MILLIS ms. Defaults to $DEFAULT_LONG_PRESS_MILLIS ms.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val duration = arguments[durationMillis] ?: DEFAULT_LONG_PRESS_MILLIS
        if (duration !in 1..MAX_LONG_PRESS_MILLIS) throw JetWhaleMcpArgumentException("durationMillis must be from 1 to $MAX_LONG_PRESS_MILLIS (got $duration)")
        val x = arguments[x]
        val y = arguments[y]
        return markingAiOperationOn(MirrorUiTarget.LiveView) {
            val device = mirror.resolveDeviceToPressAt(arguments[deviceId], x, y)
            deviceOperation { device.controller.longPress(x = x, y = y, durationMillis = duration) }
            okJson()
        }
    }
}
