package com.kitakkun.jetwhale.plugins.example.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpResult
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(ExperimentalJetWhaleApi::class)
internal class SendPingCommand(
    private val requestPing: suspend () -> Unit,
) : JetWhaleMcpCommand() {
    override val name = "com.kitakkun.jetwhale.example.sendPing"
    override val description = "Sends a Ping request to the debuggee and reports whether a Pong reply came back."

    override suspend fun execute(arguments: JetWhaleMcpArguments): JetWhaleMcpResult = markingAiOperationOn(ExampleUiTarget.SendPingButton) {
        try {
            requestPing()
            JetWhaleMcpResult.json(buildJsonObject { put("pongReceived", true) })
        } catch (e: JetWhaleMessagingException) {
            JetWhaleMcpResult.error("the debuggee did not answer Ping: ${e.message}")
        }
    }
}
