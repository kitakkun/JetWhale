package com.kitakkun.jetwhale.plugins.example.host

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpArguments
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpTextCommand
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement

@OptIn(ExperimentalJetWhaleApi::class)
internal class GetEventLogsCommand(
    private val eventLogs: List<String>,
) : JetWhaleMcpTextCommand() {
    override val name = "com.kitakkun.jetwhale.example.getEventLogs"
    override val description = "Returns the list of event log entries accumulated by the Example plugin."

    private val limit by intOrNull("Maximum number of log entries to return. Returns all entries if omitted.")

    override suspend fun executeText(arguments: JetWhaleMcpArguments): String {
        val limit = arguments[this.limit]
        return markingAiOperationOn(ExampleUiTarget.EventLog) {
            val logs = if (limit != null) eventLogs.takeLast(limit) else eventLogs.toList()
            Json.encodeToJsonElement(logs).toString()
        }
    }
}
