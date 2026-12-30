package com.kitakkun.jetwhale.plugins.mirror.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import kotlinx.coroutines.delay

/** Farther than any look around a scene needs; a larger move is more likely a unit mistake. */
private const val MAX_MOVE_CENTIMETERS = 500

@OptIn(ExperimentalJetWhaleApi::class)
internal class MoveXrViewCommand(
    private val mirror: MirrorDevices,
) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.moveXrView"
    override val description =
        "Moves an Android XR emulator's view from where it is now, as walking or leaning does; the screen, screenshots and taps follow it. Use it to go closer to an app that looks too small to tap, or to see a 3D object from another side, and " +
            "$TOOL_PREFIX.recenterXrView to go back. Only an Android XR emulator has such a view: kind \"XR emulator\" in $TOOL_PREFIX.listDevices."

    private val deviceId by stringOrNull(DEVICE_ID_DESCRIPTION)
    private val forwardCentimeters by intOrNull(descriptionOf("forward", opposite = "back"))
    private val rightCentimeters by intOrNull(descriptionOf("right", opposite = "left"))
    private val upCentimeters by intOrNull(descriptionOf("up", opposite = "down"))

    override suspend fun execute(arguments: JetWhaleMcpArguments): String {
        val forward = arguments[forwardCentimeters] ?: 0
        val right = arguments[rightCentimeters] ?: 0
        val up = arguments[upCentimeters] ?: 0
        mapOf("forwardCentimeters" to forward, "rightCentimeters" to right, "upCentimeters" to up).forEach { (name, centimeters) ->
            if (centimeters !in -MAX_MOVE_CENTIMETERS..MAX_MOVE_CENTIMETERS) throw JetWhaleMcpArgumentException("$name must be from -$MAX_MOVE_CENTIMETERS to $MAX_MOVE_CENTIMETERS (got $centimeters)")
        }
        return markingAiOperationOn(MirrorUiTarget.XrLookAroundButton) {
            val xrViewController = requireXrViewController(deviceOperation { mirror.resolve(arguments[deviceId]?.let(::MirrorDeviceId)) })
            deviceOperation { xrViewController.moveView(rightMeters = right / 100.0, upMeters = up / 100.0, forwardMeters = forward / 100.0) }
            delay(XR_VIEW_SETTLE_TIME)
            okJson()
        }
    }

    private fun descriptionOf(direction: String, opposite: String) = "Centimeters to move $direction, from -$MAX_MOVE_CENTIMETERS to $MAX_MOVE_CENTIMETERS; negative moves $opposite. Defaults to 0."
}
