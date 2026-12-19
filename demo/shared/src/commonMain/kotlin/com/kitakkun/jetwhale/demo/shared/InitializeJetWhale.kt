package com.kitakkun.jetwhale.demo.shared

import com.kitakkun.jetwhale.agent.runtime.KtorLogLevel
import com.kitakkun.jetwhale.agent.runtime.LogLevel
import com.kitakkun.jetwhale.agent.runtime.startJetWhale
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi

/**
 * Where the demo looks for a host. An app QA run against an isolated host pins the loopback port,
 * turns discovery off so the demo cannot reach another host on the network, and names the device so
 * two demos on one machine are two actors.
 */
data class DemoHostConnection(val loopbackPort: Int, val discoversHosts: Boolean, val deviceName: String?) {
    companion object {
        val Default = DemoHostConnection(loopbackPort = 5080, discoversHosts = true, deviceName = null)
    }
}

fun initializeJetWhale() {
    initializeJetWhale(DemoHostConnection.Default)
}

@OptIn(ExperimentalJetWhaleApi::class)
fun initializeJetWhale(hostConnection: DemoHostConnection) {
    startJetWhale {
        app {
            appName = "JetWhale Demo"
            hostConnection.deviceName?.let {
                deviceName = it
                deviceId = it
            }
        }
        connection {
            // Loopback first, because emulators, simulators, ADB-forwarded devices, the desktop app
            // and the browser all reach it. In the clear, because it never leaves the machine and a
            // browser cannot pin a locally issued CA. A physical device reaches neither and falls
            // through to discovery over wss.
            endpoints {
                ws("localhost", hostConnection.loopbackPort)

                if (hostConnection.discoversHosts) {
                    buildMachineWss(5443)

                    discoverWss {
                        allowAll()
                    }
                }
            }
            ssl {
                trustServerCertificate()
            }
        }

        logging {
            enabled = true
            logLevel = LogLevel.INFO
            ktorLogLevel = KtorLogLevel.NONE
        }

        plugins {
            register(DIModule.exampleAgentPlugin)
            register(DIModule.networkAgentPlugin)
            register(DIModule.nav3AgentPlugin)
            register(DIModule.semanticsAgentPlugin)
            register(DIModule.storageAgentPlugin)
            register(DIModule.debugActionsAgentPlugin)
            register(DIModule.customViewsAgentPlugin)
        }
    }
}
