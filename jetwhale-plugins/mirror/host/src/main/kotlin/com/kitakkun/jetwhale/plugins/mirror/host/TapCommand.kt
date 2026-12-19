package com.kitakkun.jetwhale.plugins.mirror.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult

@OptIn(ExperimentalJetWhaleApi::class)
internal class TapCommand(
    private val mirror: MirrorDevices,
) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.tap"
    override val description =
        "Taps the device screen at a point in the pixels of $TOOL_PREFIX.captureScreenshot. On an Android XR emulator the hand points at that point and pinches, which clicks what the view shows there; " +
            "$TOOL_PREFIX.turnXrView brings something off to the side into view first. Refused for a device that takes no input; $TOOL_PREFIX.listDevices says which and why."

    private val deviceId by stringOrNull(DEVICE_ID_DESCRIPTION)
    private val x by int("Horizontal position in screenshot pixels.")
    private val y by int("Vertical position in screenshot pixels.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val x = arguments[x]
        val y = arguments[y]
        if (x < 0 || y < 0) throw JetWhaleMcpArgumentException("coordinates must not be negative (got x=$x, y=$y)")
        return markingAiOperationOn(MirrorUiTarget.LiveView) {
            val device = deviceOperation { mirror.resolve(arguments[deviceId]?.let(::MirrorDeviceId)) }
            device.controller.capabilities.inputRefusal?.let { throw JetWhaleMcpArgumentException(it) }
            val screen = deviceOperation(device.controller::screenSize)
            if (x >= screen.width || y >= screen.height) {
                throw JetWhaleMcpArgumentException("the tap is off the ${screen.width}x${screen.height} screen (got x=$x, y=$y)")
            }
            deviceOperation { device.controller.tap(x, y) }
            okResult()
        }
    }
}
