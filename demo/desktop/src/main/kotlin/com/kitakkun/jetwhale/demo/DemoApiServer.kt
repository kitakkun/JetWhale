package com.kitakkun.jetwhale.demo

import io.ktor.http.ContentType
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.net.BindException

/**
 * A tiny self-contained API the demo client calls. Running it locally keeps this OSS demo from
 * depending on (or hammering) a public endpoint, and gives the Network Inspector real traffic.
 *
 * A port that is already taken only costs the demo this API: the rest of the demo still runs.
 */
fun startDemoApiServer(port: Int = 8080) {
    try {
        createDemoApiServer(port).start(wait = false)
    } catch (e: BindException) {
        System.err.println("Demo API server: port $port is taken (${e.message}); the demo runs without it.")
    }
}

private fun createDemoApiServer(port: Int) = embeddedServer(Netty, port = port, host = "127.0.0.1") {
    routing {
        get("/api/todos/{id}") {
            val id = call.parameters["id"] ?: "0"
            call.respondText(
                """{"id":$id,"title":"Sample todo $id","completed":false}""",
                ContentType.Application.Json,
            )
        }
        post("/api/todos") {
            val received = call.receiveText()
            call.respondText(
                """{"id":99,"created":true,"echo":$received}""",
                ContentType.Application.Json,
            )
        }
    }
}
