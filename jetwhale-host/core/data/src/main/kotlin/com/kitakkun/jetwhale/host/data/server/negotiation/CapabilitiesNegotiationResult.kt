package com.kitakkun.jetwhale.host.data.server.negotiation

/** @property appPlatform The app's platform, such as `android` or `desktop`; null for an agent that does not report one. */
@JvmInline
value class CapabilitiesNegotiationResult(
    val appPlatform: String?,
)
