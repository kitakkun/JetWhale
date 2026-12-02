package com.kitakkun.jetwhale.demo

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.singleWindowApplication
import com.kitakkun.jetwhale.demo.shared.App
import com.kitakkun.jetwhale.demo.shared.DemoHostConnection
import com.kitakkun.jetwhale.demo.shared.initializeJetWhale
import com.kitakkun.jetwhale.plugins.semantics.agent.JetWhaleSemanticsProbe

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val pinnedPort = System.getenv("JETWHALE_DEMO_PORT")?.toIntOrNull()
    initializeJetWhale(
        DemoHostConnection(
            loopbackPort = pinnedPort ?: DemoHostConnection.Default.loopbackPort,
            discoversHosts = pinnedPort == null,
            deviceName = System.getenv("JETWHALE_DEMO_DEVICE_NAME"),
        ),
    )
    startDemoApiServer()

    singleWindowApplication {
        JetWhaleSemanticsProbe()
        App()
    }
}
