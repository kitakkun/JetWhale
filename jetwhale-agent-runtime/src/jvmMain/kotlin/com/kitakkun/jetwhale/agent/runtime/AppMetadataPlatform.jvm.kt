package com.kitakkun.jetwhale.agent.runtime

internal actual fun getDeviceId(): String? = null

internal actual fun resolveDefaultAppName(): String? = null

internal actual fun resolveDefaultAppIconPng(): ByteArray? = null

internal actual val appPlatform: String = "desktop"
