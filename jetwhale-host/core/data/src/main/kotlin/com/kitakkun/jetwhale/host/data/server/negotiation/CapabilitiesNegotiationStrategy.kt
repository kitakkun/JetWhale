package com.kitakkun.jetwhale.host.data.server.negotiation

import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleAgentNegotiationRequest
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleHostNegotiationResponse
import dev.zacsweers.metro.Inject
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.receiveDeserialized
import io.ktor.server.websocket.sendSerialized
import io.ktor.util.logging.Logger

@Inject
class CapabilitiesNegotiationStrategy : NegotiationStrategy<CapabilitiesNegotiationResult> {
    context(logger: Logger)
    override suspend fun DefaultWebSocketServerSession.negotiate(): CapabilitiesNegotiationResult {
        val request = receiveDeserialized<JetWhaleAgentNegotiationRequest.Capabilities>()
        sendSerialized(
            JetWhaleHostNegotiationResponse.CapabilitiesResponse(
                capabilities = mapOf(), // The host offers nothing yet, but agents wait for this response before plugin negotiation.
            ),
        )
        return CapabilitiesNegotiationResult(appPlatform = request.capabilities[PLATFORM_CAPABILITY])
    }
}

/** The capability an agent names its app's platform in; any other capability is ignored. */
private const val PLATFORM_CAPABILITY = "platform"
