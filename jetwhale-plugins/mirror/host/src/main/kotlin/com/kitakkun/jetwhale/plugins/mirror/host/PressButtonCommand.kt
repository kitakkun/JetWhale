package com.kitakkun.jetwhale.plugins.mirror.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult

@OptIn(ExperimentalJetWhaleApi::class)
internal class PressButtonCommand(
    private val mirror: MirrorDevices,
) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.pressButton"
    override val description =
        "Presses a hardware button. Which buttons a device has differs by device; pass one from the buttons field $TOOL_PREFIX.listDevices reports for it. A button the device lacks is refused. " +
            "On an Android XR emulator, Home hides every app, as the launcher's own Home button does, and AllApps opens the launcher, or closes it when it is open."

    private val deviceId by stringOrNull(DEVICE_ID_DESCRIPTION)
    private val button by enum("The button to press.", DeviceButton.entries)

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult {
        val deviceButton = arguments[button]
        return markingAiOperationOn(MirrorUiTarget.HardwareButton(deviceButton)) {
            val device = deviceOperation { mirror.resolve(arguments[deviceId]?.let(::MirrorDeviceId)) }
            deviceOperation { device.controller.pressButton(deviceButton) }
            okResult()
        }
    }
}
