package com.kitakkun.jetwhale.host.qa

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.FrameWindowScope
import com.kitakkun.jetwhale.host.HostWindowAddition
import com.kitakkun.jetwhale.plugins.semantics.agent.JetWhaleSemanticsProbe

/** Registers a host window's Compose roots with the Semantics agent. */
class SemanticsProbeWindowAddition : HostWindowAddition {
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun FrameWindowScope.Content() {
        JetWhaleSemanticsProbe()
    }
}
