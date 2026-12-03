package com.kitakkun.jetwhale.host.data.server.negotiation

import com.kitakkun.jetwhale.host.data.server.KtorWebSocketServer
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleAgentNegotiationRequest
import com.kitakkun.jetwhale.protocol.negotiation.JetWhaleHostNegotiationResponse
import com.kitakkun.jetwhale.protocol.serialization.JetWhaleJson
import dev.mokkery.mock
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.util.logging.Logger
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals

class CapabilitiesNegotiationStrategyTest {
    @Test
    fun `the agent's platform is read from its capabilities, and a capability the host does not know is ignored`() = runBlocking {
        val negotiationStrategy = CapabilitiesOnlyNegotiationStrategy()
        val server = KtorWebSocketServer(json = JetWhaleJson, negotiationStrategy = negotiationStrategy, sslCertificateManager = mock())
        val port = ServerSocket(0).use(ServerSocket::getLocalPort)
        val client = HttpClient(CIO) { install(WebSockets) }
        server.start(host = "localhost", port = port, wssPort = null)
        try {
            val request = JetWhaleAgentNegotiationRequest.Capabilities(capabilities = mapOf("platform" to "ios", "screen" to "large"))
            val responses = mutableListOf<JetWhaleHostNegotiationResponse.CapabilitiesResponse>()
            client.webSocket(host = "localhost", port = port, path = "/") {
                send(Frame.Text(JetWhaleJson.encodeToString(JetWhaleAgentNegotiationRequest.Capabilities.serializer(), request)))
                responses += JetWhaleJson.decodeFromString(JetWhaleHostNegotiationResponse.CapabilitiesResponse.serializer(), (incoming.receive() as Frame.Text).readText())
            }

            assertEquals(CapabilitiesNegotiationResult(appPlatform = "ios"), withTimeout(NEGOTIATION_TIMEOUT_MILLIS) { negotiationStrategy.results.receive() })
            assertEquals(listOf(emptyMap()), responses.map(JetWhaleHostNegotiationResponse.CapabilitiesResponse::capabilities))
        } finally {
            client.close()
            server.stop()
        }
    }

    /** Runs only the capabilities step, then ends the session. */
    private class CapabilitiesOnlyNegotiationStrategy : ServerSessionNegotiationStrategy {
        val results = Channel<CapabilitiesNegotiationResult>(Channel.UNLIMITED)

        context(logger: Logger)
        override suspend fun DefaultWebSocketServerSession.negotiate(): ServerSessionNegotiationResult {
            results.send(with(CapabilitiesNegotiationStrategy()) { negotiate() })
            return ServerSessionNegotiationResult.Failure(IllegalStateException("only capabilities are negotiated here"))
        }
    }
}

private const val NEGOTIATION_TIMEOUT_MILLIS = 10_000L
