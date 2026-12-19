package com.kitakkun.jetwhale.plugins.mirror.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArgumentException
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult

@OptIn(ExperimentalJetWhaleApi::class)
internal class InputTextCommand(
    private val mirror: MirrorDevices,
) : JetWhaleMcpCommand() {
    override val name = "$TOOL_PREFIX.inputText"
    override val description = "Types text into whatever has focus on the device. Refused for a device that takes no input; $TOOL_PREFIX.listDevices says which and why."

    private val deviceId by stringOrNull(DEVICE_ID_DESCRIPTION)
    private val text by string("The text to type.")

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult = markingAiOperationOn(MirrorUiTarget.TextInput) {
        val device = deviceOperation { mirror.resolve(arguments[deviceId]?.let(::MirrorDeviceId)) }
        device.controller.capabilities.inputRefusal?.let { throw JetWhaleMcpArgumentException(it) }
        deviceOperation { device.controller.inputText(arguments[text]) }
        okResult()
    }
}
