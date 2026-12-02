package com.kitakkun.jetwhale.host.qa

import com.kitakkun.jetwhale.agent.runtime.startJetWhale
import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.plugins.semantics.agent.JetWhaleSemanticsAgentPlugin
import com.kitakkun.jetwhale.host.main as runHost

/**
 * The host with the JetWhale agent and its Semantics agent inside, connected to another host on
 * `jetwhale.qa.runnerPort`, so that host's app QA runs drive this one like any app.
 */
@OptIn(ExperimentalJetWhaleApi::class)
fun main(args: Array<String>) {
    val runnerPort = System.getProperty("jetwhale.qa.runnerPort")?.toIntOrNull()
        ?: error("Set -Djetwhale.qa.runnerPort to the agent port of the host that drives this one")
    startJetWhale {
        app {
            appName = "JetWhale Host"
            deviceName = HOST_UNDER_TEST_NAME
            deviceId = HOST_UNDER_TEST_NAME
        }
        connection {
            endpoints {
                ws("localhost", runnerPort)
            }
        }
        plugins {
            register(JetWhaleSemanticsAgentPlugin())
        }
    }
    runHost(args)
}

private const val HOST_UNDER_TEST_NAME = "host-under-test"
