package com.kitakkun.jetwhale.plugins.semantics.agent

/**
 * Thrown by [ComposeNodeSource.capture] for a root it cannot read for a reason the app can change,
 * such as a setting that turns off what the source reads. The plugin reports [message] as that
 * root's capture warning, without the "failed to capture" it puts before an unexpected failure.
 */
internal class UnreadableRootException(override val message: String) : Exception(message)
