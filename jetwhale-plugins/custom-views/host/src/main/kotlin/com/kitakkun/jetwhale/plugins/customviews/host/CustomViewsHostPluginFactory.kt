package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.Composable
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginContext
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginFactory
import com.kitakkun.jetwhale.host.sdk.JetWhaleHostPluginUi
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCapablePlugin
import com.kitakkun.jetwhale.host.sdk.JetWhaleMcpCommand
import com.kitakkun.jetwhale.host.sdk.JetWhaleMessagingHostPlugin
import com.kitakkun.jetwhale.plugins.customviews.protocol.ListTopics
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicEvent
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicReply
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicRequest
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicsChanged
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessageHandlers
import com.kitakkun.jetwhale.protocol.messaging.request
import com.kitakkun.jetwhale.protocol.messaging.trySend
import kotlinx.serialization.json.JsonElement
import kotlin.time.Clock

// Instantiated by the host via the fully-qualified name declared in plugin-manifest.json.
@Suppress("UNUSED")
class CustomViewsHostPluginFactory : JetWhaleHostPluginFactory {
    override fun createPlugin(context: JetWhaleHostPluginContext): JetWhaleHostPlugin = CustomViewsHostPlugin()
}

@OptIn(ExperimentalJetWhaleApi::class)
private class CustomViewsHostPlugin :
    JetWhaleMessagingHostPlugin(),
    JetWhaleHostPluginUi,
    JetWhaleMcpCapablePlugin,
    TopicClient {

    private val browser by lazy { CustomViewsBrowser(client = this, storage = storage, scope = pluginScope, clock = Clock.System) }

    override fun JetWhaleMessageHandlers.configure() {
        onEvent { event: TopicsChanged -> browser.adopt(event.catalog) }
        onEvent { event: TopicEvent -> browser.recordTopicEventAndRefreshViews(event) }
    }

    override suspend fun onPrepare() {
        browser.loadCatalog()
    }

    override fun onDispose() {
        browser.close()
    }

    override suspend fun listTopics(): TopicCatalog = messenger.request(ListTopics)

    override suspend fun request(topic: String, payload: JsonElement, confirmedDestructive: Boolean): TopicReply = messenger.request(TopicRequest(topic = topic, payload = payload, confirmedDestructive = confirmedDestructive))

    override fun sendEvent(topic: String, payload: JsonElement): Boolean = messenger.trySend(TopicEvent(topic = topic, payload = payload))

    @Composable
    override fun Content() {
        CustomViewsScreenRoot(browser)
    }

    override val mcpCommands: List<JetWhaleMcpCommand> by lazy {
        listOf(
            ListTopicsCommand(browser),
            ListComponentsCommand(browser),
            PutViewCommand(browser),
            GetViewCommand(browser),
            ListViewsCommand(browser),
            DeleteViewCommand(browser),
            PutComponentCommand(browser),
            DeleteComponentCommand(browser),
            SendMessageCommand(browser),
            ReadStateCommand(browser),
            ExportBundleCommand(browser),
            ImportBundleCommand(browser),
        )
    }
}
