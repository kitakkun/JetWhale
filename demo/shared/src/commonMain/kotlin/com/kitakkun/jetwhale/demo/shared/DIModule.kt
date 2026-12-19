package com.kitakkun.jetwhale.demo.shared

import androidx.navigation3.runtime.NavKey
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.plugins.actions.agent.JetWhaleDebugActionsAgentPlugin
import com.kitakkun.jetwhale.plugins.customviews.agent.JetWhaleCustomViewsAgentPlugin
import com.kitakkun.jetwhale.plugins.example.agent.ExampleAgentPlugin
import com.kitakkun.jetwhale.plugins.nav3.agent.JetWhaleNav3AgentPlugin
import com.kitakkun.jetwhale.plugins.nav3.agent.Nav3KeyCodec
import com.kitakkun.jetwhale.plugins.network.agent.JetWhaleNetworkAgentPlugin
import com.kitakkun.jetwhale.plugins.network.agent.ktor.ktorClientPlugin
import com.kitakkun.jetwhale.plugins.semantics.agent.JetWhaleSemanticsAgentPlugin
import com.kitakkun.jetwhale.plugins.soil.agent.JetWhaleSoilAgentPlugin
import com.kitakkun.jetwhale.plugins.storage.agent.JetWhaleStorageAgentPlugin
import io.ktor.client.HttpClient
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import soil.query.SwrCachePlus
import soil.query.SwrCachePlusPolicy
import soil.query.SwrCacheScope
import soil.query.annotation.ExperimentalSoilQueryApi

object DIModule {
    val exampleAgentPlugin: ExampleAgentPlugin by lazy { ExampleAgentPlugin() }

    @OptIn(ExperimentalJetWhaleApi::class)
    val debugActionsAgentPlugin: JetWhaleDebugActionsAgentPlugin by lazy { JetWhaleDebugActionsAgentPlugin().also(::registerDemoDebugActions) }

    @OptIn(ExperimentalJetWhaleApi::class)
    val customViewsAgentPlugin: JetWhaleCustomViewsAgentPlugin by lazy { JetWhaleCustomViewsAgentPlugin(namespace = "com.kitakkun.jetwhale.demo").also(::registerDemoCustomViewsTopics) }

    val networkAgentPlugin: JetWhaleNetworkAgentPlugin by lazy { JetWhaleNetworkAgentPlugin() }

    val nav3AgentPlugin: JetWhaleNav3AgentPlugin<NavKey> by lazy {
        JetWhaleNav3AgentPlugin(Nav3KeyCodec.openPolymorphic(demoNavKeySerializersModule))
    }

    /**
     * Answers the Compose Semantics Inspector's tree captures. It reads whatever roots a probe has
     * registered, so a platform where none is installed reports an empty tree — the probe is wired
     * up per platform, in `demo/android` and `demo/desktop`.
     */
    val semanticsAgentPlugin: JetWhaleSemanticsAgentPlugin by lazy { JetWhaleSemanticsAgentPlugin() }

    val storageAgentPlugin: JetWhaleStorageAgentPlugin by lazy(JetWhaleStorageAgentPlugin::platformDefaults)

    /** Kept beside [swrClient] so the Soil Inspector can also list what Soil caches after a screen leaves. */
    @OptIn(ExperimentalSoilQueryApi::class)
    val swrCachePolicy: SwrCachePlusPolicy by lazy { SwrCachePlusPolicy(coroutineScope = SwrCacheScope()) }

    @OptIn(ExperimentalSoilQueryApi::class)
    val swrClient: SwrCachePlus by lazy { SwrCachePlus(swrCachePolicy) }

    @OptIn(ExperimentalSoilQueryApi::class)
    val soilAgentPlugin: JetWhaleSoilAgentPlugin by lazy { JetWhaleSoilAgentPlugin(swrClient, swrCachePolicy, demoSoilValueSerializers) }

    /** A demo Ktor client wired to the Network Inspector so its traffic shows up in the debugger. */
    val httpClient: HttpClient by lazy {
        HttpClient {
            // Without a timeout a hung request never throws, so the inspector would show it stuck
            // "pending" forever. With it, the agent records the timeout as a failure instead.
            install(HttpTimeout) {
                requestTimeoutMillis = 10_000
            }
            install(DefaultRequest) {
                header("X-Demo-Client", "JetWhale-Demo")
            }
            install(networkAgentPlugin.ktorClientPlugin())
        }
    }
}
