package com.kitakkun.jetwhale.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.window.FrameWindowScope
import java.util.ServiceLoader

/**
 * Something a development build composes inside each of the host's windows, such as the probe the
 * app QA host-under-test adds. Found with [ServiceLoader]; the shipped host has none.
 */
interface HostWindowAddition {
    @Composable
    fun FrameWindowScope.Content()
}

/** Composes every [HostWindowAddition] on the classpath. */
@Composable
fun FrameWindowScope.HostWindowAdditions() {
    val additions = remember { ServiceLoader.load(HostWindowAddition::class.java).toList() }
    additions.forEach { addition -> with(addition) { Content() } }
}
