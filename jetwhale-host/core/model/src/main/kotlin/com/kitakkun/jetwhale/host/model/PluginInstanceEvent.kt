package com.kitakkun.jetwhale.host.model

sealed interface PluginInstanceEvent {
    val pluginId: String
    val sessionId: String

    data class Ready(override val pluginId: String, override val sessionId: String) : PluginInstanceEvent
    data class Disposed(override val pluginId: String, override val sessionId: String) : PluginInstanceEvent
}
