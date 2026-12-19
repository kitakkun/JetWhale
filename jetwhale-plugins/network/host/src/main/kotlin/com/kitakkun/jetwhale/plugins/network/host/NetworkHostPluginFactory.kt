package com.kitakkun.jetwhale.plugins.network.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidence
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceProvider
import com.kitakkun.jetwhale.host.sdk.JetWhaleEvidenceRequest
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginFactory
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginUi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCapablePlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMessagingHostPlugin
import com.kitakkun.jetwhale.host.sdk.LocalIsMcpCapture
import com.kitakkun.jetwhale.host.ui.JwEmptyState
import com.kitakkun.jetwhale.plugins.network.protocol.GetMockConfig
import com.kitakkun.jetwhale.plugins.network.protocol.GetRedactionConfig
import com.kitakkun.jetwhale.plugins.network.protocol.MockRule
import com.kitakkun.jetwhale.plugins.network.protocol.RedactionRule
import com.kitakkun.jetwhale.plugins.network.protocol.RequestFailed
import com.kitakkun.jetwhale.plugins.network.protocol.RequestSent
import com.kitakkun.jetwhale.plugins.network.protocol.ResponseReceived
import com.kitakkun.jetwhale.plugins.network.protocol.SetMockRules
import com.kitakkun.jetwhale.plugins.network.protocol.SetMockingEnabled
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessageHandlers
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import com.kitakkun.jetwhale.protocol.messaging.request
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlin.time.Duration.Companion.seconds

// Instantiated by the host via the fully-qualified name declared in plugin-manifest.json.
@Suppress("UNUSED")
class NetworkHostPluginFactory : JetWhaleHostPluginFactory {
    override fun createPlugin(): JetWhaleHostPlugin = NetworkHostPlugin()
}

private const val MAX_RETAINED_TRANSACTIONS = 500

private val MCP_REDACTION_RULES_RETRY_INTERVAL = 2.seconds

@OptIn(ExperimentalJetWhaleApi::class)
private class NetworkHostPlugin :
    JetWhaleMessagingHostPlugin(),
    JetWhaleHostPluginUi,
    JetWhaleMcpCapablePlugin,
    JetWhaleEvidenceProvider {

    private val transactions: SnapshotStateList<HttpTransaction> = mutableStateListOf()
    private val mockRules: SnapshotStateList<MockRule> = mutableStateListOf()
    private var mockingEnabled by mutableStateOf(true)

    /** Null until the agent has answered GetRedactionConfig: until then MCP sees no transaction. */
    private var mcpRedactionRules: List<RedactionRule>? by mutableStateOf(null)

    override fun JetWhaleMessageHandlers.configure() {
        onEvent { event: RequestSent ->
            transactions.add(HttpTransaction(request = event.request))
            while (transactions.size > MAX_RETAINED_TRANSACTIONS) transactions.removeAt(0)
        }
        onEvent { event: ResponseReceived ->
            updateTransaction(event.response.txId) { it.copy(response = event.response) }
        }
        onEvent { event: RequestFailed ->
            updateTransaction(event.failure.txId) { it.copy(failure = event.failure) }
        }
    }

    override suspend fun onPrepare() {
        mcpRedactionRules = requestMcpRedactionRules()
        if (mcpRedactionRules == null) {
            // onPrepare is cancelled at the prepare timeout and holds inbound events until it
            // returns, so the retry runs on pluginScope.
            pluginScope.launch {
                while (mcpRedactionRules == null) {
                    delay(MCP_REDACTION_RULES_RETRY_INTERVAL)
                    mcpRedactionRules = requestMcpRedactionRules()
                }
            }
        }
        val config = messenger.request(GetMockConfig)
        mockingEnabled = config.enabled
        mockRules.apply {
            clear()
            addAll(config.rules)
        }
    }

    /**
     * The agent's MCP_ONLY rules, or null when it did not answer. A failed request never stands for
     * "no rules": an agent that has not activated the plugin yet fails it too.
     */
    private suspend fun requestMcpRedactionRules(): List<RedactionRule>? = try {
        messenger.request(GetRedactionConfig).mcpOnlyRules
    } catch (_: JetWhaleMessagingException) {
        null
    }

    /**
     * The requests the app started in the time window, with headers and bodies, redacted by the agent's
     * MCP rules. Nothing is given until those rules are known, as for the MCP tools.
     */
    override suspend fun provideEvidence(request: JetWhaleEvidenceRequest): List<JetWhaleEvidence> {
        val redactionRules = mcpRedactionRules ?: return emptyList()
        val transactionsInTimeWindow = transactions.toList().filter { it.request.timestampMs in request.fromEpochMillis..request.toEpochMillis }
        if (transactionsInTimeWindow.isEmpty()) return emptyList()
        return listOf(
            JetWhaleEvidence.Json(
                kind = "http-transactions",
                title = "HTTP traffic",
                description = "The HTTP requests the app started during the step, oldest first, with their responses or failures.",
                json = JsonArray(transactionsInTimeWindow.map { redactionRules.redact(it).toDetailJson() }),
            ),
        )
    }

    private inline fun updateTransaction(txId: String, transform: (HttpTransaction) -> HttpTransaction) {
        val index = transactions.indexOfFirst { it.request.txId == txId }
        if (index >= 0) transactions[index] = transform(transactions[index])
    }

    @Composable
    override fun Content() {
        val isMcpCapture = LocalIsMcpCapture.current
        val redactionRules = mcpRedactionRules
        if (isMcpCapture && redactionRules == null) {
            JwEmptyState(
                title = "Network traffic is hidden from MCP",
                description = "The app's MCP-only redaction rules have not been read yet.",
            )
        } else {
            NetworkInspectorScreenRoot(
                transactions = if (isMcpCapture && redactionRules != null) transactions.map(redactionRules::redact) else transactions,
                mockRules = mockRules,
                mockingEnabled = mockingEnabled,
                onClearTransactions = transactions::clear,
                onToggleMocking = { enabled ->
                    pluginScope.launch { syncMockingEnabled(enabled) }
                },
                onMockRulesChanged = { rules ->
                    pluginScope.launch { syncMockRules(rules) }
                },
            )
        }
    }

    private suspend fun syncMockRules(newRules: List<MockRule>): JetWhaleMessagingException? {
        try {
            messenger.request(SetMockRules(newRules))
        } catch (e: JetWhaleMessagingException) {
            return e
        }
        mockRules.apply {
            clear()
            addAll(newRules)
        }
        return null
    }

    private suspend fun syncMockingEnabled(enabled: Boolean): JetWhaleMessagingException? {
        try {
            messenger.request(SetMockingEnabled(enabled))
        } catch (e: JetWhaleMessagingException) {
            return e
        }
        mockingEnabled = enabled
        return null
    }

    override val mcpCommands: List<JetWhaleMcpCommand> = listOf(
        ListTransactionsCommand(transactions = transactions::toList, mcpRedactionRules = { mcpRedactionRules }),
        GetTransactionCommand(transactions = transactions::toList, mcpRedactionRules = { mcpRedactionRules }),
        ClearTransactionsCommand(
            clearTransactions = {
                val cleared = transactions.size
                transactions.clear()
                cleared
            },
        ),
        GetMockConfigCommand(mockingEnabled = { mockingEnabled }, mockRules = mockRules::toList),
        SetMockingEnabledCommand(syncMockingEnabled = ::syncMockingEnabled),
        AddMockRuleCommand(mockRules = mockRules::toList, syncMockRules = ::syncMockRules),
        RemoveMockRuleCommand(mockRules = mockRules::toList, syncMockRules = ::syncMockRules),
        SetMockRulesCommand(syncMockRules = ::syncMockRules),
    )
}
